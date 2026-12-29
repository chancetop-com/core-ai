package ai.core.server.yearreview;

import ai.core.schedule.ScheduledTask;
import ai.core.server.yearreview.YearReviewStats.Creations;
import ai.core.server.yearreview.YearReviewStatsStore.AgentUse;
import ai.core.server.yearreview.YearReviewStatsStore.ConversationTitle;
import ai.core.server.yearreview.YearReviewStatsStore.MessageSlot;
import ai.core.tool.tools.ScheduledTaskTool;
import core.framework.internal.db.DatabaseImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real statements, because the rules about whose text counts live in SQL.
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
class PgYearReviewStatsStoreTest {
    private static final ZonedDateTime FROM = ZonedDateTime.parse("2026-01-01T00:00:00+08:00");
    private static final ZonedDateTime TO = ZonedDateTime.parse("2027-01-01T00:00:00+08:00");
    private static final ZonedDateTime NOON = ZonedDateTime.parse("2026-05-20T12:01:00+08:00");
    private static final DatabaseImpl DATABASE = YearReviewTestDatabase.open(PgYearReviewSlotRow.class, PgYearReviewAgentRow.class,
        PgYearReviewTitleRow.class, PgYearReviewCountRow.class, PgYearReviewMediaRow.class, PgYearReviewRecordsRow.class);

    @AfterAll
    static void closeDatabase() {
        DATABASE.close();
    }

    private final PgYearReviewStatsStore store = new PgYearReviewStatsStore();
    private String user;

    @BeforeEach
    void setUp() {
        store.database = DATABASE;
        user = "user-" + UUID.randomUUID();
    }

    @Test
    void countsWhatThePersonTyped() {
        var chat = session("agent-1", "chat");
        message(chat, "user", "how do I read this trace?", NOON);
        message(chat, "user", "and this one?", NOON.plusMinutes(3));
        message(chat, "agent", "like this", NOON.plusMinutes(4));
        message(chat, "user", null, NOON.plusHours(2));
        var legacy = session("agent-1", null);
        message(legacy, "user", "an old conversation", NOON);
        var desktop = session("agent-2", "desktop");
        message(desktop, "user", "from the desktop app", NOON);

        var slots = store.messageSlots(user, FROM, TO);
        assertEquals(List.of(NOON.plusMinutes(3).toInstant(), NOON.plusHours(2).toInstant()), slots.stream().map(slot -> slot.lastAt().toInstant()).toList());
        assertEquals(List.of(4L, 1L), slots.stream().map(MessageSlot::messages).toList());
        assertEquals(List.of(new AgentUse("agent-1", 2, 4), new AgentUse("agent-2", 1, 1)), store.agentUse(user, FROM, TO));
    }

    @Test
    void leavesOutTextThePersonDidNotWrite() {
        for (var source : List.of("api", "a2a", "hub", "channel")) message(session("agent-1", source), "user", "from a program or a peer", NOON);
        var chat = session("agent-1", "chat");
        var task = new ScheduledTask();
        task.name = "daily report";
        task.input = "write the report";
        message(chat, "user", ScheduledTaskTool.buildTriggerMessage(task), NOON);
        message(session(null, "chat"), "user", "a test chat in the agent editor", NOON);
        var secondArm = session("agent-1", "chat");
        update(secondArm, "comparison_variant = ?", "b");
        message(secondArm, "user", "same question as in arm a", NOON);
        var internal = session("agent-1", "chat");
        update(internal, "internal_access_scope = ?", "INTERNAL_DERIVED");
        message(internal, "user", "derived", NOON);
        var deleted = session("agent-1", "chat");
        update(deleted, "deleted_at = ?", NOON.plusDays(1));
        message(deleted, "user", "please forget this", NOON);
        message(sessionOf("someone-else", "agent-1", "chat"), "user", "not mine", NOON);

        assertTrue(store.messageSlots(user, FROM, TO).isEmpty());
        assertTrue(store.agentUse(user, FROM, TO).isEmpty());
        assertTrue(store.conversationTitles(user, FROM, TO, 10).isEmpty());
    }

    @Test
    void countsOnlyNewMessagesOfAFork() {
        var forkedAt = NOON.plusDays(2);
        var sharedByColleague = session("agent-1", "chat");
        update(sharedByColleague, "forked_at = ?", forkedAt);
        message(sharedByColleague, "user", "written by the colleague, copied at the time of the fork", forkedAt);
        var ownFork = session(null, "chat");
        update(ownFork, "forked_at = ?", forkedAt);
        message(ownFork, "user", "already counted in the original conversation", NOON);
        message(ownFork, "user", "a new question", forkedAt.plusMinutes(1));

        var slots = store.messageSlots(user, FROM, TO);

        assertEquals(1, slots.size());
        assertEquals(1, slots.getFirst().messages());
        assertEquals(forkedAt.plusMinutes(1).toInstant(), slots.getFirst().lastAt().toInstant());
        assertTrue(store.conversationTitles(user, FROM, TO, 10).isEmpty());
    }

    @Test
    void theYearIncludesItsFirstMomentAndExcludesTheNextYear() {
        var chat = session("agent-1", "chat");
        message(chat, "user", "last year", FROM.minusSeconds(1));
        message(chat, "user", "first moment", FROM);
        message(chat, "user", "last moment", TO.minusSeconds(1));
        message(chat, "user", "next year", TO);

        assertEquals(List.of(FROM.toInstant(), TO.minusSeconds(1).toInstant()),
            store.messageSlots(user, FROM, TO).stream().map(slot -> slot.lastAt().toInstant()).toList());
    }

