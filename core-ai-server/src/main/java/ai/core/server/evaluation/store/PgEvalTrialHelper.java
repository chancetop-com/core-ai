package ai.core.server.evaluation.store;

import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
import ai.core.server.util.JsonSanitizer;
import ai.core.utils.JsonUtil;
import core.framework.db.Database;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Package-private helper for trial lease transitions, multi-turn persistence, and execution/grading status queries.
 *
 * @author stephen
 */
final class PgEvalTrialHelper {
    static final String TRIAL_TABLE = "app.eval_trials";
    static final String TRIAL_SELECT = "SELECT id, run_id, case_id, case_hash, repetition_index, split, weight, status, "
        + "execution_result, task_result, agent_run_id, owner, generation, lease_until, dispatch_token, actual_output, "
        + "turn_count, completed_user_turns, conversation_stop_reason, trial_deadline_at, active_grading_id, "
        + "trace_json::text AS trace_json, artifacts_json::text AS artifacts_json, "
        + "usage_json::text AS usage_json, simulator_usage_json::text AS simulator_usage_json, "
        + "judge_usage_json::text AS judge_usage_json, grading_json::text AS grading_json, error, stop_requested_at, "
        + "stop_confirmed_at, started_at, completed_at, created_at, data::text AS data FROM " + TRIAL_TABLE;

    private static final String TURN_TABLE = "app.eval_trial_turns";
    private static final String TURN_SELECT = "SELECT id, trial_id, turn_index, user_message, user_source, agent_run_id, "
        + "execution_result, agent_output, turn_trace_json::text AS turn_trace_json, usage_json::text AS usage_json, "
        + "simulator_usage_json::text AS simulator_usage_json, simulator_signal, simulator_reason, error, "
        + "created_at, completed_at FROM " + TURN_TABLE;

    static void insertTrials(Database database, List<EvalTrialEntity> trials) {
        for (var trial : trials) {
            int completedTurns = trial.completedUserTurns == null ? 0 : trial.completedUserTurns;
            database.execute("INSERT INTO " + TRIAL_TABLE + " (id, run_id, case_id, case_hash, repetition_index, split, weight, "
                    + "status, execution_result, task_result, agent_run_id, owner, generation, lease_until, dispatch_token, "
                    + "actual_output, turn_count, completed_user_turns, conversation_stop_reason, trial_deadline_at, "
                    + "active_grading_id, trace_json, artifacts_json, usage_json, "
                    + "simulator_usage_json, judge_usage_json, grading_json, error, stop_requested_at, "
                    + "stop_confirmed_at, started_at, completed_at, created_at, data) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, "
                    + "?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, ?::jsonb)",
                trial.id, trial.runId, trial.caseId, trial.caseHash, trial.repetitionIndex, trial.split, trial.weight,
                trial.status.name(), EvalRunRowMapper.enumName(trial.executionResult),
                EvalRunRowMapper.enumName(trial.taskResult), trial.agentRunId, trial.owner, trial.generation,
                trial.leaseUntil, trial.dispatchToken, trial.actualOutput, trial.turnCount, completedTurns,
                trial.conversationStopReason, trial.trialDeadlineAt, trial.activeGradingId,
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
        return database.select(TRIAL_SELECT + " WHERE status IN (?, ?, ?, ?, ?) AND lease_until <= ? "
                + "ORDER BY lease_until LIMIT ?",
                PgTrialRow.class, EvalEnums.TrialStatus.LEASED.name(), EvalEnums.TrialStatus.PREPARING.name(),
                EvalEnums.TrialStatus.EXECUTING.name(), EvalEnums.TrialStatus.AWAITING_NEXT_TURN.name(),
                EvalEnums.TrialStatus.GRADING.name(), now, Math.clamp(limit, 1, 200))
            .stream().map(EvalRunRowMapper::toTrial).toList();
    }

    static int countExecutingTrials(Database database, String runId) {
        return database.selectOne("SELECT count(*) AS total FROM " + TRIAL_TABLE + " WHERE run_id = ? "
                + "AND status IN (?, ?, ?, ?)", PgEvalCountRow.class, runId,
            EvalEnums.TrialStatus.LEASED.name(), EvalEnums.TrialStatus.PREPARING.name(),
            EvalEnums.TrialStatus.EXECUTING.name(), EvalEnums.TrialStatus.AWAITING_NEXT_TURN.name())
            .map(row -> row.total.intValue()).orElse(0);
    }

    static boolean markTrialExecuting(Database database, String id, int generation, EvalRunStore.TrialExecutionStart start) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, agent_run_id = ?, dispatch_token = ?, "
                + "started_at = COALESCE(started_at, ?), lease_until = ?, "
                + "trial_deadline_at = COALESCE(trial_deadline_at, ?) "
                + "WHERE id = ? AND generation = ? AND status <> ?",
            EvalEnums.TrialStatus.EXECUTING.name(), start.agentRunId(), start.dispatchToken(),
            start.startedAt(), start.leaseUntil(), start.trialDeadlineAt(),
            id, generation, EvalEnums.TrialStatus.FINAL.name()) > 0;
    }

