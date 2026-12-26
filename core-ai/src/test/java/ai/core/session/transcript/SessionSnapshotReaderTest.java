package ai.core.session.transcript;

import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class SessionSnapshotReaderTest {

    @Test
    void readTranscriptIgnoresPartialTailWithoutTruncatingAndSkipsInheritedUsage(@TempDir Path dir) throws Exception {
        var sessionId = "s-readonly";
        var eventsFile = dir.resolve(sessionId + ".events.jsonl");
        var line1 = "{\"v\":1,\"seq\":1,\"ts\":100,\"turn_id\":\"t1\",\"kind\":\"turn_start\",\"inherited\":true}\n";
        var line2 = "{\"v\":1,\"seq\":2,\"ts\":101,\"turn_id\":\"t1\",\"kind\":\"turn_complete\",\"inherited\":true,\"input_tokens\":500,\"output_tokens\":200,\"cost_usd\":0.05}\n";
        var line3 = "{\"v\":1,\"seq\":3,\"ts\":200,\"turn_id\":\"t3\",\"kind\":\"turn_start\"}\n";
        var line4 = "{\"v\":1,\"seq\":4,\"ts\":201,\"turn_id\":\"t3\",\"kind\":\"turn_complete\",\"input_tokens\":100,\"output_tokens\":40,\"cost_usd\":0.01}\n";
        var partialTail = "{\"v\":1,\"seq\":5,\"ts\":300,\"turn_id\":\"t5\",\"kind\":\"assistant_text\",\"text\":\"in-fli";
        var raw = line1 + line2 + line3 + line4 + partialTail;
        Files.writeString(eventsFile, raw, StandardCharsets.UTF_8);

        var usage = SessionSnapshotReader.readUsage(dir, sessionId);
        assertEquals(100, usage.inputTokens());
        assertEquals(40, usage.outputTokens());
        assertEquals(0.01, usage.costUsd(), 1e-6);
        assertEquals(1, usage.turns());
        assertEquals(1, usage.completedTurns());
        assertEquals(raw, Files.readString(eventsFile, StandardCharsets.UTF_8));
    }

    @Test
    void llmLogReadOnlySnapshotRespectsCommitBoundaryBlobAndRewind(@TempDir Path dir) throws Exception {
        var sessionId = "s-llm";
        var largeText = "中文内容".repeat(4000);
        assertTrue(largeText.getBytes(StandardCharsets.UTF_8).length > LlmContextLogStore.BLOB_THRESHOLD_UTF8_BYTES);

        try (var store = LlmContextLogStore.open(dir, sessionId)) {
            var m1 = store.appendMessage("t1", Message.of(RoleType.USER, "hello"), false);
            var m2 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, largeText), false);
            assertNotNull(m2.blobRef());
            assertTrue(m2.blobRef().startsWith(LlmContextLogStore.BLOB_PREFIX));
            store.appendTurnCommit("t1", m1.seq(), m2.seq(), 2L, false);

            var m3 = store.appendMessage("t2", Message.of(RoleType.USER, "second"), false);
            var m4 = store.appendMessage("t2", Message.of(RoleType.ASSISTANT, "second reply"), false);
            store.appendCompressionView("t2", m4.seq(), SessionContextView.TYPE_MANUAL_COMPACT,
                    List.of(Message.of(RoleType.ASSISTANT, "compressed summary")), List.of(m3.id(), m4.id()));
            store.appendTurnCommit("t2", m3.seq(), m4.seq(), 4L, false);
            store.appendTurnRewind("t2");

            store.appendMessage("t3-uncommitted", Message.of(RoleType.USER, "inflight"), false);
        }

        var logFile = dir.resolve(sessionId + LlmContextLogStore.FILE_SUFFIX);
        Files.writeString(logFile, "{\"kind\":\"llm_message\",\"partial\":true", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        var snapshot = SessionSnapshotReader.readLlmLog(dir, sessionId);
        assertEquals(2, snapshot.turns().size());
        var projected = SessionContextProjector.project(
                snapshot.turns(), snapshot.messages(), snapshot.views(),
                snapshot::readBlob, ContextProjectionOptions.forResume());

        assertEquals(2, projected.size());
        assertEquals("hello", projected.get(0).getTextContent());
        assertEquals(largeText, projected.get(1).getTextContent());
    }

    @Test
    void writerTruncatesPartialTailBeforeAppendingAndPreservesMultiPartBlobs(@TempDir Path dir) throws Exception {
        var sessionId = "s-tail";
        var largeFirst = "甲".repeat(12_000);
        try (var store = LlmContextLogStore.open(dir, sessionId)) {
            var m1 = store.appendMessage("t1", Message.of(new Message.MessageRecord(
                    RoleType.USER,
                    List.of(Content.of(largeFirst), Content.of("second part hint")),
                    null, null, null, null)), false);
            var m2 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, "ok"), false);
            store.appendTurnCommit("t1", m1.seq(), m2.seq(), 2L, false);
        }
        var logFile = dir.resolve(sessionId + LlmContextLogStore.FILE_SUFFIX);
        Files.writeString(logFile, "{\"v\":1,\"kind\":\"llm_message\",\"half", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        try (var reopened = LlmContextLogStore.open(dir, sessionId)) {
            var m3 = reopened.appendMessage("t2", Message.of(RoleType.USER, "after crash"), false);
            var m4 = reopened.appendMessage("t2", Message.of(RoleType.ASSISTANT, "recovered"), false);
            reopened.appendTurnCommit("t2", m3.seq(), m4.seq(), 4L, false);
        }

        var snapshot = SessionSnapshotReader.readLlmLog(dir, sessionId);
        assertEquals(2, snapshot.turns().size());
        var projected = SessionContextProjector.project(
                snapshot.turns(), snapshot.messages(), snapshot.views(),
                snapshot::readBlob, ContextProjectionOptions.forResume());
        assertEquals(4, projected.size());
        assertEquals(2, projected.get(0).content.size());
        assertEquals(largeFirst, projected.get(0).getTextContent());
        assertEquals("second part hint", projected.get(0).content.get(1).text);
        assertEquals("after crash", projected.get(2).getTextContent());
    }

    @Test
    void excludesCorruptedTurnWithMissingSeqInCommittedRange(@TempDir Path dir) throws Exception {
        var sessionId = "s-corrupt-turn";
        var logFile = dir.resolve(sessionId + LlmContextLogStore.FILE_SUFFIX);
        var content = "{\"v\":1,\"kind\":\"llm_message\",\"id\":\"m1\",\"turn_id\":\"t1\",\"seq\":1,\"role\":\"USER\",\"payload_json\":\"{\\\"role\\\":\\\"USER\\\",\\\"content\\\":[{\\\"type\\\":\\\"TEXT\\\",\\\"text\\\":\\\"ok\\\"}]}\"}\n"
                + "{\"v\":1,\"kind\":\"llm_message\",\"id\":\"m2\",\"turn_id\":\"t1\",\"seq\":2,\"role\":\"ASSISTANT\",\"payload_json\":\"{\\\"role\\\":\\\"ASSISTANT\\\",\\\"content\\\":[{\\\"type\\\":\\\"TEXT\\\",\\\"text\\\":\\\"yes\\\"}]}\"}\n"
                + "{\"v\":1,\"kind\":\"turn_commit\",\"turn_id\":\"t1\",\"turn_seq\":1,\"first_llm_seq\":1,\"last_llm_seq\":2}\n"
                + "{corrupted line for seq 3\n"
                + "{\"v\":1,\"kind\":\"llm_message\",\"id\":\"m4\",\"turn_id\":\"t2\",\"seq\":4,\"role\":\"ASSISTANT\",\"payload_json\":\"{\\\"role\\\":\\\"ASSISTANT\\\",\\\"content\\\":[{\\\"type\\\":\\\"TEXT\\\",\\\"text\\\":\\\"partial\\\"}]}\"}\n"
                + "{\"v\":1,\"kind\":\"turn_commit\",\"turn_id\":\"t2\",\"turn_seq\":2,\"first_llm_seq\":3,\"last_llm_seq\":4}\n";
        Files.writeString(logFile, content, StandardCharsets.UTF_8);

        var snapshot = SessionSnapshotReader.readLlmLog(dir, sessionId);
        assertEquals(1, snapshot.turns().size());
        assertEquals("t1", snapshot.turns().getFirst().turnId());
    }

    @Test
    void transcriptStartupSkipsSpuriousRewindWhenCoveredByLlmLogAndUnifiesInheritedUsage(@TempDir Path dir) {
        var metadata = new TranscriptMetadata("ws", "test", "cli", () -> "model", () -> "low");
        var count = new AtomicInteger(3);
        try (var store = TranscriptStore.open(dir, "s-sync")) {
            var recorder = new TranscriptRecorder(store, metadata, count::get, r -> { });
            recorder.sessionStart(List.of());
            var inheritedStart = new TranscriptRecord();
            inheritedStart.seq = store.maxSeq() + 1;
            inheritedStart.ts = System.currentTimeMillis();
            inheritedStart.kind = TranscriptKinds.TURN_START;
            inheritedStart.turnId = "t" + inheritedStart.seq;
            inheritedStart.put("inherited", Boolean.TRUE);
            store.append(inheritedStart);
            var inheritedComplete = new TranscriptRecord();
            inheritedComplete.seq = store.maxSeq() + 1;
            inheritedComplete.ts = System.currentTimeMillis();
            inheritedComplete.kind = TranscriptKinds.TURN_COMPLETE;
            inheritedComplete.turnId = inheritedStart.turnId;
            inheritedComplete.put("input_tokens", 500L);
            inheritedComplete.put("output_tokens", 200L);
            inheritedComplete.put("cost_usd", 0.5);
            inheritedComplete.put("message_count", 3L);
            store.append(inheritedComplete);

            var own = new TranscriptRecorder(store, metadata, count::get, r -> { });
            own.beginTurn(List.of(new TranscriptInput("hi", List.of(), null)), "user", "model", "low");
            var complete = TurnCompleteEvent.of("s-sync", "hello");
            complete.inputTokens = 100L;
            complete.outputTokens = 50L;
            complete.costUsd = 0.02;
            own.completeTurn(complete);
        }

        try (var reopened = TranscriptStore.open(dir, "s-sync")) {
            var lastEventSeq = reopened.maxSeq();
            var restoredWithoutSystem = List.of(Message.of(RoleType.USER, "hi"), Message.of(RoleType.ASSISTANT, "hello"));
            var result = new TranscriptStartup(reopened, metadata, restoredWithoutSystem, new CommittedContextLog(lastEventSeq, List.of())).start();
            assertFalse(result.append().stream().anyMatch(r -> TranscriptKinds.REWIND.equals(r.kind)));
            assertEquals(100L, result.seed().inputTokens());
            assertEquals(50L, result.seed().outputTokens());

            var recorder = new TranscriptRecorder(reopened, metadata, () -> 2, r -> { });
            var ownRewound = recorder.rewindLast();
            assertEquals(100L, ownRewound.inputTokens());
            var inheritedRewound = recorder.rewindLast();
            assertTrue(inheritedRewound.isEmpty());
        }
    }
}