    @Test
    void ordersTitlesByHowMuchThePersonWrote() {
        var small = session("agent-1", "chat");
        update(small, "title = ?", "a quick question");
        message(small, "user", "one", NOON);
        var big = session("agent-1", "chat");
        update(big, "title = ?", "quarterly report");
        message(big, "user", "one", NOON);
        message(big, "user", "two", NOON.plusMinutes(1));
        var untitled = session("agent-1", "chat");
        update(untitled, "title = ?", (Object) null);
        message(untitled, "user", "one", NOON);

        assertEquals(List.of(new ConversationTitle(big, "quarterly report"), new ConversationTitle(small, "a quick question")),
            store.conversationTitles(user, FROM, TO, 10));
        assertEquals(List.of(new ConversationTitle(big, "quarterly report")), store.conversationTitles(user, FROM, TO, 1));
    }

    @Test
    void noticesWhenAConversationWasDeleted() {
        var kept = session("agent-1", "chat");
        var deleted = session("agent-1", "chat");

        assertTrue(store.allStillThere(List.of()));
        assertTrue(store.allStillThere(List.of(kept, deleted)));
        update(deleted, "deleted_at = ?", NOON);
        assertFalse(store.allStillThere(List.of(kept, deleted)));
    }

    @Test
    void countsAgentsThePersonBuiltThisYear() {
        agent("AGENT", Boolean.FALSE, null, NOON);
        agent("AGENT", null, null, NOON);
        agent("LLM_CALL", Boolean.FALSE, null, NOON);
        agent("AGENT", Boolean.FALSE, "default-assistant", NOON);
        agent("AGENT", Boolean.TRUE, null, NOON);
        agent("AGENT", Boolean.FALSE, null, FROM.minusDays(1));

        assertEquals(new Creations(0, 0, 2), store.creations(user, FROM, TO));
    }

    @Test
    void countsPicturesAndVideosThePersonAskedFor() {
        media("image", null, NOON);
        media("image", null, NOON);
        media("video", null, NOON);
        media(null, null, NOON);
        media("speech", null, NOON);
        media("image", null, FROM.minusDays(1));
        update("app.media_jobs", media("image", null, NOON), "completed_at = ?", null);
        update("app.media_jobs", media("image", null, NOON), "agent_run_id = ?", "run-1");

        assertEquals(new Creations(2, 2, 0), store.creations(user, FROM, TO));
    }

    @Test
    void mediaGoesWithTheChatItWasMadeIn() {
        media("image", session("agent-1", "chat"), NOON);
        media("image", "a chat that only the desktop app knows", NOON);
        var deleted = session("agent-1", "chat");
        update(deleted, "deleted_at = ?", NOON);
        media("image", deleted, NOON);
        media("image", session(null, "chat"), NOON);
        media("image", session("agent-1", "scheduled"), NOON);

        assertEquals(new Creations(2, 0, 0), store.creations(user, FROM, TO));
    }

    @Test
    void knowsWhenTheRecordsBegin() {
        var first = ZonedDateTime.parse("1990-04-14T09:00:00+08:00");
        var chat = session("agent-1", "chat");
        message(chat, "user", "the first message anybody ever wrote here", first);

        assertEquals(first.toInstant(), store.firstRecord().orElseThrow().toInstant());

        DATABASE.execute("DELETE FROM app.chat_messages WHERE session_id = ?", chat);
    }

    private String session(String agentId, String source) {
        return sessionOf(user, agentId, source);
    }

    private String sessionOf(String userId, String agentId, String source) {
        var id = UUID.randomUUID().toString();
        DATABASE.execute("INSERT INTO app.chat_sessions (id, user_id, agent_id, source, title, created_at, data) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)",
            id, userId, agentId, source, "title of " + id, NOON, "{}");
        return id;
    }

    private void update(String sessionId, String assignment, Object value) {
        update("app.chat_sessions", sessionId, assignment, value);
    }

    private void update(String table, String id, String assignment, Object value) {
        DATABASE.execute("UPDATE " + table + " SET " + assignment + " WHERE id = ?", value, id);
    }

    private void message(String sessionId, String role, String content, ZonedDateTime at) {
        DATABASE.execute("INSERT INTO app.chat_messages (id, session_id, seq, role, content, created_at, data) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)",
            UUID.randomUUID().toString(), sessionId, at.toInstant().toEpochMilli() + role.length(), role, content, at, "{}");
    }

    private String media(String type, String sessionId, ZonedDateTime createdAt) {
        var id = UUID.randomUUID().toString();
        DATABASE.execute("INSERT INTO app.media_jobs (id, user_id, session_id, media_type, created_at, completed_at, data) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)",
            id, user, sessionId, type, createdAt, NOON, "{}");
        return id;
    }

    private void agent(String type, Boolean systemDefault, String forkedFrom, ZonedDateTime createdAt) {
        DATABASE.execute("INSERT INTO app.agents (id, user_id, name, type, status, system_default, forked_from, created_at, updated_at, data) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)",
            UUID.randomUUID().toString(), user, "agent", type, "PUBLISHED", systemDefault, forkedFrom, createdAt, createdAt, "{}");
    }
}
