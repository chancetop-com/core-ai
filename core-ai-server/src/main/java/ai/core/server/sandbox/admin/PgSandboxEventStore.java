package ai.core.server.sandbox.admin;

import core.framework.db.Database;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author xander
 */
public class PgSandboxEventStore implements SandboxEventStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(PgSandboxEventStore.class);
    private static final Long ZERO = 0L;
    private static final String TABLE = "app.sandbox_events";
    private static final String COLUMNS = "id, sandbox_id, session_id, user_id, provider_type, sandbox_kind, "
            + "event_type, severity, failure_code, summary, pod_name, pod_phase, exit_code, restart_count, "
            + "k8s_reason, server_pod, actor_user_id, detail_json, created_at";

    @Inject
    public Database database;

    @Override
    public void insert(PgSandboxEventRow row) {
        database.execute("INSERT INTO " + TABLE + " (" + COLUMNS + ") VALUES "
                        + "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id, row.sandboxId, row.sessionId, row.userId, row.providerType, row.sandboxKind,
                row.eventType, row.severity, row.failureCode, row.summary, row.podName, row.podPhase,
                row.exitCode, row.restartCount, row.k8sReason, row.serverPod, row.actorUserId,
                row.detailJson, row.createdAt);
    }

    @Override
    public List<PgSandboxEventRow> query(SandboxEventQuery query) {
        var params = new ArrayList<>();
        var where = buildWhere(query, params);
        int limit = query.limit() > 0 ? Math.min(query.limit(), 200) : 50;
        int offset = Math.max(0, query.offset());
        params.add(limit);
        params.add(offset);
        var sql = "SELECT " + COLUMNS + " FROM " + TABLE + where + " ORDER BY created_at DESC LIMIT ? OFFSET ?";
        return database.select(sql, PgSandboxEventRow.class, params.toArray());
    }

    @Override
    public long count(SandboxEventQuery query) {
        var params = new ArrayList<>();
        var where = buildWhere(query, params);
        var sql = "SELECT count(*) AS total FROM " + TABLE + where;
        return database.selectOne(sql, PgSandboxEventCountRow.class, params.toArray())
                .map(row -> row.total == null ? ZERO : row.total)
                .orElse(0L);
    }

    @Override
    public Map<String, PgSandboxEventRow> latestFailureBySandboxIds(List<String> sandboxIds) {
        if (sandboxIds == null || sandboxIds.isEmpty()) return Map.of();
        var placeholders = new StringBuilder(sandboxIds.size() * 3);
        var params = new ArrayList<Object>(sandboxIds.size() + 1);
        for (int i = 0; i < sandboxIds.size(); i++) {
            if (i > 0) placeholders.append(", ");
            placeholders.append('?');
            params.add(sandboxIds.get(i));
        }
        params.add("ERROR");
        var sql = "SELECT DISTINCT ON (sandbox_id) " + COLUMNS + " FROM " + TABLE
                + " WHERE sandbox_id IN (" + placeholders + ") AND (failure_code IS NOT NULL OR severity = ?)"
                + " ORDER BY sandbox_id, created_at DESC";
        try {
            var rows = database.select(sql, PgSandboxEventRow.class, params.toArray());
            var map = new LinkedHashMap<String, PgSandboxEventRow>();
            for (var row : rows) {
                map.put(row.sandboxId, row);
            }
            return map;
        } catch (RuntimeException e) {
            LOGGER.warn("failed to query latest sandbox failures", e);
            return Map.of();
        }
    }

    @Override
    public Map<String, Long> countFailuresByCodeSince(ZonedDateTime since) {
        var sql = "SELECT failure_code, count(*) AS total FROM " + TABLE
                + " WHERE failure_code IS NOT NULL AND created_at >= ? GROUP BY failure_code ORDER BY total DESC";
        try {
            var rows = database.select(sql, PgSandboxEventGroupCountRow.class, since);
            var counts = new LinkedHashMap<String, Long>();
            for (var row : rows) {
                if (row.failureCode != null) {
                    counts.put(row.failureCode, row.total == null ? ZERO : row.total);
                }
            }
            return counts;
        } catch (RuntimeException e) {
            LOGGER.warn("failed to count sandbox failures by code", e);
            return Map.of();
        }
    }

    @Override
    public long countByEventTypeSince(String eventType, ZonedDateTime since) {
        var sql = "SELECT count(*) AS total FROM " + TABLE + " WHERE event_type = ? AND created_at >= ?";
        try {
            return database.selectOne(sql, PgSandboxEventCountRow.class, eventType, since)
                    .map(row -> row.total == null ? ZERO : row.total)
                    .orElse(0L);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to count sandbox events by type: {}", eventType, e);
            return 0L;
        }
    }

    @Override
    public int deleteOlderThan(ZonedDateTime cutoff) {
        return database.execute("DELETE FROM " + TABLE + " WHERE created_at < ?", cutoff);
    }

    private String buildWhere(SandboxEventQuery query, List<Object> params) {
        var clauses = new ArrayList<String>();
        addSearchClause(clauses, params, query.q());
        addEquals(clauses, params, "sandbox_id", query.sandboxId());
        addEquals(clauses, params, "session_id", query.sessionId());
        addEquals(clauses, params, "user_id", query.userId());
        addEquals(clauses, params, "severity", query.severity());
        addFailureCodes(clauses, params, query.failureCode());
        addEquals(clauses, params, "event_type", query.eventType());
        if (query.onlyFailures()) {
            clauses.add("(severity IN (?, ?) OR failure_code IS NOT NULL)");
            params.add("WARN");
            params.add("ERROR");
        }
        if (query.since() != null) {
            clauses.add("created_at >= ?");
            params.add(query.since());
        }
        if (clauses.isEmpty()) return "";
        return " WHERE " + String.join(" AND ", clauses);
    }

    private void addSearchClause(List<String> clauses, List<Object> params, String q) {
        if (q == null || q.isBlank()) return;
        var like = "%" + q.trim() + "%";
        clauses.add("(sandbox_id ILIKE ? OR session_id ILIKE ? OR user_id ILIKE ? OR pod_name ILIKE ? OR summary ILIKE ?)");
        for (int i = 0; i < 5; i++) {
            params.add(like);
        }
    }

    private void addFailureCodes(List<String> clauses, List<Object> params, String raw) {
        if (raw == null || raw.isBlank()) return;
        var parts = raw.split(",");
        var codes = new ArrayList<String>(parts.length);
        for (var part : parts) {
            var trimmed = part.trim();
            if (!trimmed.isEmpty()) codes.add(trimmed);
        }
        if (codes.isEmpty()) return;
        if (codes.size() == 1) {
            clauses.add("failure_code = ?");
            params.add(codes.getFirst());
            return;
        }
        var placeholders = new StringBuilder(codes.size() * 3);
        for (int i = 0; i < codes.size(); i++) {
            if (i > 0) placeholders.append(", ");
            placeholders.append('?');
            params.add(codes.get(i));
        }
        clauses.add("failure_code IN (" + placeholders + ")");
    }

    private void addEquals(List<String> clauses, List<Object> params, String column, String value) {
        if (value != null && !value.isBlank()) {
            clauses.add(column + " = ?");
            params.add(value.trim());
        }
    }
}
