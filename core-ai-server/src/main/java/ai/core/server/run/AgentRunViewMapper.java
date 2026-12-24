package ai.core.server.run;

import ai.core.api.server.agent.OutcomeGraderModeView;
import ai.core.api.server.run.AgentCallResponse;
import ai.core.api.server.run.AgentRunDetailView;
import ai.core.api.server.run.AgentRunView;
import ai.core.api.server.run.OutcomeEvaluationView;
import ai.core.api.server.run.OutcomeGuardStatusView;
import ai.core.api.server.run.StageLatenciesView;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.OutcomeEvaluationRecord;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.StageLatenciesRecord;

import java.util.Map;
import java.util.Objects;

/**
 * @author Lim Chen
 */
final class AgentRunViewMapper {
    static AgentCallResponse toCallResponse(String runId, AgentRun run) {
        var response = new AgentCallResponse();
        response.runId = runId;
        if (run == null) {
            response.status = RunStatusViews.of(RunStatus.PENDING.name());
            return response;
        }
        response.status = RunStatusViews.of(run.status.name());
        response.output = run.output;
        response.error = run.error;
        response.tokenUsage = tokenUsage(run);
        response.traceId = run.traceId;
        response.outcomeEvaluation = evaluation(run.outcomeEvaluation);
        response.stageLatenciesMs = latencies(run.stageLatenciesMs);
        response.costUsd = run.costUsd;
        response.budgetExhausted = run.budgetExhausted;
        return response;
    }

    static Map<String, Long> tokenUsage(AgentRun run) {
        var usage = run.tokenUsage;
        if (usage == null) return null;
        return Map.of("input", Objects.requireNonNullElse(usage.input, 0L),
            "output", Objects.requireNonNullElse(usage.output, 0L), "cached", Objects.requireNonNullElse(usage.cached, 0L));
    }

    static void fillSummary(AgentRunView view, AgentRun entity) {
        view.outcomeEvaluation = evaluation(entity.outcomeEvaluation);
        view.stageLatenciesMs = latencies(entity.stageLatenciesMs);
        view.costUsd = entity.costUsd;
        view.budgetExhausted = entity.budgetExhausted;
    }

    static void fillDetails(AgentRunDetailView view, AgentRun entity) {
        view.outcomeEvaluation = evaluation(entity.outcomeEvaluation);
        view.stageLatenciesMs = latencies(entity.stageLatenciesMs);
        view.costUsd = entity.costUsd;
        view.budgetExhausted = entity.budgetExhausted;
    }

    private static OutcomeEvaluationView evaluation(OutcomeEvaluationRecord record) {
        if (record == null) return null;
        var view = new OutcomeEvaluationView();
        view.status = record.status == null ? null : OutcomeGuardStatusView.valueOf(record.status.name());
        view.schemaValid = record.schemaValid;
        view.nativeResponseFormatDegraded = record.nativeResponseFormatDegraded;
        view.evidenceTruncated = record.evidenceTruncated;
        view.iterationsUsed = record.iterationsUsed;
        view.graderMode = record.graderMode == null ? null : OutcomeGraderModeView.valueOf(record.graderMode.name());
        view.probeScores = record.probeScores;
        view.failedCriteria = record.failedCriteria;
        view.graderDegraded = record.graderDegraded;
        view.errorMessage = record.errorMessage;
        return view;
    }

    private static StageLatenciesView latencies(StageLatenciesRecord record) {
        if (record == null) return null;
        var view = new StageLatenciesView();
        view.queueWaitMs = record.queueWaitMs;
        view.mcpMs = record.mcpMs;
        view.decisionMs = record.decisionMs;
        view.llmMs = record.llmMs;
        view.outcomeGradeMs = record.outcomeGradeMs;
        view.totalMs = record.totalMs;
        return view;
    }

    private AgentRunViewMapper() {
    }
}
