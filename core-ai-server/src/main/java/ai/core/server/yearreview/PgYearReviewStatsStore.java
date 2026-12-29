package ai.core.server.yearreview;

import ai.core.server.domain.DefinitionType;
import ai.core.server.yearreview.YearReviewStats.Creations;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * @author Xander
 */
public class PgYearReviewStatsStore implements YearReviewStatsStore {
    // the text ScheduledTaskTool puts in front of a prompt it sends into a conversation
    static final String SCHEDULED_PROMPT_PREFIX = "[Scheduled task: ";

    // A chat without an agent is a test run from an editor, unless it is a fork that lost its agent. Copies made by a fork
    // carry the fork time (shared chat) or an earlier one (own chat), so only later messages were written by the person.
    private static final String OWN_CONVERSATION = "s.deleted_at IS NULL AND s.internal_access_scope IS NULL"
        + " AND (s.source IS NULL OR s.source IN (?, ?)) AND s.comparison_variant IS DISTINCT FROM ?"
        + " AND (s.agent_id IS NOT NULL OR s.forked_at IS NOT NULL)";
    private static final String TYPED_MESSAGES = " FROM app.chat_sessions s JOIN app.chat_messages m ON m.session_id = s.id"
        + " WHERE s.user_id = ? AND " + OWN_CONVERSATION
        + " AND m.role = ? AND m.created_at >= ? AND m.created_at < ?"
        + " AND (s.forked_at IS NULL OR m.created_at > s.forked_at)"
        + " AND (m.content IS NULL OR NOT starts_with(m.content, ?))";

    private static Object[] typedBy(String userId, ZonedDateTime from, ZonedDateTime to, Object... more) {
        var params = new ArrayList<Object>(List.of(userId, "chat", "desktop", "b", "user", from, to, SCHEDULED_PROMPT_PREFIX));
        Collections.addAll(params, more);
        return params.toArray();
    }

    @Inject
    Database database;

    @Override
    public List<MessageSlot> messageSlots(String userId, ZonedDateTime from, ZonedDateTime to) {
        var sql = "SELECT max(m.created_at) AS last_at, count(m.id)::bigint AS messages" + TYPED_MESSAGES
            + " GROUP BY floor(extract(epoch FROM m.created_at) / 900) ORDER BY 1";
        return database.select(sql, PgYearReviewSlotRow.class, typedBy(userId, from, to)).stream()
            .map(row -> new MessageSlot(row.lastAt, row.messages))
            .toList();
    }

    @Override
    public List<AgentUse> agentUse(String userId, ZonedDateTime from, ZonedDateTime to) {
        var sql = "SELECT s.agent_id AS agent_id, count(DISTINCT s.id)::bigint AS conversations, count(m.id)::bigint AS messages"
            + TYPED_MESSAGES + " GROUP BY s.agent_id ORDER BY 3 DESC, 1";
        return database.select(sql, PgYearReviewAgentRow.class, typedBy(userId, from, to)).stream()
            .map(row -> new AgentUse(row.agentId, row.conversations, row.messages))
            .toList();
    }

    @Override
    public List<ConversationTitle> conversationTitles(String userId, ZonedDateTime from, ZonedDateTime to, int limit) {
        var sql = "SELECT s.id AS id, s.title AS title" + TYPED_MESSAGES + " AND s.title IS NOT NULL AND s.forked_at IS NULL"
            + " GROUP BY s.id, s.title ORDER BY count(m.id) DESC, s.id LIMIT ?";
        return database.select(sql, PgYearReviewTitleRow.class, typedBy(userId, from, to, limit)).stream()
            .map(row -> new ConversationTitle(row.id, row.title))
            .toList();
    }

    @Override
    public boolean allStillThere(List<String> conversationIds) {
        if (conversationIds.isEmpty()) return true;
        var placeholders = String.join(", ", Collections.nCopies(conversationIds.size(), "?"));
        var sql = "SELECT count(id)::bigint AS total FROM app.chat_sessions WHERE deleted_at IS NULL AND id IN (" + placeholders + ")";
        return count(sql, conversationIds.toArray()) == conversationIds.size();
    }

    @Override
    public Creations creations(String userId, ZonedDateTime from, ZonedDateTime to) {
        // Media made by an agent run is left out: runs are scheduled or belong to whoever owns the agent. Media made in a
        // chat counts like its messages do; without a chat it was asked for in the gateway or in the desktop app.
        var sql = "SELECT count(j.id) FILTER (WHERE j.media_type = ?)::bigint AS images, count(j.id) FILTER (WHERE j.media_type IS NULL OR j.media_type = ?)::bigint AS videos"
            + " FROM app.media_jobs j WHERE j.user_id = ? AND j.agent_run_id IS NULL AND j.completed_at IS NOT NULL AND j.created_at >= ? AND j.created_at < ?"
            + " AND NOT EXISTS (SELECT 1 FROM app.chat_sessions s WHERE s.id = j.session_id AND NOT (" + OWN_CONVERSATION + "))";
        var media = database.selectOne(sql, PgYearReviewMediaRow.class, "image", "video", userId, from, to, "chat", "desktop", "b").orElseThrow();
        return new Creations(media.images, media.videos, agentsBuilt(userId, from, to));
    }

    @Override
    public Optional<ZonedDateTime> firstRecord() {
        return database.selectOne("SELECT min(created_at) AS first_at FROM app.chat_messages", PgYearReviewRecordsRow.class).map(row -> row.firstAt);
    }

    private long agentsBuilt(String userId, ZonedDateTime from, ZonedDateTime to) {
        // everybody gets a personal assistant as a fork on first use, which is nothing they built
        var sql = "SELECT count(id)::bigint AS total FROM app.agents WHERE user_id = ? AND type = ? AND system_default IS NOT TRUE"
            + " AND forked_from IS NULL AND created_at >= ? AND created_at < ?";
        return count(sql, userId, DefinitionType.AGENT.name(), from, to);
    }

    private long count(String sql, Object... params) {
        return database.selectOne(sql, PgYearReviewCountRow.class, params).map(row -> row.total).orElse(0L);
    }
}
