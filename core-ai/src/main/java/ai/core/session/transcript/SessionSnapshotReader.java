package ai.core.session.transcript;

import ai.core.llm.domain.RoleType;
import ai.core.session.SessionFileNames;
import ai.core.session.context.SessionContextMessage;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JavaType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strictly read-only snapshot reader for session JSONL files. Never opens writable channels,
 * never truncates partial tails, and only exposes committed records with intact message ranges.
 *
 * @author xander
 */
public final class SessionSnapshotReader {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionSnapshotReader.class);
    private static final String EVENTS_SUFFIX = ".events.jsonl";
    private static final JavaType MAP_TYPE = JsonUtil.OBJECT_MAPPER.getTypeFactory()
            .constructMapType(Map.class, String.class, Object.class);

    public static List<TranscriptRecord> readTranscriptRecords(Path dir, String sessionId) {
        SessionFileNames.check(sessionId);
        var file = dir.resolve(sessionId + EVENTS_SUFFIX);
        var lines = readCompleteLines(file, false);
        var records = new ArrayList<TranscriptRecord>(lines.size());
        for (var line : lines) {
            if (line.isBlank()) continue;
            var map = parseJsonMap(line, sessionId, "transcript");
            if (map != null) records.add(TranscriptRecord.fromMap(map));
        }
        return records;
    }

    public static TranscriptReader.Usage readUsage(Path dir, String sessionId) {
        var records = readTranscriptRecords(dir, sessionId);
        if (records.isEmpty()) return new TranscriptReader.Usage(0, 0, 0, 0, 0, 0);
        var rewinds = TranscriptRewind.of(records);
        var inherited = TranscriptInherited.inheritedTurnIds(records);
        var groups = groupTurns(records);
        long input = 0;
        long output = 0;
        long cached = 0;
        double cost = 0;
        int eligibleTurns = 0;
        int completed = 0;
        for (var group : groups) {
            var turnId = group.getFirst().turnId;
            if (rewinds.covers(turnId) || turnId != null && inherited.contains(turnId)) continue;
            eligibleTurns++;
            var complete = findTurnComplete(group);
            if (complete != null) {
                input += longValue(complete.number("input_tokens"));
                output += longValue(complete.number("output_tokens"));
                cached += longValue(complete.number("cached_tokens"));
                var turnCost = complete.decimal("cost_usd");
                if (turnCost != null) cost += turnCost;
                completed++;
            }
        }
        return new TranscriptReader.Usage(input, output, cached, cost, eligibleTurns, completed);
    }

    public static boolean hasRecoverableLlmLog(Path dir, String sessionId) {
        SessionFileNames.check(sessionId);
        if (!LlmContextLogStore.exists(dir, sessionId)) return false;
        var snapshot = readLlmLog(dir, sessionId);
        return snapshot.turns().stream().anyMatch(SessionContextTurn::isEligibleForProjection);
    }

    /**
     * {@link #readLlmLog} plus the trailing turn that was neither committed nor rewound, as if it had been
     * committed. Only a process that stopped mid-turn leaves one behind; {@code openTurnId} names it.
     */
    public static LlmLogSnapshot readLlmLogWithOpenTurn(Path dir, String sessionId) {
        return readLlmLog(dir, sessionId, false, true);
    }

    /** True when the log can rebuild the session: from a committed turn, or from one a dead process left open. */
    public static boolean hasReadableLlmLog(Path dir, String sessionId) {
        SessionFileNames.check(sessionId);
        if (!LlmContextLogStore.exists(dir, sessionId)) return false;
        return readLlmLogWithOpenTurn(dir, sessionId).turns().stream().anyMatch(SessionContextTurn::isEligibleForProjection);
    }

    public static LlmLogSnapshot readLlmLog(Path dir, String sessionId) {
        return readLlmLog(dir, sessionId, false, false);
    }

    private static LlmLogSnapshot readLlmLog(Path dir, String sessionId, boolean strictIo, boolean includeOpenTurn) {
        SessionFileNames.check(sessionId);
        var file = dir.resolve(sessionId + LlmContextLogStore.FILE_SUFFIX);
        var blobsDir = dir.resolve(sessionId + LlmContextLogStore.BLOB_SUFFIX);
        var state = new LlmLogAccumulator(sessionId);
        for (var line : readCompleteLines(file, strictIo)) {
            if (line.isBlank()) continue;
            var map = parseJsonMap(line, sessionId, "llm log");
            if (map != null) state.apply(map);
        }
        if (includeOpenTurn) state.commitOpenTurn();
        return state.build(blobsDir);
    }

    public static LlmLogSnapshot readLlmLogStrict(Path dir, String sessionId) {
        return readLlmLog(dir, sessionId, true, false);
    }

    public static String readBlob(Path blobsDir, String ref) {
        if (blobsDir == null || ref == null || ref.isBlank()) return null;
        var path = blobsDir.resolve(ref).normalize();
        if (!path.startsWith(blobsDir.normalize()) || !Files.isRegularFile(path)) return null;
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    static List<String> readCompleteLines(Path file) {
        return readCompleteLines(file, false);
    }

    private static List<String> readCompleteLines(Path file, boolean strictIo) {
        if (!Files.isRegularFile(file)) return List.of();
        var lines = new ArrayList<String>();
        try (var channel = FileChannel.open(file, StandardOpenOption.READ)) {
            var buffer = ByteBuffer.allocate(8192);
            var current = new ByteArrayOutputStream();
            while (channel.read(buffer) > 0) {
                buffer.flip();
                drainBufferLines(buffer, current, lines);
                buffer.clear();
            }
        } catch (IOException e) {
            if (strictIo) {
                throw new UncheckedIOException("failed to read snapshot lines: " + file, e);
            }
            LOGGER.warn("failed to read snapshot lines, file={}, error={}", file, e.getMessage());
        }
        return lines;
    }

    private static void drainBufferLines(ByteBuffer buffer, ByteArrayOutputStream current, List<String> lines) {
        while (buffer.hasRemaining()) {
            byte b = buffer.get();
            if (b == '\n') {
                lines.add(current.toString(StandardCharsets.UTF_8));
                current.reset();
            } else if (b != '\r') {
                current.write(b);
            }
        }
    }

    private static Map<String, Object> parseJsonMap(String line, String sessionId, String kind) {
        try {
            return JsonUtil.OBJECT_MAPPER.readValue(line, MAP_TYPE);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("skipping malformed {} line in read-only scan, sessionId={}, error={}", kind, sessionId, e.getMessage());
            return null;
        }
    }

    private static TranscriptRecord findTurnComplete(List<TranscriptRecord> group) {
        for (var record : group) {
            if (TranscriptKinds.TURN_COMPLETE.equals(record.kind)) return record;
        }
        return null;
    }

    private static List<List<TranscriptRecord>> groupTurns(List<TranscriptRecord> records) {
        var groups = new ArrayList<List<TranscriptRecord>>();
        var byId = new HashMap<String, List<TranscriptRecord>>();
        for (var record : records) {
            if (record.turnId == null) continue;
            var group = byId.get(record.turnId);
            if (group == null) {
                group = new ArrayList<>();
                byId.put(record.turnId, group);
                groups.add(group);
            }
            group.add(record);
        }
        return groups;
    }

    private static long longValue(Long value) {
        return value == null ? 0 : value;
    }

    private static long asLong(Object value, long fallback) {
        if (value instanceof Number number) return number.longValue();
        if (value instanceof String text) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static RoleType parseRole(String name) {
        if (name == null || name.isBlank()) return null;
        try {
            return RoleType.valueOf(name);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private SessionSnapshotReader() {
    }

    public record LlmLogSnapshot(List<SessionContextTurn> turns,
                                 List<SessionContextMessage> messages,
                                 List<SessionContextView> views,
                                 long maxLlmSeq,
                                 long maxTurnSeq,
                                 long maxViewSeq,
                                 Long lastCommittedEventSeq,
                                 Path blobsDir,
                                 Map<String, Long> eventSeqByTurnId,
                                 Set<String> unrecordedTurnIds,
                                 String openTurnId) {
        public String readBlob(String ref) {
            return SessionSnapshotReader.readBlob(blobsDir, ref);
        }

        public Long eventSeqOfTurn(String turnId) {
            return turnId == null || eventSeqByTurnId == null ? null : eventSeqByTurnId.get(turnId);
        }
    }

    private static final class LlmLogAccumulator {
        private final String sessionId;
        private final List<SessionContextMessage> rawMessages = new ArrayList<>();
        private final List<SessionContextView> rawViews = new ArrayList<>();
        private final Map<String, SessionContextTurn> committedTurns = new LinkedHashMap<>();
        private final Map<String, Long> eventSeqByTurnId = new HashMap<>();
        private final Set<String> unrecordedTurnIds = new HashSet<>();
        private final Set<String> rewoundTurnIds = new HashSet<>();
        private final Set<String> invalidatedViewIds = new HashSet<>();
        private long maxLlmSeq;
        private long maxTurnSeq;
        private long maxViewSeq;
        private String openTurnId;

        LlmLogAccumulator(String sessionId) {
            this.sessionId = sessionId;
        }

        void apply(Map<String, Object> map) {
            var kind = asString(map.get("kind"));
            if (LlmContextLogStore.KIND_LLM_MESSAGE.equals(kind)) {
                applyMessage(map);
            } else if (LlmContextLogStore.KIND_COMPRESSION_VIEW.equals(kind)) {
                applyView(map);
            } else if (LlmContextLogStore.KIND_TURN_COMMIT.equals(kind)) {
                applyTurnCommit(map);
            } else if (LlmContextLogStore.KIND_TURN_REWIND.equals(kind)) {
                applyTurnRewind(map);
            }
        }

        private void applyMessage(Map<String, Object> map) {
            var seq = asLong(map.get("seq"), 0);
            if (seq > maxLlmSeq) maxLlmSeq = seq;
            var role = parseRole(asString(map.get("role")));
            if (role == null) return;
            rawMessages.add(new SessionContextMessage(
                    asString(map.get("id")),
                    asString(map.get("turn_id")),
                    seq,
                    role,
                    asString(map.get("payload_json")),
                    asString(map.get("blob_ref")),
                    Boolean.TRUE.equals(map.get("inherited"))));
        }

        private void applyView(Map<String, Object> map) {
            var viewSeq = asLong(map.get("view_seq"), 0);
            if (viewSeq > maxViewSeq) maxViewSeq = viewSeq;
            rawViews.add(new SessionContextView(
                    asString(map.get("id")),
                    viewSeq,
                    asString(map.get("after_turn_id")),
                    asLong(map.get("after_llm_seq"), 0),
                    asString(map.get("view_type")),
                    asString(map.get("synthetic_messages_json")),
                    asString(map.get("kept_message_ids_json")),
                    false));
        }

        private void applyTurnCommit(Map<String, Object> map) {
            var turnId = asString(map.get("turn_id"));
            var turnSeq = asLong(map.get("turn_seq"), 0);
            if (turnSeq > maxTurnSeq) maxTurnSeq = turnSeq;
            var firstLlmSeq = asLong(map.get("first_llm_seq"), 0);
            var lastLlmSeq = asLong(map.get("last_llm_seq"), 0);
            if (lastLlmSeq > maxLlmSeq) maxLlmSeq = lastLlmSeq;
            var eventSeq = map.get("event_seq") instanceof Number number ? number.longValue() : null;
            if (eventSeq != null) {
                unrecordedTurnIds.clear();
                if (turnId != null) eventSeqByTurnId.put(turnId, eventSeq);
            } else if (turnId != null && !Boolean.TRUE.equals(map.get("legacy_baseline"))) {
                unrecordedTurnIds.add(turnId);
            }
            committedTurns.put(turnId, new SessionContextTurn(
                    turnId,
                    turnSeq,
                    SessionContextTurn.STATUS_COMPLETED,
                    false,
                    firstLlmSeq,
                    lastLlmSeq,
                    Boolean.TRUE.equals(map.get("legacy_baseline"))));
        }

        private void applyTurnRewind(Map<String, Object> map) {
            var turnId = asString(map.get("turn_id"));
            if (turnId == null) return;
            rewoundTurnIds.add(turnId);
            var rewoundTurn = committedTurns.get(turnId);
            for (var existingView : rawViews) {
                if (isViewInvalidatedByTurn(existingView, turnId, rewoundTurn)) {
                    invalidatedViewIds.add(existingView.id());
                }
            }
        }

        private boolean isViewInvalidatedByTurn(SessionContextView view, String turnId, SessionContextTurn rewoundTurn) {
            if (turnId.equals(view.afterTurnId())) return true;
            return rewoundTurn != null && rewoundTurn.firstLlmSeq() != null
                    && view.afterLlmSeq() >= rewoundTurn.firstLlmSeq();
        }

        void commitOpenTurn() {
            if (rawMessages.isEmpty()) return;
            var turnId = rawMessages.getLast().turnId();
            if (turnId == null || committedTurns.containsKey(turnId) || rewoundTurnIds.contains(turnId)) return;
            var seqs = rawMessages.stream().filter(message -> turnId.equals(message.turnId()))
                    .mapToLong(SessionContextMessage::seq).summaryStatistics();
            openTurnId = turnId;
            committedTurns.put(turnId, new SessionContextTurn(turnId, maxTurnSeq + 1, SessionContextTurn.STATUS_COMPLETED,
                    false, seqs.getMin(), seqs.getMax(), false));
        }

        LlmLogSnapshot build(Path blobsDir) {
            var seqsByTurn = collectMessageSeqsByTurn();
            var intactTurns = new LinkedHashMap<String, SessionContextTurn>();
            for (var turn : committedTurns.values()) {
                if (!hasCompleteRange(turn, seqsByTurn.get(turn.turnId()))) {
                    LOGGER.warn("excluding corrupted llm log turn with missing messages, sessionId={}, turnId={}",
                            sessionId, turn.turnId());
                    continue;
                }
                boolean rewound = rewoundTurnIds.contains(turn.turnId());
                intactTurns.put(turn.turnId(), new SessionContextTurn(turn.turnId(), turn.turnSeq(), turn.status(), rewound,
                        turn.firstLlmSeq(), turn.lastLlmSeq(), turn.legacyBaseline()));
            }

            var committedMessages = new ArrayList<SessionContextMessage>();
            for (var message : rawMessages) {
                if (intactTurns.containsKey(message.turnId())) {
                    committedMessages.add(message);
                }
            }

            var committedViews = new ArrayList<SessionContextView>();
            for (var view : rawViews) {
                if (!intactTurns.containsKey(view.afterTurnId())) continue;
                boolean invalidated = invalidatedViewIds.contains(view.id()) || rewoundTurnIds.contains(view.afterTurnId());
                committedViews.add(new SessionContextView(view.id(), view.viewSeq(), view.afterTurnId(),
                        view.afterLlmSeq(), view.viewType(), view.syntheticMessagesJson(), view.keptMessageIdsJson(), invalidated));
            }
            // a turn that was taken back no longer vouches for the transcript
            var lastCommittedEventSeq = eventSeqByTurnId.entrySet().stream()
                    .filter(entry -> intactTurns.containsKey(entry.getKey()) && !rewoundTurnIds.contains(entry.getKey()))
                    .map(Map.Entry::getValue).max(Long::compare).orElse(null);
            var intactOpenTurnId = intactTurns.containsKey(openTurnId) ? openTurnId : null;
            return new LlmLogSnapshot(new ArrayList<>(intactTurns.values()), committedMessages, committedViews,
                    maxLlmSeq, maxTurnSeq, maxViewSeq, lastCommittedEventSeq, blobsDir, Map.copyOf(eventSeqByTurnId),
                    Set.copyOf(unrecordedTurnIds), intactOpenTurnId);
        }

        private Map<String, Set<Long>> collectMessageSeqsByTurn() {
            var map = new HashMap<String, Set<Long>>();
            for (var message : rawMessages) {
                if (message.turnId() != null) {
                    map.computeIfAbsent(message.turnId(), k -> new HashSet<>()).add(message.seq());
                }
            }
            return map;
        }

        private boolean hasCompleteRange(SessionContextTurn turn, Set<Long> seqs) {
            if (turn.firstLlmSeq() == null || turn.lastLlmSeq() == null || turn.firstLlmSeq() <= 0
                    || turn.lastLlmSeq() < turn.firstLlmSeq() || seqs == null) {
                return false;
            }
            for (long s = turn.firstLlmSeq(); s <= turn.lastLlmSeq(); s++) {
                if (!seqs.contains(s)) return false;
            }
            return true;
        }
    }
}
