package ai.core.session.checkpoint;

import ai.core.session.SessionFileNames;
import ai.core.utils.AtomicFiles;
import ai.core.utils.JsonUtil;
import core.framework.api.json.Property;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Durable workspace file-level checkpointer backed by an append-only JSONL journal and
 * SHA-256 content-addressed blobs for turn-level rewind.
 *
 * @author Stephen
 */
public class WorkspaceFileCheckpointer {
    public static final long DEFAULT_MAX_SNAPSHOT_BYTES = 10L * 1024 * 1024;

    private static final Logger LOGGER = LoggerFactory.getLogger(WorkspaceFileCheckpointer.class);
    private static final String LOG_SUFFIX = ".checkpoints.jsonl";
    private static final String BLOBS_DIR = "checkpoint-blobs";
    private static final String ACTION_SNAPSHOT = "SNAPSHOT";
    private static final String ACTION_REWIND_TURN = "REWIND_TURN";
    private static final String ACTION_REWIND_FROM = "REWIND_FROM";

    public static WorkspaceFileCheckpointer load(Path storageDir, String sessionId) {
        return new WorkspaceFileCheckpointer(storageDir, sessionId, null, DEFAULT_MAX_SNAPSHOT_BYTES);
    }

    public static WorkspaceFileCheckpointer load(Path storageDir, String sessionId, Path workspaceRoot) {
        return new WorkspaceFileCheckpointer(storageDir, sessionId, workspaceRoot, DEFAULT_MAX_SNAPSHOT_BYTES);
    }

    private static String sha256Hex(byte[] content) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    private static FileRewindReport emptyReport() {
        return new FileRewindReport(List.of(), List.of(), List.of());
    }

    private final Object lock = new Object();
    private final Path storageDir;
    private final Path workspaceRoot;
    private final long maxSnapshotBytes;
    private final Path logFile;
    private final Path blobsDir;
    private final Map<String, Map<String, FileCheckpointRecord>> recordsByTurn = new LinkedHashMap<>();

    public WorkspaceFileCheckpointer(Path storageDir, String sessionId) {
        this(storageDir, sessionId, null, DEFAULT_MAX_SNAPSHOT_BYTES);
    }

    public WorkspaceFileCheckpointer(Path storageDir, String sessionId, Path workspaceRoot) {
        this(storageDir, sessionId, workspaceRoot, DEFAULT_MAX_SNAPSHOT_BYTES);
    }

    public WorkspaceFileCheckpointer(Path storageDir, String sessionId, Path workspaceRoot, long maxSnapshotBytes) {
        Objects.requireNonNull(storageDir, "storageDir must not be null");
        SessionFileNames.check(sessionId);
        if (maxSnapshotBytes <= 0) {
            throw new IllegalArgumentException("maxSnapshotBytes must be positive: " + maxSnapshotBytes);
        }
        this.storageDir = storageDir.toAbsolutePath().normalize();
        this.workspaceRoot = workspaceRoot == null ? null : workspaceRoot.toAbsolutePath().normalize();
        this.maxSnapshotBytes = maxSnapshotBytes;
        this.logFile = this.storageDir.resolve(sessionId + LOG_SUFFIX);
        this.blobsDir = this.storageDir.resolve(BLOBS_DIR);
        loadFromDisk();
    }

    public Path workspaceRoot() {
        return workspaceRoot;
    }

    public Path logFile() {
        return logFile;
    }

    public Path blobsDir() {
        return blobsDir;
    }

    public List<String> checkpointedTurns() {
        synchronized (lock) {
            return List.copyOf(recordsByTurn.keySet());
        }
    }

    public List<FileCheckpointRecord> recordsForTurn(String turnId) {
        if (turnId == null || turnId.isBlank()) return List.of();
        synchronized (lock) {
            var records = recordsByTurn.get(turnId);
            return records == null ? List.of() : List.copyOf(records.values());
        }
    }

    public boolean snapshotBeforeMutation(String turnId, Path filePath, String toolName) {
        if (turnId == null || turnId.isBlank() || filePath == null) return false;
        var normalized = resolvePath(filePath);
        if (!isWithinWorkspace(normalized)) {
            LOGGER.warn("skipping checkpoint outside workspace: path={}, workspace={}", normalized, workspaceRoot);
            return false;
        }
        var pathKey = normalized.toString();
        synchronized (lock) {
            var existing = recordsByTurn.get(turnId);
            if (existing != null && existing.containsKey(pathKey)) {
                return false;
            }
            var record = createSnapshotRecord(turnId, normalized, pathKey, toolName);
            if (record == null) return false;
            appendEntry(CheckpointEntry.snapshot(record));
            recordsByTurn.computeIfAbsent(turnId, k -> new LinkedHashMap<>()).put(pathKey, record);
            return true;
        }
    }

