package ai.core.server.evaluation.store;

import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.util.JsonSanitizer;
import ai.core.utils.JsonUtil;
import core.framework.db.Database;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Package-private helper for trial lease transitions and execution/grading status queries.
 *
 * @author stephen
 */
final class PgEvalTrialHelper {
    private static final String TRIAL_TABLE = "app.eval_trials";
    private static final String TRIAL_SELECT = "SELECT id, run_id, case_id, case_hash, repetition_index, split, weight, status, "
        + "execution_result, task_result, agent_run_id, owner, generation, lease_until, dispatch_token, actual_output, "
        + "turn_count, active_grading_id, trace_json::text AS trace_json, artifacts_json::text AS artifacts_json, "
        + "usage_json::text AS usage_json, simulator_usage_json::text AS simulator_usage_json, "
        + "judge_usage_json::text AS judge_usage_json, grading_json::text AS grading_json, error, stop_requested_at, "
        + "stop_confirmed_at, started_at, completed_at, created_at, data::text AS data FROM " + TRIAL_TABLE;

    static void insertTrials(Database database, List<EvalTrialEntity> trials) {
        for (var trial : trials) {
            database.execute("INSERT INTO " + TRIAL_TABLE + " (id, run_id, case_id, case_hash, repetition_index, split, weight, "
                    + "status, execution_result, task_result, agent_run_id, owner, generation, lease_until, dispatch_token, "
                    + "actual_output, turn_count, active_grading_id, trace_json, artifacts_json, usage_json, "
                    + "simulator_usage_json, judge_usage_json, grading_json, error, stop_requested_at, "
                    + "stop_confirmed_at, started_at, completed_at, created_at, data) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, "
                    + "?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, ?::jsonb)",
                trial.id, trial.runId, trial.caseId, trial.caseHash, trial.repetitionIndex, trial.split, trial.weight,
                trial.status.name(), EvalRunRowMapper.enumName(trial.executionResult),
                EvalRunRowMapper.enumName(trial.taskResult), trial.agentRunId, trial.owner, trial.generation,
                trial.leaseUntil, trial.dispatchToken, trial.actualOutput, trial.turnCount, trial.activeGradingId,
                EvalRunRowMapper.jsonOrNull(trial.traceJson), EvalRunRowMapper.jsonOrNull(trial.artifactsJson),
                EvalRunRowMapper.jsonOrNull(trial.usageJson), EvalRunRowMapper.jsonOrNull(trial.simulatorUsageJson),
                EvalRunRowMapper.jsonOrNull(trial.judgeUsageJson), EvalRunRowMapper.jsonOrNull(trial.gradingJson),
                trial.error, trial.stopRequestedAt, trial.stopConfirmedAt,
                trial.startedAt, trial.completedAt, trial.createdAt, JsonSanitizer.json(JsonUtil.toJson(trial)));
        }
    }

    static List<EvalTrialEntity> listTrialsByStatus(Database database, String runId, EvalEnums.TrialStatus status, int limit) {
        return database.select(TRIAL_SELECT + " WHERE run_id = ? AND status = ? ORDER BY created_at, id LIMIT ?",
                PgTrialRow.class, runId, status.name(), Math.clamp(limit, 1, 200))
            .stream().map(EvalRunRowMapper::toTrial).toList();
    }

    static List<EvalTrialEntity> findExpiredLeases(Database database, ZonedDateTime now, int limit) {
        return database.select(TRIAL_SELECT + " WHERE status IN (?, ?, ?, ?) AND lease_until <= ? "
                + "ORDER BY lease_until LIMIT ?",
                PgTrialRow.class, EvalEnums.TrialStatus.LEASED.name(), EvalEnums.TrialStatus.PREPARING.name(),
                EvalEnums.TrialStatus.EXECUTING.name(), EvalEnums.TrialStatus.GRADING.name(),
                now, Math.clamp(limit, 1, 200))
            .stream().map(EvalRunRowMapper::toTrial).toList();
    }

    static int countExecutingTrials(Database database, String runId) {
        return database.selectOne("SELECT count(*) AS total FROM " + TRIAL_TABLE + " WHERE run_id = ? "
                + "AND status IN (?, ?, ?)", PgEvalCountRow.class, runId,
            EvalEnums.TrialStatus.LEASED.name(), EvalEnums.TrialStatus.PREPARING.name(),
            EvalEnums.TrialStatus.EXECUTING.name()).map(row -> row.total.intValue()).orElse(0);
    }

    static boolean markTrialExecutionTerminal(Database database, EvalTrialEntity trial) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, execution_result = ?, actual_output = ?, "
                + "turn_count = ?, trace_json = ?::jsonb, artifacts_json = ?::jsonb, usage_json = ?::jsonb, "
                + "simulator_usage_json = ?::jsonb, error = ?, stop_confirmed_at = ?, lease_until = ? "
                + "WHERE id = ? AND generation = ? AND status = ?",
            EvalEnums.TrialStatus.EXECUTION_TERMINAL.name(), EvalRunRowMapper.enumName(trial.executionResult),
            trial.actualOutput, trial.turnCount, EvalRunRowMapper.jsonOrNull(trial.traceJson),
            EvalRunRowMapper.jsonOrNull(trial.artifactsJson), EvalRunRowMapper.jsonOrNull(trial.usageJson),
            EvalRunRowMapper.jsonOrNull(trial.simulatorUsageJson), trial.error, trial.stopConfirmedAt, trial.leaseUntil,
            trial.id, trial.generation, EvalEnums.TrialStatus.EXECUTING.name()) > 0;
    }

    static boolean claimTrialForGrading(Database database, String id, int generation, String owner, ZonedDateTime leaseUntil) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, owner = ?, lease_until = ?, "
                + "generation = generation + 1 WHERE id = ? AND status = ? AND generation = ?",
            EvalEnums.TrialStatus.GRADING.name(), owner, leaseUntil, id,
            EvalEnums.TrialStatus.EXECUTION_TERMINAL.name(), generation) > 0;
    }

    static boolean resetExpiredGradingLease(Database database, String id, int generation, ZonedDateTime leaseUntil) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, owner = NULL, lease_until = ?, "
                + "generation = generation + 1 WHERE id = ? AND generation = ? AND status = ?",
            EvalEnums.TrialStatus.EXECUTION_TERMINAL.name(), leaseUntil, id, generation,
            EvalEnums.TrialStatus.GRADING.name()) > 0;
    }

    private PgEvalTrialHelper() {
    }
}
