package ai.core.session.transcript;

import ai.core.agent.AgentPersistence;
import ai.core.agent.NodeStatus;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.FileSessionPersistence;
import ai.core.session.SessionLoad;
import ai.core.session.SessionLoads;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.SessionContextMessage;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextView;
import core.framework.json.JSON;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests local read-only session forking, blob independence, pre/post compaction cutoffs,
 * legacy fallback, and zero double-billing on inherited turns.
 *
 * @author xander
 */
class LocalSessionForkerTest {
    @TempDir
    Path dir;

    @Test
    void forksPreAndPostCompactionIndependentlyFromParentBlobs() {
        var sourceId = "cli-src-1";
        var bigToolOutput = "X".repeat(LlmContextLogStore.BLOB_THRESHOLD_UTF8_BYTES + 2048);
        try (var store = LlmContextLogStore.open(dir, sourceId)) {
            var u1 = store.appendMessage("t1", Message.of(RoleType.USER, "first question"), false);
            store.appendMessage("t1", Message.of(RoleType.ASSISTANT, null, null, null,
                    List.of(FunctionCall.of("c1", "function", "read_file", "{\"path\":\"a.txt\"}")), ""), false);
            store.appendMessage("t1", Message.of(RoleType.TOOL, bigToolOutput, "read_file", "c1", null), false);
            var a1 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, "first answer"), false);
            store.appendTurnCommit("t1", u1.seq(), a1.seq(), 2L, false);

