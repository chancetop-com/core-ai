package ai.core.server.run;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.OutcomeEvaluationRecord;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.StageLatenciesRecord;
import ai.core.server.domain.TokenUsage;
import ai.core.server.domain.TriggerType;
import ai.core.server.util.JsonSanitizer;
import ai.core.utils.JsonUtil;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * @author stephen
 */
public class PgAgentRunStore implements AgentRunStore {
    private static final String ARTIFACTS_KEY = "artifacts";
    private static final String JSONB_ARRAY = "array";
    private static final String EMPTY_JSON_ARRAY = "[]";
    private static final String TABLE = "app.agent_runs";
    private static final String SELECT = "SELECT id, agent_id, user_id, triggered_by, status, schedule_id, trace_id, "
        + "idempotency_key, parent_run_id, parent_session_id, "
        + "started_at, queued_at, completed_at, has_artifacts, output, error, "
        + "outcome_evaluation::text AS outcome_evaluation, stage_latencies_ms::text AS stage_latencies_ms, "
        + "cached_tokens, cost_usd, budget_exhausted, data::text AS data FROM " + TABLE;
    private static final String INSERT = "INSERT INTO " + TABLE + " (id, agent_id, user_id, triggered_by, status, "
        + "schedule_id, trace_id, idempotency_key, parent_run_id, parent_session_id, "
        + "started_at, queued_at, completed_at, has_artifacts, output, error, "
        + "outcome_evaluation, stage_latencies_ms, cached_tokens, cost_usd, budget_exhausted, data) "
        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?::jsonb)";
    private static final String HARNESS_UPDATE = "outcome_evaluation = ?::jsonb, stage_latencies_ms = ?::jsonb, "
        + "cached_tokens = ?, cost_usd = ?, budget_exhausted = ?, ";
    private static final String REPLACE = "UPDATE " + TABLE + " SET agent_id = ?, user_id = ?, triggered_by = ?, status = ?, "
        + "schedule_id = ?, trace_id = ?, idempotency_key = ?, parent_run_id = ?, parent_session_id = ?, "
        + "started_at = ?, queued_at = ?, completed_at = ?, has_artifacts = ?, output = ?, error = ?, "
        + HARNESS_UPDATE + "data = ?::jsonb";

    private static AgentRun toRun(PgAgentRunRow row) {
        var run = JsonUtil.fromJson(AgentRun.class, row.data);
        run.id = row.id;
        run.agentId = row.agentId;
        run.userId = row.userId;
        run.triggeredBy = row.triggeredBy != null ? TriggerType.valueOf(row.triggeredBy) : null;
        run.status = row.status != null ? RunStatus.valueOf(row.status) : null;
        run.scheduleId = row.scheduleId;
        run.traceId = row.traceId;
        run.idempotencyKey = row.idempotencyKey;
        run.parentRunId = row.parentRunId;
        run.parentSessionId = row.parentSessionId;
        run.startedAt = row.startedAt;
        run.queuedAt = row.queuedAt;
        run.completedAt = row.completedAt;
        run.output = row.output;
        run.error = row.error;
        run.outcomeEvaluation = row.outcomeEvaluation == null ? null : JsonUtil.fromJson(OutcomeEvaluationRecord.class, row.outcomeEvaluation);
        run.stageLatenciesMs = row.stageLatenciesMs == null ? null : JsonUtil.fromJson(StageLatenciesRecord.class, row.stageLatenciesMs);
        run.costUsd = row.costUsd;
        run.budgetExhausted = row.budgetExhausted;
        if (row.cachedTokens != null && run.tokenUsage == null) run.tokenUsage = new TokenUsage();
        if (run.tokenUsage != null) run.tokenUsage.cached = row.cachedTokens;
        return run;
    }

    @Inject
    public Database database;

    @Override
    public Optional<AgentRun> get(String id) {
        return database.selectOne(SELECT + " WHERE id = ?", PgAgentRunRow.class, id)
            .map(PgAgentRunStore::toRun);
    }

    @Override
    public Map<String, RunStatus> findStatuses(List<String> ids) {
        if (ids == null || ids.isEmpty()) return Map.of();
        var sql = "SELECT id, status FROM " + TABLE + " WHERE id IN (" + placeholders(ids.size()) + ")";
        var statuses = new HashMap<String, RunStatus>();
        for (var row : database.select(sql, PgAgentRunStatusRow.class, ids.toArray())) {
            if (row.status != null) statuses.put(row.id, RunStatus.valueOf(row.status));
        }
        return statuses;
    }

    @Override
    public Optional<AgentRun> findByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) return Optional.empty();
        return database.selectOne(SELECT + " WHERE idempotency_key = ?", PgAgentRunRow.class, idempotencyKey)
            .map(PgAgentRunStore::toRun);
    }

    @Override
    public void insert(AgentRun run) {
        database.execute(INSERT, writeParams(run, true));
    }

    @Override
    public boolean insertIfIdempotencyAbsent(AgentRun run) {
        return database.execute(INSERT
            + " ON CONFLICT (idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING", writeParams(run, true)) > 0;
    }

    @Override
    public void replace(AgentRun run) {
        database.execute(REPLACE + " WHERE id = ?", writeParams(run, false));
    }

    @Override
    public boolean rejectIfPending(AgentRun run) {
        return database.execute("UPDATE " + TABLE + " SET status = ?, error = ?, completed_at = ?, data = ?::jsonb "
                + "WHERE id = ? AND status = ?",
            RunStatus.REJECTED.name(), JsonSanitizer.text(run.error), run.completedAt,
            JsonSanitizer.json(JsonUtil.toJson(run)), run.id, RunStatus.PENDING.name()) > 0;
    }

    @Override
    public boolean deleteIfPending(String id) {
        return database.execute("DELETE FROM " + TABLE + " WHERE id = ? AND status = ?",
            id, RunStatus.PENDING.name()) > 0;
    }

    @Override
    public boolean replaceIfUnfinished(AgentRun run) {
        var incomingArtifactCount = run.artifacts != null ? run.artifacts.size() : 0;
        var runJson = JsonSanitizer.json(JsonUtil.toJson(run));
        return database.execute("UPDATE " + TABLE + " SET agent_id = ?, user_id = ?, triggered_by = ?, status = ?, "
                + "schedule_id = ?, trace_id = ?, started_at = ?, queued_at = ?, completed_at = ?, "
                + "has_artifacts = (has_artifacts OR ?), output = ?, error = ?, "
                + HARNESS_UPDATE
                + "data = CASE WHEN jsonb_typeof(data -> ?) = ? AND jsonb_array_length(data -> ?) > ? "
                + "THEN jsonb_set(?::jsonb, ARRAY[?]::text[], data -> ?, true) ELSE ?::jsonb END "
                + "WHERE id = ? AND status IN (?, ?)",
            run.agentId, run.userId, run.triggeredBy != null ? run.triggeredBy.name() : null,
            run.status != null ? run.status.name() : null, run.scheduleId, run.traceId, run.startedAt,
            run.queuedAt, run.completedAt, incomingArtifactCount > 0, JsonSanitizer.text(run.output), JsonSanitizer.text(run.error),
            jsonColumn(run.outcomeEvaluation), jsonColumn(run.stageLatenciesMs),
            run.tokenUsage == null ? null : run.tokenUsage.cached, run.costUsd, run.budgetExhausted,
            ARTIFACTS_KEY, JSONB_ARRAY, ARTIFACTS_KEY, incomingArtifactCount,
            runJson, ARTIFACTS_KEY, ARTIFACTS_KEY, runJson,
            run.id, RunStatus.RUNNING.name(), RunStatus.PENDING.name()) > 0;
    }

    @Override
    public boolean appendArtifact(String id, AgentRunArtifact artifact) {
        var artifactJson = JsonSanitizer.json(JsonUtil.toJson(artifact));
        return database.execute("UPDATE " + TABLE + " SET has_artifacts = true, "
                + "data = jsonb_set(data, ARRAY[?]::text[], "
                + "(CASE WHEN jsonb_typeof(data -> ?) = ? THEN data -> ? ELSE ?::jsonb END) "
                + "|| jsonb_build_array(?::jsonb), true) WHERE id = ?",
            ARTIFACTS_KEY, ARTIFACTS_KEY, JSONB_ARRAY, ARTIFACTS_KEY, EMPTY_JSON_ARRAY, artifactJson, id) > 0;
    }

    @Override
    public boolean markRunningIfPending(String id, ZonedDateTime startedAt) {
        return database.execute("UPDATE " + TABLE + " SET status = ?, started_at = ? WHERE id = ? AND status = ?",
            RunStatus.RUNNING.name(), startedAt, id, RunStatus.PENDING.name()) > 0;
    }

    @Override
    public boolean markWaitingApproval(AgentRun run) {
        var runJson = JsonSanitizer.json(JsonUtil.toJson(run));
        return database.execute("UPDATE " + TABLE + " SET status = ?, trace_id = COALESCE(?, trace_id), "
                + HARNESS_UPDATE + "data = ?::jsonb WHERE id = ? AND status = ?",
            RunStatus.WAITING_APPROVAL.name(), run.traceId,
            jsonColumn(run.outcomeEvaluation), jsonColumn(run.stageLatenciesMs),
            run.tokenUsage == null ? null : run.tokenUsage.cached, run.costUsd, run.budgetExhausted,
            runJson, run.id, RunStatus.RUNNING.name()) > 0;
    }

    @Override
    public boolean markWaitingApproval(String id) {
        return database.execute("UPDATE " + TABLE + " SET status = ? WHERE id = ? AND status = ?",
            RunStatus.WAITING_APPROVAL.name(), id, RunStatus.RUNNING.name()) > 0;
    }

    @Override
    public boolean claimRunningFromWaiting(String id) {
        return database.execute("UPDATE " + TABLE + " SET status = ? WHERE id = ? AND status = ?",
            RunStatus.RUNNING.name(), id, RunStatus.WAITING_APPROVAL.name()) > 0;
    }

    @Override
    public boolean expireWaitingApproval(String id, String error, ZonedDateTime completedAt) {
        return database.execute("UPDATE " + TABLE + " SET status = ?, error = ?, completed_at = ? "
                + "WHERE id = ? AND status = ?",
            RunStatus.TIMEOUT.name(), JsonSanitizer.text(error), completedAt,
            id, RunStatus.WAITING_APPROVAL.name()) > 0;
    }

    @Override
    public boolean cancelIfUnfinished(String id, ZonedDateTime completedAt) {
        return database.execute("UPDATE " + TABLE + " SET status = ?, completed_at = ? WHERE id = ? AND status IN (?, ?, ?)",
            RunStatus.CANCELLED.name(), completedAt, id,
            RunStatus.RUNNING.name(), RunStatus.PENDING.name(), RunStatus.WAITING_APPROVAL.name()) > 0;
    }

    private String jsonColumn(Object value) {
        return value == null ? null : JsonSanitizer.json(JsonUtil.toJson(value));
    }

    private Object[] writeParams(AgentRun run, boolean insert) {
        var params = new ArrayList<>(22);
        if (insert) params.add(run.id);
        Collections.addAll(params, run.agentId, run.userId, run.triggeredBy != null ? run.triggeredBy.name() : null,
            run.status != null ? run.status.name() : null, run.scheduleId, run.traceId,
            run.idempotencyKey, run.parentRunId, run.parentSessionId,
            run.startedAt, run.queuedAt, run.completedAt, run.artifacts != null && !run.artifacts.isEmpty(),
            JsonSanitizer.text(run.output), JsonSanitizer.text(run.error),
            jsonColumn(run.outcomeEvaluation), jsonColumn(run.stageLatenciesMs),
            run.tokenUsage == null ? null : run.tokenUsage.cached, run.costUsd, run.budgetExhausted, jsonColumn(run));
        if (!insert) params.add(run.id);
        return params.toArray();
    }

    @Override
    public List<AgentRun> find(AgentRunQuery request) {
        var sql = new StringBuilder(512).append(SELECT);
        var params = new ArrayList<>();
        conditions(request, sql, params);
        sql.append(" ORDER BY ").append(sortField(request.sortField))
            .append(request.ascending ? " ASC" : " DESC")
            .append(" NULLS LAST, id ASC LIMIT ? OFFSET ?");
        params.add(request.limit <= 0 ? 1000 : request.limit);
        params.add(Math.max(request.offset, 0));
        return database.select(sql.toString(), PgAgentRunRow.class, params.toArray())
            .stream().map(PgAgentRunStore::toRun).toList();
    }

    @Override
    public long count(AgentRunQuery request) {
        var sql = new StringBuilder("SELECT count(*) AS total FROM ").append(TABLE);
        var params = new ArrayList<>();
        conditions(request, sql, params);
        return database.selectOne(sql.toString(), PgAgentRunCountRow.class, params.toArray())
            .map(row -> row.total).orElse(0L);
    }

    @Override
    public Optional<AgentRun> findOne(AgentRunQuery request) {
        request.limit = 1;
        var runs = find(request);
        return runs.isEmpty() ? Optional.empty() : Optional.of(runs.getFirst());
    }

    @Override
    public boolean claimTraceId(String id, String traceId) {
        return database.execute("UPDATE " + TABLE + " SET trace_id = ? WHERE id = ? "
            + "AND (trace_id IS NULL OR trace_id = ?)", traceId, id, "") > 0;
    }

    @Override
    public boolean failIfUnfinished(String id, String error, ZonedDateTime completedAt) {
        return database.execute("UPDATE " + TABLE + " SET status = ?, error = ?, completed_at = ? "
                + "WHERE id = ? AND status IN (?, ?, ?)",
            RunStatus.FAILED.name(), error, completedAt, id,
            RunStatus.RUNNING.name(), RunStatus.PENDING.name(), RunStatus.WAITING_APPROVAL.name()) > 0;
    }

    @Override
    public boolean reconcileIfUnfinished(String id, boolean completed, String output, String error, ZonedDateTime completedAt) {
        return database.execute("UPDATE " + TABLE + " SET status = ?, output = ?, error = ?, completed_at = ? "
                + "WHERE id = ? AND status IN (?, ?)",
            completed ? RunStatus.COMPLETED.name() : RunStatus.FAILED.name(),
            completed ? output : null, completed ? null : error, completedAt, id,
            RunStatus.RUNNING.name(), RunStatus.PENDING.name()) > 0;
    }

    private void conditions(AgentRunQuery request, StringBuilder sql, List<Object> params) {
        var where = new ArrayList<String>();
        if (request.agentId != null) {
            where.add("agent_id = ?");
            params.add(request.agentId);
        }
        if (request.agentIds != null) {
            if (request.agentIds.isEmpty()) {
                where.add("1 = 0");
            } else {
                where.add("agent_id IN (" + placeholders(request.agentIds.size()) + ")");
                params.addAll(request.agentIds);
            }
        }
        if (request.parentSessionId != null) {
            where.add("parent_session_id = ?");
            params.add(request.parentSessionId);
        }
        if (request.userId != null) {
            where.add("user_id = ?");
            params.add(request.userId);
        }
        if (request.scheduleId != null) {
            where.add("schedule_id = ?");
            params.add(request.scheduleId);
        }
        if (request.ids != null) {
            if (request.ids.isEmpty()) {
                where.add("1 = 0");
            } else {
                where.add("id IN (" + placeholders(request.ids.size()) + ")");
                params.addAll(request.ids);
            }
        }
        if (request.excludeIds != null && !request.excludeIds.isEmpty()) {
            where.add("id NOT IN (" + placeholders(request.excludeIds.size()) + ")");
            params.addAll(request.excludeIds);
        }
        statusConditions(request, where, params);
        if (!where.isEmpty()) sql.append(" WHERE ").append(String.join(" AND ", where));
    }

    private void statusConditions(AgentRunQuery request, List<String> where, List<Object> params) {
        if (request.status != null) {
            where.add("status = ?");
            params.add(request.status.name());
        }
        if (request.statuses != null && !request.statuses.isEmpty()) {
            where.add("status IN (" + placeholders(request.statuses.size()) + ")");
            params.addAll(request.statuses.stream().map(Enum::name).toList());
        }
        var timeField = "completed_at".equals(request.fromField) ? "completed_at" : "started_at";
        if (request.from != null) {
            where.add(timeField + " >= ?");
            params.add(request.from);
        }
        if (request.to != null) {
            where.add(timeField + " < ?");
            params.add(request.to);
        }
        if (request.hasArtifacts) where.add("has_artifacts = true");
        if (request.excludeManagedAsync) {
            where.add("NOT EXISTS (SELECT 1 FROM app.async_invocation ai WHERE ai.run_id = app.agent_runs.id)");
        }
    }

    private String sortField(String field) {
        return "completed_at".equals(field) ? "completed_at" : "started_at";
    }

    private String placeholders(int count) {
        return String.join(", ", Collections.nCopies(count, "?"));
    }
}
