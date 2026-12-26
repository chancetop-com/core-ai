package ai.core.session;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.context.SessionContextView;
import ai.core.session.transcript.LlmContextLogStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Subagent thread files live next to their session under the {@code ~sub~} namespace: they never show
 * up as sessions, and deleting a session takes its threads with it.
 *
 * @author stephen
 */
class FileSessionPersistenceTest {

    @Test
    void subagentFilesAreHiddenFromListingsAndDeletedWithTheirSession() throws Exception {
        Path dir = Files.createTempDirectory("session-persistence-test");
        try {
            var persistence = new FileSessionPersistence(dir.toString());
            persistence.save("s1", "{\"messages\":[]}");
            persistence.save("s1~sub~sa-1", "{}");
            persistence.save("s1~sub~_index", "{}");
            persistence.save("s2", "{}");

            var ids = persistence.listSessions().stream().map(SessionPersistence.SessionInfo::id).sorted().toList();
            assertEquals(List.of("s1", "s2"), ids, "thread files must not be listed as sessions");

            persistence.delete(List.of("s1"));

            assertFalse(Files.exists(dir.resolve("s1.data")));
            assertFalse(Files.exists(dir.resolve("s1~sub~sa-1.data")), "thread data must go with the session");
            assertFalse(Files.exists(dir.resolve("s1~sub~_index.data")), "the thread index must go with the session");
            assertTrue(Files.exists(dir.resolve("s2.data")), "other sessions must be untouched");
        } finally {
            core.framework.util.Files.deleteDir(dir);
        }
    }

    @Test
    void rejectsUnsafeIdsAndKeepsBlankFilesReadable(@TempDir Path dir) throws Exception {
        var persistence = new FileSessionPersistence(dir.toString());
        assertThrows(IllegalArgumentException.class, () -> persistence.save("../escape", "{}"));
        assertThrows(IllegalArgumentException.class, () -> persistence.load("a/b"));
        assertThrows(IllegalArgumentException.class, () -> persistence.delete(List.of("a\\b")));

        persistence.save("blank", "");
        assertEquals("", persistence.load("blank").orElseThrow());
        assertEquals(SessionLoadState.CORRUPT, new SessionManager(persistence).title("blank").state());
    }

    @Test
    void recognizesLlmLogOnlySessionRecoversViaSessionLoadsAndDeletesCascade(@TempDir Path dir) {
        var persistence = new FileSessionPersistence(dir.toString());
        assertThrows(IllegalArgumentException.class, () -> FileSessionPersistence.rejectSubagentId("s1~sub~sa-1"));

        try (var store = LlmContextLogStore.open(dir, "s-llm-only")) {
            var m1 = store.appendMessage("t1", Message.of(RoleType.USER, "hello from llm log"), false);
            var m2 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, "hi back"), false);
            store.appendTurnCommit("t1", m1.seq(), m2.seq(), 2L, false);
        }

        assertTrue(persistence.exists("s-llm-only"));
        assertEquals(List.of("s-llm-only"), persistence.listSessions().stream().map(SessionPersistence.SessionInfo::id).toList());

        var load = SessionLoads.load(persistence, "s-llm-only");
        assertTrue(load instanceof SessionLoad.Ok);
        var ok = (SessionLoad.Ok) load;
        assertEquals(2, ok.domain().messages.size());
        assertEquals("hello from llm log", new SessionManager(persistence).title("s-llm-only").text());

        persistence.delete(List.of("s-llm-only"));
        assertFalse(persistence.exists("s-llm-only"));
        assertFalse(LlmContextLogStore.exists(dir, "s-llm-only"));
    }

    @Test
    void llmLogFallbackRestoresCompressedMessagesAndFullDisplayHistory(@TempDir Path dir) {
        var persistence = new FileSessionPersistence(dir.toString());
        try (var store = LlmContextLogStore.open(dir, "s-compressed-fallback")) {
            var m1 = store.appendMessage("t1", Message.of(RoleType.USER, "original first question"), false);
            var m2 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, "first answer"), false);
            store.appendTurnCommit("t1", m1.seq(), m2.seq(), 2L, false);

            var m3 = store.appendMessage("t2", Message.of(RoleType.USER, "second question"), false);
            var m4 = store.appendMessage("t2", Message.of(RoleType.ASSISTANT, "second answer"), false);
            store.appendTurnCommit("t2", m3.seq(), m4.seq(), 4L, false);

            store.appendCompressionView("t2", m4.seq(), SessionContextView.TYPE_MANUAL_COMPACT,
                    List.of(Message.of(RoleType.USER, "summary of turn 1")), List.of(m3.id(), m4.id()));
        }

        var load = SessionLoads.load(persistence, "s-compressed-fallback");
        assertTrue(load instanceof SessionLoad.Ok);
        var ok = (SessionLoad.Ok) load;
        assertEquals(3, ok.domain().messages.size());
        assertEquals("summary of turn 1", ok.domain().messages.get(0).getJoinedTextContent());
        assertEquals(4, ok.domain().history.size());
        assertEquals("original first question", ok.domain().history.get(0).getJoinedTextContent());
        assertEquals("second answer", ok.domain().history.get(3).getJoinedTextContent());
        assertEquals("original first question", new SessionManager(persistence).title("s-compressed-fallback").text());
    }

    @Test
    void sessionKilledInItsFirstTurnStaysDiscoverable(@TempDir Path dir) {
        var persistence = new FileSessionPersistence(dir.toString());
        try (var store = LlmContextLogStore.open(dir, "s-uncommitted")) {
            store.appendMessage("t1", Message.of(RoleType.USER, "crashed before commit"), false);
        }

        assertTrue(persistence.exists("s-uncommitted"));
        assertEquals(1, persistence.listSessions().size());
        var load = SessionLoads.load(persistence, "s-uncommitted");
        assertTrue(load instanceof SessionLoad.Ok);
        assertEquals("crashed before commit", ((SessionLoad.Ok) load).domain().messages.getFirst().getJoinedTextContent());
        assertEquals("crashed before commit", new SessionManager(persistence).title("s-uncommitted").text());
    }

    @Test
    void discardedFirstTurnIsNotDiscoverable(@TempDir Path dir) {
        var persistence = new FileSessionPersistence(dir.toString());
        try (var store = LlmContextLogStore.open(dir, "s-discarded")) {
            store.appendMessage("t1", Message.of(RoleType.USER, "stopped by the user"), false);
            store.appendTurnRewind("t1");
        }

        assertFalse(persistence.exists("s-discarded"));
        assertTrue(persistence.listSessions().isEmpty());
        assertTrue(SessionLoads.load(persistence, "s-discarded") instanceof SessionLoad.Missing);
    }
}