    static List<EvalTrialEntity> listActiveTrials(Database database, String runId) {
        return database.select(TRIAL_SELECT + " WHERE run_id = ? AND status IN (?, ?, ?, ?, ?, ?) ORDER BY created_at",
                PgTrialRow.class, runId,
                EvalEnums.TrialStatus.LEASED.name(), EvalEnums.TrialStatus.PREPARING.name(),
                EvalEnums.TrialStatus.EXECUTING.name(), EvalEnums.TrialStatus.AWAITING_NEXT_TURN.name(),
                EvalEnums.TrialStatus.EXECUTION_TERMINAL.name(), EvalEnums.TrialStatus.GRADING.name())
            .stream().map(EvalRunRowMapper::toTrial).toList();
    }

    static int countActiveTrials(Database database, String runId) {
        return database.selectOne("SELECT count(*) AS total FROM " + TRIAL_TABLE + " WHERE run_id = ? "
                + "AND status IN (?, ?, ?, ?, ?, ?)", PgEvalCountRow.class, runId,
            EvalEnums.TrialStatus.LEASED.name(), EvalEnums.TrialStatus.PREPARING.name(),
            EvalEnums.TrialStatus.EXECUTING.name(), EvalEnums.TrialStatus.AWAITING_NEXT_TURN.name(),
            EvalEnums.TrialStatus.EXECUTION_TERMINAL.name(), EvalEnums.TrialStatus.GRADING.name())
            .map(row -> row.total.intValue()).orElse(0);
    }