            var u2 = store.appendMessage("t2", Message.of(RoleType.USER, "second question"), false);
            var a2 = store.appendMessage("t2", Message.of(RoleType.ASSISTANT, "second answer"), false);
            store.appendCompressionView("t2", a2.seq(), SessionContextView.TYPE_MANUAL_COMPACT,
                    List.of(Message.of(RoleType.USER, "summary of turn 1")), List.of(u2.id(), a2.id()));
            store.appendTurnCommit("t2", u2.seq(), a2.seq(), 4L, false);
        }

        var preCompact = LocalSessionForker.fork(dir, sourceId, "cli-fork-pre", 1L);
        assertEquals(1L, preCompact.forkedTurnSeq());
        assertEquals(4, preCompact.messageCount());

        var postCompact = LocalSessionForker.fork(dir, sourceId, "cli-fork-post");
        assertEquals(2L, postCompact.forkedTurnSeq());
        assertEquals(3, postCompact.messageCount());

        LlmContextLogStore.delete(dir, sourceId);

        var preSnap = SessionSnapshotReader.readLlmLog(dir, "cli-fork-pre");
        var preMessages = SessionContextProjector.project(
                preSnap.turns(), preSnap.messages(), preSnap.views(), preSnap::readBlob,
                ContextProjectionOptions.forResume());
        assertEquals(4, preMessages.size());
        assertEquals(bigToolOutput, preMessages.get(2).getJoinedTextContent());
        assertTrue(preSnap.messages().stream().allMatch(SessionContextMessage::inherited));

        var postSnap = SessionSnapshotReader.readLlmLog(dir, "cli-fork-post");
        var postMessages = SessionContextProjector.project(
                postSnap.turns(), postSnap.messages(), postSnap.views(), postSnap::readBlob,
                ContextProjectionOptions.forResume());
        assertEquals(3, postMessages.size());
        assertEquals("summary of turn 1", postMessages.get(0).getJoinedTextContent());
        assertEquals("second answer", postMessages.get(2).getJoinedTextContent());

        var prePostFork = LocalSessionForker.fork(dir, "cli-fork-post", "cli-fork-grandchild", 1L);
        assertEquals(4, prePostFork.messageCount());
    }

    @Test
    void inheritedTranscriptTurnsAreExcludedFromUsageAccounting() {
        var sourceId = "cli-billed-src";
        try (var transcript = TranscriptStore.open(dir, sourceId)) {
            var start = new TranscriptRecord();
            start.seq = 1;
            start.ts = 1000L;
            start.turnId = "turn-1";
            start.kind = TranscriptKinds.TURN_START;
            start.put("user_message", "hello");
            transcript.append(start);

            var complete = new TranscriptRecord();
            complete.seq = 2;
            complete.ts = 2000L;
            complete.turnId = "turn-1";
            complete.kind = TranscriptKinds.TURN_COMPLETE;
            complete.put("input_tokens", 1200L);
            complete.put("output_tokens", 400L);
            complete.put("cost_usd", 0.05);
            transcript.append(complete);
        }
        try (var store = LlmContextLogStore.open(dir, sourceId)) {
            var m1 = store.appendMessage("t1", Message.of(RoleType.USER, "hello"), false);
            var m2 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, "world"), false);
            store.appendTurnCommit("t1", m1.seq(), m2.seq(), 2L, false);
        }

        var parentUsage = SessionSnapshotReader.readUsage(dir, sourceId);
        assertEquals(1200L, parentUsage.inputTokens());
        assertEquals(1, parentUsage.turns());

        LocalSessionForker.fork(dir, sourceId, "cli-billed-child");

        var childUsage = SessionSnapshotReader.readUsage(dir, "cli-billed-child");
        assertEquals(0L, childUsage.inputTokens());
        assertEquals(0L, childUsage.outputTokens());
        assertEquals(0.0, childUsage.costUsd());
        assertEquals(0, childUsage.turns());

        var childRecords = SessionSnapshotReader.readTranscriptRecords(dir, "cli-billed-child");
        assertEquals(2, childRecords.size());
        assertEquals(Boolean.TRUE, childRecords.getFirst().bool("inherited"));
    }

    @Test
    void forksLegacyDataOnlySessionAndRejectsSubagentIds() {
        var persistence = new FileSessionPersistence(dir.toString());
        var legacyDomain = AgentPersistence.AgentPersistenceDomain.of(List.of(
                Message.of(RoleType.USER, "legacy q1"),
                Message.of(RoleType.ASSISTANT, "legacy a1"),
                Message.of(RoleType.USER, "legacy q2"),
                Message.of(RoleType.ASSISTANT, "legacy a2")), null, NodeStatus.COMPLETED);
        persistence.save("cli-legacy", JSON.toJSON(legacyDomain));

        assertThrows(IllegalArgumentException.class,
                () -> LocalSessionForker.fork(dir, "cli-legacy~sub~sa-1", "cli-child"));
        assertThrows(IllegalArgumentException.class,
                () -> LocalSessionForker.fork(dir, "cli-legacy", "cli-child~sub~sa-1"));

        var forked = LocalSessionForker.fork(dir, "cli-legacy", "cli-legacy-fork", 1L);
        assertEquals(2, forked.messageCount());
        assertTrue(SessionSnapshotReader.hasRecoverableLlmLog(dir, "cli-legacy-fork"));
        var load = SessionLoads.load(persistence, "cli-legacy-fork");
        assertTrue(load instanceof SessionLoad.Ok);
        var ok = (SessionLoad.Ok) load;
        assertEquals(2, ok.domain().messages.size());
        assertEquals("legacy a1", ok.domain().messages.get(1).getJoinedTextContent());
        assertFalse(ok.domain().history.isEmpty());
    }

    @Test
    void preservesPostCompressionReplyWhenAutoCompactionOccursMidTurn() {
        var sourceId = "cli-midturn-src";
        try (var store = LlmContextLogStore.open(dir, sourceId)) {
            var u1 = store.appendMessage("t1", Message.of(RoleType.USER, "q1"), false);
            var a1 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, "a1"), false);
            store.appendTurnCommit("t1", u1.seq(), a1.seq(), 2L, false);

            var u2 = store.appendMessage("t2", Message.of(RoleType.USER, "q2"), false);
            store.appendCompressionView("t2", u2.seq(), SessionContextView.TYPE_AUTO_COMPRESSION,
                    List.of(Message.of(RoleType.USER, "compressed summary before model")), List.of(u2.id()));
            var a2 = store.appendMessage("t2", Message.of(RoleType.ASSISTANT, "mid-turn final answer"), false);
            store.appendTurnCommit("t2", u2.seq(), a2.seq(), 4L, false);
        }

        LocalSessionForker.fork(dir, sourceId, "cli-midturn-child");
        var childSnap = SessionSnapshotReader.readLlmLog(dir, "cli-midturn-child");
        var projected = SessionContextProjector.project(
                childSnap.turns(), childSnap.messages(), childSnap.views(), childSnap::readBlob,
                ContextProjectionOptions.forResume());
        assertEquals(3, projected.size());
        assertEquals("compressed summary before model", projected.get(0).getJoinedTextContent());
        assertEquals("q2", projected.get(1).getJoinedTextContent());
        assertEquals("mid-turn final answer", projected.get(2).getJoinedTextContent());
    }
}