    public FileRewindReport rewindTurn(String turnId) {
        if (turnId == null || turnId.isBlank()) return emptyReport();
        synchronized (lock) {
            var turnRecords = recordsByTurn.get(turnId);
            if (turnRecords == null || turnRecords.isEmpty()) return emptyReport();
            var ordered = new ArrayList<>(turnRecords.values()).reversed();
            var report = applyRecords(ordered);
            recordsByTurn.remove(turnId);
            appendEntry(CheckpointEntry.rewind(ACTION_REWIND_TURN, turnId, Instant.now()));
            return report;
        }
    }

    public FileRewindReport rewindFromTurn(String turnId) {
        if (turnId == null || turnId.isBlank()) return emptyReport();
        synchronized (lock) {
            if (!recordsByTurn.containsKey(turnId)) return emptyReport();
            var turnsToRewind = collectTurnsFrom(turnId);
            var effectiveByPath = new LinkedHashMap<String, FileCheckpointRecord>();
            for (var turn : turnsToRewind.reversed()) {
                var records = recordsByTurn.get(turn);
                if (records == null) continue;
                for (var record : new ArrayList<>(records.values()).reversed()) {
                    effectiveByPath.put(record.path(), record);
                }
            }
            var report = applyRecords(new ArrayList<>(effectiveByPath.values()));
            for (var turn : turnsToRewind) {
                recordsByTurn.remove(turn);
            }
            appendEntry(CheckpointEntry.rewind(ACTION_REWIND_FROM, turnId, Instant.now()));
            return report;
        }
    }

    private FileCheckpointRecord createSnapshotRecord(String turnId, Path normalized, String pathKey, String toolName) {
        if (Files.exists(normalized)) {
            if (!Files.isRegularFile(normalized)) {
                LOGGER.debug("skipping non-regular file checkpoint: path={}", normalized);
                return null;
            }
            return captureExistingFile(turnId, normalized, pathKey, toolName);
        }
        return new FileCheckpointRecord(turnId, pathKey, false, null, toolName, Instant.now());
    }

    private FileCheckpointRecord captureExistingFile(String turnId, Path file, String pathKey, String toolName) {
        try {
            long size = Files.size(file);
            if (size > maxSnapshotBytes) {
                LOGGER.warn("skipping oversized file checkpoint: path={}, size={}, limit={}", file, size, maxSnapshotBytes);
                return null;
            }
            var bytes = Files.readAllBytes(file);
            var blobId = sha256Hex(bytes);
            var blobPath = blobsDir.resolve(blobId);
            if (!Files.exists(blobPath)) {
                AtomicFiles.write(blobPath, bytes);
            }
            return new FileCheckpointRecord(turnId, pathKey, true, blobId, toolName, Instant.now());
        } catch (IOException e) {
            LOGGER.warn("failed to snapshot file: path={}, error={}", file, e.getMessage());
            return null;
        }
    }

    private FileRewindReport applyRecords(List<FileCheckpointRecord> records) {
        var restored = new ArrayList<String>();
        var deleted = new ArrayList<String>();
        var skipped = new ArrayList<String>();
        for (var record : records) {
            applySingleRecord(record, restored, deleted, skipped);
        }
        return new FileRewindReport(restored, deleted, skipped);
    }

