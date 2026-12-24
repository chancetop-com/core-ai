package ai.core.session.context;

import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class SessionContextProjectorTest {
    private static SessionContextMessage msg(String id, String turnId, long seq, Message message, String blobRef) {
        return new SessionContextMessage(id, turnId, seq, message.role, MessageSerializer.toJson(message), blobRef, false);
    }

    @Test
    void projectsPreCompactionAndPostCompactionPointsAccurately() {
        var t1 = new SessionContextTurn("t1", 1, SessionContextTurn.STATUS_COMPLETED, false, 1L, 4L, false);
        var t2 = new SessionContextTurn("t2", 2, SessionContextTurn.STATUS_COMPLETED, false, 5L, 6L, false);
        var t3 = new SessionContextTurn("t3", 3, SessionContextTurn.STATUS_COMPLETED, false, 7L, 8L, false);

        var sys = msg("m0", "t1", 1, Message.of(RoleType.SYSTEM, "old system prompt"), null);
        var u1 = msg("m1", "t1", 2, Message.of(RoleType.USER, "read config"), null);
        var call = FunctionCall.of("call-1", "function", "read_file", "{\"path\":\"a.txt\"}");
        call.extraContent = Map.of("google", Map.of("thought_signature", "sig-xyz-123"));
        var a1Call = msg("m2", "t1", 3, Message.of(RoleType.ASSISTANT, "", null, null, List.of(call), ""), null);
        var a1Tool = msg("m3", "t1", 4, Message.of(RoleType.TOOL, "", "read_file", "call-1", null), "blob-1");
        var u2 = msg("m4", "t2", 5, Message.of(RoleType.USER, "second question"), null);
        var a2 = msg("m5", "t2", 6, Message.of(RoleType.ASSISTANT, "second answer"), null);
        var u3 = msg("m6", "t3", 7, Message.of(RoleType.USER, "after compact"), null);
        var a3 = msg("m7", "t3", 8, Message.of(RoleType.ASSISTANT, "post compact answer"), null);

        var synthCall = FunctionCall.of("comp-1", "function", "memory_compress", "{}");
        var synth1 = Message.of(RoleType.ASSISTANT, "", null, null, List.of(synthCall), "");
        var synth2 = Message.of(RoleType.TOOL, "summary of t1", "memory_compress", "comp-1", null);
        var view = new SessionContextView("v1", 1, "t2", 6L, SessionContextView.TYPE_AUTO_COMPRESSION,
                MessageSerializer.toJsonList(List.of(synth1, synth2)),
                MessageSerializer.toStringListJson(List.of("m4", "m5")),
                false);

        var turns = List.of(t1, t2, t3);
        var messages = List.of(sys, u1, a1Call, a1Tool, u2, a2, u3, a3);
        var views = List.of(view);

        var preCompact = SessionContextProjector.project(turns, messages, views,
                ref -> "blob-1".equals(ref) ? "config=true" : null,
                ContextProjectionOptions.forFork(4L, false));
        assertEquals(3, preCompact.size());
        assertEquals(RoleType.USER, preCompact.get(0).role);
        assertEquals("read config", preCompact.get(0).getTextContent());
        assertEquals(RoleType.ASSISTANT, preCompact.get(1).role);
        assertNotNull(preCompact.get(1).toolCalls.getFirst().extraContent);
        assertEquals(Map.of("thought_signature", "sig-xyz-123"), preCompact.get(1).toolCalls.getFirst().extraContent.get("google"));
        assertEquals(RoleType.TOOL, preCompact.get(2).role);
        assertEquals("config=true", preCompact.get(2).getTextContent());

        var postCompact = SessionContextProjector.project(turns, messages, views,
                ref -> "config=true",
                ContextProjectionOptions.forResume());
        assertEquals(6, postCompact.size());
        assertEquals("memory_compress", postCompact.get(0).toolCalls.getFirst().function.name);
        assertEquals("summary of t1", postCompact.get(1).getTextContent());
        assertEquals("second question", postCompact.get(2).getTextContent());
        assertEquals("second answer", postCompact.get(3).getTextContent());
        assertEquals("after compact", postCompact.get(4).getTextContent());
        assertEquals("post compact answer", postCompact.get(5).getTextContent());
    }

    @Test
    void filtersRewoundAndFailedTurnsInBothBranchesAndFoldsToolsWhenRequested() {
        var t1 = new SessionContextTurn("t1", 1, SessionContextTurn.STATUS_COMPLETED, false, 1L, 3L, false);
        var t2 = new SessionContextTurn("t2", 2, SessionContextTurn.STATUS_FAILED, false, 4L, 5L, false);
        var t3 = new SessionContextTurn("t3", 3, SessionContextTurn.STATUS_COMPLETED, true, 6L, 7L, false);
        var t4 = new SessionContextTurn("t4", 4, SessionContextTurn.STATUS_COMPLETED, false, 8L, 9L, false);

        var u1 = msg("m1", "t1", 1, Message.of(RoleType.USER, "run tool"), null);
        var call = FunctionCall.of("c1", "function", "search", "{\"q\":\"core\"}");
        var a1 = msg("m2", "t1", 2, Message.of(RoleType.ASSISTANT, "searching", null, null, List.of(call), ""), null);
        var tr1 = msg("m3", "t1", 3, Message.of(RoleType.TOOL, "hit-1", "search", "c1", null), null);
        var uFail = msg("m4", "t2", 4, Message.of(RoleType.USER, "failed input"), null);
        var aFail = msg("m5", "t2", 5, Message.of(RoleType.ASSISTANT, "Error: boom"), null);
        var uRewound = msg("m6", "t3", 6, Message.of(RoleType.USER, "rewound input"), null);
        var aRewound = msg("m7", "t3", 7, Message.of(RoleType.ASSISTANT, "rewound answer"), null);
        var u4 = msg("m8", "t4", 8, Message.of(RoleType.USER, "final q"), null);
        var a4 = msg("m9", "t4", 9, Message.of(RoleType.ASSISTANT, "final a"), null);

        var folded = SessionContextProjector.project(
                List.of(t1, t2, t3, t4),
                List.of(u1, a1, tr1, uFail, aFail, uRewound, aRewound, u4, a4),
                List.of(),
                null,
                ContextProjectionOptions.forFork(9L, true));

        assertEquals(4, folded.size());
        assertEquals("run tool", folded.get(0).getTextContent());
        assertEquals(RoleType.ASSISTANT, folded.get(1).role);
        assertNull(folded.get(1).toolCalls);
        assertTrue(folded.get(1).getTextContent().contains("[Tool Call: search"));
        assertTrue(folded.get(1).getTextContent().contains("hit-1"));
        assertEquals("final q", folded.get(2).getTextContent());
        assertEquals("final a", folded.get(3).getTextContent());
    }
}
