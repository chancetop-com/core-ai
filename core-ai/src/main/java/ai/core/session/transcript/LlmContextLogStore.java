package ai.core.session.transcript;

import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.session.SessionFileNames;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextMessage;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Append-only immutable LLM context log for a local session, stored alongside the transcript.
 *
 * @author xander
 */
@SuppressWarnings("PMD.AvoidSynchronizedAtMethodLevel")
public final class LlmContextLogStore implements AutoCloseable {
    public static final String FILE_SUFFIX = ".llm.jsonl";
    public static final String BLOB_SUFFIX = ".blobs";
    public static final String BLOB_PREFIX = "llm.";
    public static final int BLOB_THRESHOLD_UTF8_BYTES = 32 * 1024;

    public static final String KIND_LLM_MESSAGE = "llm_message";
    public static final String KIND_COMPRESSION_VIEW = "compression_view";
    public static final String KIND_TURN_COMMIT = "turn_commit";
    public static final String KIND_TURN_REWIND = "turn_rewind";

    private static final Logger LOGGER = LoggerFactory.getLogger(LlmContextLogStore.class);

    public static LlmContextLogStore open(Path dir, String sessionId) {
        SessionFileNames.check(sessionId);
        try {
            Files.createDirectories(dir);
            var file = dir.resolve(sessionId + FILE_SUFFIX);
            truncatePartialTail(file, sessionId);
            var snapshot = SessionSnapshotReader.readLlmLogStrict(dir, sessionId);
            var store = new LlmContextLogStore(dir, sessionId, snapshot.maxLlmSeq(), snapshot.maxTurnSeq(), snapshot.maxViewSeq());
            store.channel = FileChannel.open(store.file, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.APPEND);
            return store;
        } catch (IOException e) {
            throw new UncheckedIOException("failed to open llm context log: " + sessionId, e);
        }
    }

    public static boolean exists(Path dir, String sessionId) {
        SessionFileNames.check(sessionId);
        return Files.isRegularFile(dir.resolve(sessionId + FILE_SUFFIX));
    }

    public static void delete(Path dir, String sessionId) {
        SessionFileNames.check(sessionId);
        try {
            Files.deleteIfExists(dir.resolve(sessionId + FILE_SUFFIX));
            deleteBlobs(dir.resolve(sessionId + BLOB_SUFFIX));
        } catch (IOException e) {
            LOGGER.warn("failed to delete llm context log, sessionId={}", sessionId, e);
        }
    }

    private static void truncatePartialTail(Path file, String sessionId) throws IOException {
        if (!Files.isRegularFile(file)) return;
        long size = Files.size(file);
        if (size == 0) return;
        try (var rw = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            var last = ByteBuffer.allocate(1);
            rw.read(last, size - 1);
            if (last.get(0) == '\n') return;
            long newlineAt = findLastNewline(rw, size);
            rw.truncate(newlineAt + 1);
            LOGGER.warn("dropped truncated llm context log tail, sessionId={}, bytes={}", sessionId, size - newlineAt - 1);
        }
    }

    private static long findLastNewline(FileChannel rw, long size) throws IOException {
        long position = size;
        var chunk = ByteBuffer.allocate(8192);
        while (position > 0) {
            int length = (int) Math.min(chunk.capacity(), position);
            long start = position - length;
            chunk.clear();
            chunk.limit(length);
            rw.read(chunk, start);
            for (int i = length - 1; i >= 0; i--) {
                if (chunk.get(i) == '\n') return start + i;
            }
            position = start;
        }
        return -1;
    }

    private static void deleteBlobs(Path blobsDir) throws IOException {
        if (!Files.isDirectory(blobsDir)) return;
        try (var stream = Files.list(blobsDir)) {
            for (var entry : stream.toList()) {
                var name = entry.getFileName();
                if (name != null && name.toString().startsWith(BLOB_PREFIX)) {
                    Files.deleteIfExists(entry);
                }
            }
        }
    }

    private final Path file;
    private final Path blobsDir;
    private final String sessionId;
    private FileChannel channel;
    private long nextLlmSeq;
    private long nextTurnSeq;
    private long nextViewSeq;
    private boolean closed;

    private LlmContextLogStore(Path dir, String sessionId, long maxLlmSeq, long maxTurnSeq, long maxViewSeq) {
        this.sessionId = sessionId;
        this.file = dir.resolve(sessionId + FILE_SUFFIX);
        this.blobsDir = dir.resolve(sessionId + BLOB_SUFFIX);
        this.nextLlmSeq = maxLlmSeq + 1;
        this.nextTurnSeq = maxTurnSeq + 1;
        this.nextViewSeq = maxViewSeq + 1;
    }

    public synchronized SessionContextMessage appendMessage(String turnId, Message message, boolean inherited) {
        return appendMessage(UUID.randomUUID().toString(), turnId, message, inherited);
    }