    static boolean completeTrial(Database database, EvalTrialEntity trial) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, execution_result = ?, task_result = ?, "
                + "agent_run_id = ?, actual_output = ?, turn_count = ?, "
                + "completed_user_turns = COALESCE(?, completed_user_turns), "
                + "conversation_stop_reason = COALESCE(?, conversation_stop_reason), "
                + "active_grading_id = ?, trace_json = ?::jsonb, "
                + "artifacts_json = ?::jsonb, usage_json = ?::jsonb, simulator_usage_json = ?::jsonb, "
                + "judge_usage_json = ?::jsonb, grading_json = ?::jsonb, error = ?, stop_requested_at = ?, "
                + "stop_confirmed_at = ?, completed_at = ? WHERE id = ? AND generation = ? AND status <> ?",
            EvalEnums.TrialStatus.FINAL.name(), EvalRunRowMapper.enumName(trial.executionResult),
            EvalRunRowMapper.enumName(trial.taskResult), trial.agentRunId, trial.actualOutput, trial.turnCount,
            trial.completedUserTurns, trial.conversationStopReason,
            trial.activeGradingId, EvalRunRowMapper.jsonOrNull(trial.traceJson),
            EvalRunRowMapper.jsonOrNull(trial.artifactsJson), EvalRunRowMapper.jsonOrNull(trial.usageJson),
            EvalRunRowMapper.jsonOrNull(trial.simulatorUsageJson), EvalRunRowMapper.jsonOrNull(trial.judgeUsageJson),
            EvalRunRowMapper.jsonOrNull(trial.gradingJson), trial.error, trial.stopRequestedAt, trial.stopConfirmedAt,
            trial.completedAt, trial.id, trial.generation, EvalEnums.TrialStatus.FINAL.name()) > 0;
    }

    static boolean markTrialExecutionTerminal(Database database, EvalTrialEntity trial) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, execution_result = ?, actual_output = ?, "
                + "turn_count = ?, completed_user_turns = COALESCE(?, completed_user_turns), "
                + "conversation_stop_reason = COALESCE(?, conversation_stop_reason), "
                + "trace_json = ?::jsonb, artifacts_json = ?::jsonb, usage_json = ?::jsonb, "
                + "simulator_usage_json = ?::jsonb, error = ?, stop_confirmed_at = ?, lease_until = ? "
                + "WHERE id = ? AND generation = ? AND status IN (?, ?)",
            EvalEnums.TrialStatus.EXECUTION_TERMINAL.name(), EvalRunRowMapper.enumName(trial.executionResult),
            trial.actualOutput, trial.turnCount, trial.completedUserTurns, trial.conversationStopReason,
            EvalRunRowMapper.jsonOrNull(trial.traceJson), EvalRunRowMapper.jsonOrNull(trial.artifactsJson),
            EvalRunRowMapper.jsonOrNull(trial.usageJson), EvalRunRowMapper.jsonOrNull(trial.simulatorUsageJson),
            trial.error, trial.stopConfirmedAt, trial.leaseUntil, trial.id, trial.generation,
            EvalEnums.TrialStatus.EXECUTING.name(), EvalEnums.TrialStatus.PREPARING.name()) > 0;
    }

    static boolean recordTurnAndAwaitNext(Database database, EvalTrialTurnEntity turn, String trialId, int generation,
                                          int completedUserTurns, ZonedDateTime leaseUntil) {
        try (var transaction = database.beginTransaction()) {
            int updated = database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, completed_user_turns = ?, "
                    + "owner = NULL, lease_until = ?, generation = generation + 1 "
                    + "WHERE id = ? AND generation = ? AND status = ?",
                EvalEnums.TrialStatus.AWAITING_NEXT_TURN.name(), completedUserTurns, leaseUntil,
                trialId, generation, EvalEnums.TrialStatus.EXECUTING.name());
            if (updated == 0) {
                transaction.rollback();
                return false;
            }
            upsertTrialTurn(database, turn);
            transaction.commit();
            return true;
        }
    }

    static boolean claimNextTurn(Database database, String id, int generation, String owner, ZonedDateTime leaseUntil) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, owner = ?, lease_until = ?, "
                + "generation = generation + 1 WHERE id = ? AND status = ? AND generation = ?",
            EvalEnums.TrialStatus.PREPARING.name(), owner, leaseUntil, id,
            EvalEnums.TrialStatus.AWAITING_NEXT_TURN.name(), generation) > 0;
    }

    static boolean resetExpiredNextTurnLease(Database database, String id, int generation, ZonedDateTime leaseUntil) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, owner = NULL, lease_until = ?, "
                + "generation = generation + 1 WHERE id = ? AND generation = ? AND status = ?",
            EvalEnums.TrialStatus.AWAITING_NEXT_TURN.name(), leaseUntil, id, generation,
            EvalEnums.TrialStatus.PREPARING.name()) > 0;
    }

    static boolean recoverPreparingToExecuting(Database database, String id, int generation, String agentRunId,
                                               ZonedDateTime leaseUntil) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, owner = NULL, agent_run_id = ?, "
                + "lease_until = ?, generation = generation + 1 WHERE id = ? AND generation = ? AND status = ?",
            EvalEnums.TrialStatus.EXECUTING.name(), agentRunId, leaseUntil, id, generation,
            EvalEnums.TrialStatus.PREPARING.name()) > 0;
    }

    static boolean markAwaitingNextTurnCancelled(Database database, String runId, ZonedDateTime completedAt) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET status = ?, execution_result = ?, task_result = ?, "
                + "conversation_stop_reason = ?, completed_at = ? WHERE run_id = ? AND status = ?",
            EvalEnums.TrialStatus.FINAL.name(), EvalEnums.ExecutionResult.CANCELLED.name(),
            EvalEnums.TaskResult.UNMEASURED.name(), "CANCELLED", completedAt, runId,
            EvalEnums.TrialStatus.AWAITING_NEXT_TURN.name()) > 0;
    }

    static boolean updateTrialSimulatorUsage(Database database, String id, int generation, String simulatorUsageJson) {
        return database.execute("UPDATE " + TRIAL_TABLE + " SET simulator_usage_json = ?::jsonb "
                + "WHERE id = ? AND generation = ? AND status <> ?",
            EvalRunRowMapper.jsonOrNull(simulatorUsageJson), id, generation,
            EvalEnums.TrialStatus.FINAL.name()) > 0;
    }

    static void upsertTrialTurn(Database database, EvalTrialTurnEntity turn) {
        database.execute("INSERT INTO " + TURN_TABLE + " (id, trial_id, turn_index, user_message, user_source, "
                + "agent_run_id, execution_result, agent_output, turn_trace_json, usage_json, simulator_usage_json, "
                + "simulator_signal, simulator_reason, error, created_at, completed_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (trial_id, turn_index) DO UPDATE SET "
                + "user_message = EXCLUDED.user_message, "
                + "user_source = EXCLUDED.user_source, "
                + "agent_run_id = COALESCE(EXCLUDED.agent_run_id, " + TURN_TABLE + ".agent_run_id), "
                + "execution_result = COALESCE(EXCLUDED.execution_result, " + TURN_TABLE + ".execution_result), "
                + "agent_output = COALESCE(EXCLUDED.agent_output, " + TURN_TABLE + ".agent_output), "
                + "turn_trace_json = COALESCE(EXCLUDED.turn_trace_json, " + TURN_TABLE + ".turn_trace_json), "
                + "usage_json = COALESCE(EXCLUDED.usage_json, " + TURN_TABLE + ".usage_json), "
                + "simulator_usage_json = COALESCE(EXCLUDED.simulator_usage_json, " + TURN_TABLE + ".simulator_usage_json), "
                + "simulator_signal = COALESCE(EXCLUDED.simulator_signal, " + TURN_TABLE + ".simulator_signal), "
                + "simulator_reason = COALESCE(EXCLUDED.simulator_reason, " + TURN_TABLE + ".simulator_reason), "
                + "error = COALESCE(EXCLUDED.error, " + TURN_TABLE + ".error), "
                + "completed_at = COALESCE(EXCLUDED.completed_at, " + TURN_TABLE + ".completed_at)",
            turn.id, turn.trialId, turn.turnIndex, turn.userMessage, turn.userSource, turn.agentRunId,
            EvalRunRowMapper.enumName(turn.executionResult), turn.agentOutput,
            EvalRunRowMapper.jsonOrNull(turn.turnTraceJson), EvalRunRowMapper.jsonOrNull(turn.usageJson),
            EvalRunRowMapper.jsonOrNull(turn.simulatorUsageJson), turn.simulatorSignal, turn.simulatorReason,
            turn.error, turn.createdAt, turn.completedAt);
    }

    static List<EvalTrialTurnEntity> listTrialTurns(Database database, String trialId) {
        return database.select(TURN_SELECT + " WHERE trial_id = ? ORDER BY turn_index ASC",
                PgTrialTurnRow.class, trialId)
            .stream().map(EvalRunRowMapper::toTrialTurn).toList();
    }

    static Optional<EvalTrialTurnEntity> getTrialTurn(Database database, String trialId, int turnIndex) {
        return database.selectOne(TURN_SELECT + " WHERE trial_id = ? AND turn_index = ?",
                PgTrialTurnRow.class, trialId, turnIndex)
            .map(EvalRunRowMapper::toTrialTurn);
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