    private void applySingleRecord(FileCheckpointRecord record, List<String> restored,
                                   List<String> deleted, List<String> skipped) {
        var target = Path.of(record.path()).toAbsolutePath().normalize();
        if (!isWithinWorkspace(target)) {
            LOGGER.warn("skipping rewind outside workspace: path={}, workspace={}", target, workspaceRoot);
            skipped.add(record.path());
            return;
        }
        try {
            if (record.existedBefore()) {
                restoreFromBlob(record, target, restored, skipped);
            } else {
                Files.deleteIfExists(target);
                deleted.add(record.path());
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("failed to rewind file: path={}, error={}", target, e.getMessage());
            skipped.add(record.path());
        }
    }

    private void restoreFromBlob(FileCheckpointRecord record, Path target,
                                 List<String> restored, List<String> skipped) throws IOException {
        if (record.blobId() == null || record.blobId().isBlank()) {
            LOGGER.warn("missing blobId for existing file checkpoint: path={}", target);
            skipped.add(record.path());
            return;
        }
        var blobPath = blobsDir.resolve(record.blobId());
        if (!Files.isRegularFile(blobPath)) {
            LOGGER.warn("missing checkpoint blob: blobId={}, path={}", record.blobId(), target);
            skipped.add(record.path());
            return;
        }
        var bytes = Files.readAllBytes(blobPath);
        AtomicFiles.write(target, bytes);
        restored.add(record.path());
    }

    private Path resolvePath(Path filePath) {
        if (workspaceRoot != null && !filePath.isAbsolute()) {
            return workspaceRoot.resolve(filePath).normalize();
        }
        return filePath.toAbsolutePath().normalize();
    }

    private boolean isWithinWorkspace(Path normalized) {
        return workspaceRoot == null || normalized.startsWith(workspaceRoot);
    }

    private List<String> collectTurnsFrom(String startTurnId) {
        var result = new ArrayList<String>();
        boolean matched = false;
        for (var key : recordsByTurn.keySet()) {
            if (!matched && startTurnId.equals(key)) {
                matched = true;
            }
            if (matched) {
                result.add(key);
            }
        }
        return result;
    }

    private void appendEntry(CheckpointEntry entry) {
        try {
            Files.createDirectories(storageDir);
            var line = JsonUtil.toJson(entry) + "\n";
            Files.writeString(logFile, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
        } catch (IOException e) {
            LOGGER.warn("failed to append checkpoint log entry: file={}, error={}", logFile, e.getMessage());
        }
    }

    private void loadFromDisk() {
        if (!Files.isRegularFile(logFile)) return;
        try {
            var lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
            for (var line : lines) {
                if (line.isBlank()) continue;
                replayLine(line);
            }
        } catch (IOException e) {
            LOGGER.warn("failed to load checkpoint log: file={}, error={}", logFile, e.getMessage());
        }
    }

    private void replayLine(String line) {
        try {
            var entry = JsonUtil.fromJson(CheckpointEntry.class, line);
            if (entry.action == null || entry.turnId == null) return;
            switch (entry.action) {
                case ACTION_SNAPSHOT -> replaySnapshot(entry);
                case ACTION_REWIND_TURN -> recordsByTurn.remove(entry.turnId);
                case ACTION_REWIND_FROM -> removeTurnsFrom(entry.turnId);
                default -> LOGGER.debug("ignoring unknown checkpoint action: {}", entry.action);
            }
        } catch (RuntimeException e) {
            LOGGER.warn("skipping malformed checkpoint log line: {}", e.getMessage());
        }
    }

    private void replaySnapshot(CheckpointEntry entry) {
        if (entry.path == null) return;
        var timestamp = entry.timestamp == null ? Instant.EPOCH : Instant.parse(entry.timestamp);
        var record = new FileCheckpointRecord(
                entry.turnId,
                entry.path,
                Boolean.TRUE.equals(entry.existedBefore),
                entry.blobId,
                entry.toolName,
                timestamp
        );
        recordsByTurn.computeIfAbsent(entry.turnId, k -> new LinkedHashMap<>()).putIfAbsent(entry.path, record);
    }

    private void removeTurnsFrom(String startTurnId) {
        for (var turn : collectTurnsFrom(startTurnId)) {
            recordsByTurn.remove(turn);
        }
    }

    public static class CheckpointEntry {
        static CheckpointEntry snapshot(FileCheckpointRecord record) {
            var entry = new CheckpointEntry();
            entry.action = ACTION_SNAPSHOT;
            entry.turnId = record.turnId();
            entry.path = record.path();
            entry.existedBefore = record.existedBefore();
            entry.blobId = record.blobId();
            entry.toolName = record.toolName();
            entry.timestamp = record.timestamp().toString();
            return entry;
        }

        static CheckpointEntry rewind(String action, String turnId, Instant timestamp) {
            var entry = new CheckpointEntry();
            entry.action = action;
            entry.turnId = turnId;
            entry.timestamp = timestamp.toString();
            return entry;
        }

        @Property(name = "action")
        public String action;

        @Property(name = "turn_id")
        public String turnId;

        @Property(name = "path")
        public String path;

        @Property(name = "existed_before")
        public Boolean existedBefore;

        @Property(name = "blob_id")
        public String blobId;

        @Property(name = "tool_name")
        public String toolName;

        @Property(name = "timestamp")
        public String timestamp;
    }
}