    public synchronized SessionContextMessage appendMessage(String messageId, String turnId, Message message, boolean inherited) {
        ensureOpen();
        long seq = nextLlmSeq++;
        var copy = MessageSerializer.deepCopy(message);
        String blobRef = null;
        if (MessageSerializer.isTextOnly(copy) && MessageSerializer.textUtf8ByteLength(copy) > BLOB_THRESHOLD_UTF8_BYTES) {
            blobRef = writeBlob(seq, MessageSerializer.encodeExternalizedContent(copy.content));
            copy.content = List.of(Content.of(""));
        }
        var payloadJson = MessageSerializer.toJson(copy);
        var record = new LinkedHashMap<String, Object>();
        record.put("v", 1);
        record.put("kind", KIND_LLM_MESSAGE);
        record.put("ts", System.currentTimeMillis());
        record.put("id", messageId);
        record.put("turn_id", turnId);
        record.put("seq", seq);
        record.put("role", copy.role.name());
        record.put("payload_json", payloadJson);
        if (blobRef != null) record.put("blob_ref", blobRef);
        if (inherited) record.put("inherited", Boolean.TRUE);
        appendLine(record);
        return new SessionContextMessage(messageId, turnId, seq, copy.role, payloadJson, blobRef, inherited);
    }

    public synchronized SessionContextView appendCompressionView(String afterTurnId, long afterLlmSeq, String viewType,
                                                                 List<Message> syntheticMessages, List<String> keptMessageIds) {
        ensureOpen();
        long viewSeq = nextViewSeq++;
        var id = UUID.randomUUID().toString();
        var syntheticJson = MessageSerializer.toJsonList(syntheticMessages);
        var keptJson = MessageSerializer.toStringListJson(keptMessageIds);
        var record = new LinkedHashMap<String, Object>();
        record.put("v", 1);
        record.put("kind", KIND_COMPRESSION_VIEW);
        record.put("ts", System.currentTimeMillis());
        record.put("id", id);
        record.put("view_seq", viewSeq);
        record.put("after_turn_id", afterTurnId);
        record.put("after_llm_seq", afterLlmSeq);
        record.put("view_type", viewType);
        record.put("synthetic_messages_json", syntheticJson);
        record.put("kept_message_ids_json", keptJson);
        appendLine(record);
        return new SessionContextView(id, viewSeq, afterTurnId, afterLlmSeq, viewType, syntheticJson, keptJson, false);
    }

    public synchronized SessionContextTurn appendTurnCommit(String turnId, long firstLlmSeq, long lastLlmSeq,
                                                            Long eventSeq, boolean legacyBaseline) {
        ensureOpen();
        long turnSeq = nextTurnSeq++;
        var record = new LinkedHashMap<String, Object>();
        record.put("v", 1);
        record.put("kind", KIND_TURN_COMMIT);
        record.put("ts", System.currentTimeMillis());
        record.put("turn_id", turnId);
        record.put("turn_seq", turnSeq);
        record.put("first_llm_seq", firstLlmSeq);
        record.put("last_llm_seq", lastLlmSeq);
        if (eventSeq != null) record.put("event_seq", eventSeq);
        if (legacyBaseline) record.put("legacy_baseline", Boolean.TRUE);
        appendLine(record);
        return new SessionContextTurn(turnId, turnSeq, SessionContextTurn.STATUS_COMPLETED, false,
                firstLlmSeq, lastLlmSeq, legacyBaseline);
    }

    public synchronized void appendTurnRewind(String turnId) {
        ensureOpen();
        var record = new LinkedHashMap<String, Object>();
        record.put("v", 1);
        record.put("kind", KIND_TURN_REWIND);
        record.put("ts", System.currentTimeMillis());
        record.put("turn_id", turnId);
        appendLine(record);
    }

    public synchronized long currentMaxLlmSeq() {
        return nextLlmSeq - 1;
    }

    private String writeBlob(long seq, String payload) {
        try {
            Files.createDirectories(blobsDir);
            var name = BLOB_PREFIX + seq + ".payload";
            Files.writeString(blobsDir.resolve(name), payload, StandardCharsets.UTF_8);
            return name;
        } catch (IOException e) {
            throw new UncheckedIOException("failed to write llm context blob: " + sessionId, e);
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("llm context log store is closed: " + sessionId);
    }

    private void appendLine(Map<String, Object> record) {
        var line = JsonUtil.toJson(record) + "\n";
        var bytes = StandardCharsets.UTF_8.encode(line);
        writeFully(bytes);
    }

    private void writeFully(ByteBuffer bytes) {
        boolean wasInterrupted = Thread.interrupted();
        boolean interrupted = false;
        try {
            interrupted = writeRemaining(bytes);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to append llm context log: " + sessionId, e);
        } finally {
            if (wasInterrupted || interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean writeRemaining(ByteBuffer bytes) throws IOException {
        boolean interrupted = false;
        while (bytes.hasRemaining()) {
            try {
                channel.write(bytes);
            } catch (ClosedByInterruptException e) {
                interrupted = true;
                Thread.interrupted();
                reopen();
            } catch (ClosedChannelException ignored) {
                reopen();
            }
        }
        return interrupted;
    }

    private void reopen() {
        ensureOpen();
        closeChannelQuietly();
        try {
            channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to reopen llm context log: " + sessionId, e);
        }
    }

    private void closeChannelQuietly() {
        try {
            channel.close();
        } catch (IOException e) {
            LOGGER.debug("failed to close llm context log channel before reopen, sessionId={}", sessionId, e);
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        if (channel == null) return;
        try {
            channel.close();
        } catch (IOException e) {
            LOGGER.warn("failed to close llm context log, sessionId={}", sessionId, e);
        }
    }
}
