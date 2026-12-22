package ai.core.server.agent;

import ai.core.api.server.agent.AgentBudgetConfigView;
import ai.core.api.server.agent.AgentDoomLoopConfigView;
import ai.core.api.server.agent.AgentOutcomeGuardConfigView;
import ai.core.api.server.agent.AgentOutcomeProbeConfigView;
import ai.core.api.server.agent.OnGraderErrorView;
import ai.core.api.server.agent.OutcomeGraderModeView;
import ai.core.api.server.agent.OutcomeProbeTypeView;
import ai.core.server.domain.AgentBudgetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentDoomLoopConfig;
import ai.core.server.domain.AgentOutcomeGuardConfig;
import ai.core.server.domain.AgentOutcomeProbeConfig;
import ai.core.server.domain.OnGraderError;
import ai.core.server.domain.OutcomeGraderMode;
import ai.core.server.domain.OutcomeProbeType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
final class AgentHarnessConfigMapper {
    static void apply(AgentDefinition entity, Boolean strict, AgentOutcomeGuardConfigView guard, AgentBudgetConfigView budget,
                      AgentDoomLoopConfigView doomLoop, Boolean failClosed) {
        if (strict != null) entity.responseSchemaStrict = strict;
        if (guard != null) entity.outcomeGuard = fromView(guard);
        if (budget != null) entity.budgetConfig = fromView(budget);
        if (doomLoop != null) entity.doomLoopConfig = fromView(doomLoop);
        if (failClosed != null) entity.decideFailClosed = failClosed;
    }

    static AgentBudgetConfigView toView(AgentBudgetConfig source) {
        if (source == null) return null;
        var target = new AgentBudgetConfigView();
        target.maxTokens = source.maxTokens;
        target.maxOutputTokens = source.maxOutputTokens;
        target.maxCostUsd = source.maxCostUsd;
        target.maxTimeSeconds = source.maxTimeSeconds;
        return target;
    }

    static AgentDoomLoopConfigView toView(AgentDoomLoopConfig source) {
        if (source == null) return null;
        var target = new AgentDoomLoopConfigView();
        target.enabled = source.enabled;
        target.windowSize = source.windowSize;
        target.threshold = source.threshold;
        return target;
    }

    static AgentOutcomeGuardConfigView toView(AgentOutcomeGuardConfig source) {
        if (source == null) return null;
        var target = new AgentOutcomeGuardConfigView();
        target.enabled = source.enabled;
        target.rubric = source.rubric;
        target.rubricRef = source.rubricRef;
        target.probes = source.probes == null ? null : source.probes.stream().map(AgentHarnessConfigMapper::toView).toList();
        target.graderMode = source.graderMode == null ? null : OutcomeGraderModeView.valueOf(source.graderMode.name());
        target.grayZoneLow = source.grayZoneLow;
        target.grayZoneHigh = source.grayZoneHigh;
        target.llmGraderModel = source.llmGraderModel;
        target.maxIterations = source.maxIterations;
        target.onGraderError = source.onGraderError == null ? null : OnGraderErrorView.valueOf(source.onGraderError.name());
        target.escalationTriggerJsonPaths = copy(source.escalationTriggerJsonPaths);
        target.requiredEvidenceTools = copy(source.requiredEvidenceTools);
        target.toolEvidenceMaxChars = source.toolEvidenceMaxChars;
        target.evidenceIncludeTools = copy(source.evidenceIncludeTools);
        target.evidenceExcludeTools = copy(source.evidenceExcludeTools);
        target.decisionConfig = copy(source.decisionConfig);
        target.llmConfig = copy(source.llmConfig);
        target.agentConfig = copy(source.agentConfig);
        target.externalConfig = copy(source.externalConfig);
        return target;
    }

    private static AgentOutcomeProbeConfigView toView(AgentOutcomeProbeConfig source) {
        if (source == null) return null;
        var target = new AgentOutcomeProbeConfigView();
        target.name = source.name;
        target.type = source.type == null ? null : OutcomeProbeTypeView.valueOf(source.type.name());
        target.instructions = source.instructions;
        target.criteria = copy(source.criteria);
        target.levels = copy(source.levels);
        target.failWhen = source.failWhen;
        target.failThreshold = source.failThreshold;
        target.grayZoneLow = source.grayZoneLow;
        target.remediationHint = source.remediationHint;
        return target;
    }

    private static AgentBudgetConfig fromView(AgentBudgetConfigView source) {
        if (source == null) return null;
        var target = new AgentBudgetConfig();
        target.maxTokens = source.maxTokens;
        target.maxOutputTokens = source.maxOutputTokens;
        target.maxCostUsd = source.maxCostUsd;
        target.maxTimeSeconds = source.maxTimeSeconds;
        return target;
    }

    private static AgentDoomLoopConfig fromView(AgentDoomLoopConfigView source) {
        if (source == null) return null;
        var target = new AgentDoomLoopConfig();
        target.enabled = source.enabled;
        target.windowSize = source.windowSize;
        target.threshold = source.threshold;
        return target;
    }

    private static AgentOutcomeGuardConfig fromView(AgentOutcomeGuardConfigView source) {
        if (source == null) return null;
        var target = new AgentOutcomeGuardConfig();
        target.enabled = source.enabled;
        target.rubric = source.rubric;
        target.rubricRef = source.rubricRef;
        target.probes = source.probes == null ? null : source.probes.stream().map(AgentHarnessConfigMapper::fromView).toList();
        target.graderMode = source.graderMode == null ? null : OutcomeGraderMode.valueOf(source.graderMode.name());
        target.grayZoneLow = source.grayZoneLow;
        target.grayZoneHigh = source.grayZoneHigh;
        target.llmGraderModel = source.llmGraderModel;
        target.maxIterations = source.maxIterations;
        target.onGraderError = source.onGraderError == null ? null : OnGraderError.valueOf(source.onGraderError.name());
        target.escalationTriggerJsonPaths = copy(source.escalationTriggerJsonPaths);
        target.requiredEvidenceTools = copy(source.requiredEvidenceTools);
        target.toolEvidenceMaxChars = source.toolEvidenceMaxChars;
        target.evidenceIncludeTools = copy(source.evidenceIncludeTools);
        target.evidenceExcludeTools = copy(source.evidenceExcludeTools);
        target.decisionConfig = copy(source.decisionConfig);
        target.llmConfig = copy(source.llmConfig);
        target.agentConfig = copy(source.agentConfig);
        target.externalConfig = copy(source.externalConfig);
        return target;
    }

    private static AgentOutcomeProbeConfig fromView(AgentOutcomeProbeConfigView source) {
        if (source == null) return null;
        var target = new AgentOutcomeProbeConfig();
        target.name = source.name;
        target.type = source.type == null ? null : OutcomeProbeType.valueOf(source.type.name());
        target.instructions = source.instructions;
        target.criteria = copy(source.criteria);
        target.levels = copy(source.levels);
        target.failWhen = source.failWhen;
        target.failThreshold = source.failThreshold;
        target.grayZoneLow = source.grayZoneLow;
        target.remediationHint = source.remediationHint;
        return target;
    }

    private static Map<String, String> copy(Map<String, String> source) {
        return source == null ? null : new LinkedHashMap<>(source);
    }

    private static List<String> copy(List<String> source) {
        return source == null ? null : List.copyOf(source);
    }

    private AgentHarnessConfigMapper() {
    }
}
