package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.AgentBuilder;
import ai.core.agent.AgentHarnessOptions;
import ai.core.agent.CancelReason;
import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.CostBudget;
import ai.core.agent.budget.RunBudget;
import ai.core.agent.budget.TimeBudget;
import ai.core.agent.budget.TokenBudget;
import ai.core.agent.budget.TokenEstimator;
import ai.core.agent.guard.GraderEnvelopeConfig;
import ai.core.agent.guard.GraderMode;
import ai.core.agent.guard.OnGraderError;
import ai.core.agent.guard.OutcomeGuardResult;
import ai.core.agent.guard.OutcomeProbe;
import ai.core.agent.guard.OutcomeProbeType;
import ai.core.agent.guard.OutcomeRubricGuard;
import ai.core.agent.guard.OutcomeRubricGuardConfig;
import ai.core.agent.guard.RunHarnessState;
import ai.core.agent.guard.TieredOutcomeGrader;
import ai.core.llm.domain.Usage;
import ai.core.telemetry.Tracer;
import ai.core.tool.approval.AgentHarnessSnapshot;
import ai.core.server.agent.AgentExecutableConfigFactory;
import ai.core.server.agent.AgentHarnessConfigValidator;
import ai.core.server.domain.AgentBudgetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentDoomLoopConfig;
import ai.core.server.domain.AgentOutcomeGuardConfig;
import ai.core.server.domain.AgentOutcomeProbeConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.OutcomeEvaluationRecord;
import ai.core.server.domain.OutcomeGraderMode;
import ai.core.server.domain.OutcomeGuardStatus;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.StageLatenciesRecord;
import ai.core.server.skill.SkillService;
import core.framework.util.Strings;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.function.Supplier;

/**
 * @author Lim Chen
 */
public final class AgentHarnessAssembler {
    public static void apply(AgentBuilder builder, AgentDefinition definition, ExecutionContext context, SkillService skills) {
        apply(builder, definition, context, skills, null);
    }

    public static void apply(AgentBuilder builder, AgentDefinition definition, ExecutionContext context, SkillService skills, Tracer tracer) {
        applyInternal(builder, definition, context, skills, tracer, null);
    }

    public static void applyForResume(AgentBuilder builder, AgentDefinition definition, ExecutionContext context,
                                      SkillService skills, Tracer tracer, AgentHarnessSnapshot snapshot) {
        applyInternal(builder, definition, context, skills, tracer, snapshot);
    }

    private static void applyInternal(AgentBuilder builder, AgentDefinition definition, ExecutionContext context,
                                      SkillService skills, Tracer tracer, AgentHarnessSnapshot snapshot) {
        if (definition == null) return;
        var config = definition.publishedConfig;
        if (config == null) {
            if (!configured(definition)) return;
            config = AgentExecutableConfigFactory.fromEditableDefinition(definition);
        }
        if (!Strings.isBlank(config.responseSchema)) {
            builder.responseSchema(config.responseSchema, Boolean.TRUE.equals(config.responseSchemaStrict));
        }
        var guard = config.outcomeGuard;
        if (guard != null && Boolean.TRUE.equals(guard.enabled)) {
            var rubric = rubric(guard, definition, skills);
            var guardConfig = graderConfig(guard, rubric, config.responseSchema);
            builder.completionGuard(new OutcomeRubricGuard(guardConfig, new TieredOutcomeGrader(guardConfig), tracer));
        }
        configureDoomLoop(builder, config.doomLoopConfig);
        configureOptions(builder, context, config.budgetConfig, Boolean.TRUE.equals(config.decideFailClosed), snapshot);
    }

    private static boolean configured(AgentDefinition definition) {
        return definition.outcomeGuard != null || definition.budgetConfig != null || definition.doomLoopConfig != null
            || Boolean.TRUE.equals(definition.decideFailClosed) || !Strings.isBlank(definition.responseSchema);
    }

    private static String rubric(AgentOutcomeGuardConfig guard, AgentDefinition definition, SkillService skills) {
        if (!Strings.isBlank(guard.resolvedRubricSnapshot)) return guard.resolvedRubricSnapshot;
        if (Strings.isBlank(guard.rubricRef)) return guard.rubric;
        if (definition.publishedConfig != null && definition.status != AgentStatus.DRAFT) {
            throw new IllegalStateException("Published rubric snapshot is missing");
        }
        if (skills == null) throw new IllegalStateException("Skill service unavailable for draft rubric");
        return AgentHarnessConfigValidator.resolveRubric(skills, guard.rubricRef, definition.userId);
    }

    private static OutcomeRubricGuardConfig graderConfig(AgentOutcomeGuardConfig guard, String rubric, String schema) {
        var probes = guard.probes == null ? List.<OutcomeProbe>of() : guard.probes.stream().map(AgentHarnessAssembler::probe).toList();
        int quota = guard.toolEvidenceMaxChars == null ? GraderEnvelopeConfig.defaults().toolEvidenceMaxChars() : guard.toolEvidenceMaxChars;
        var envelope = new GraderEnvelopeConfig(quota, guard.evidenceIncludeTools, guard.evidenceExcludeTools);
        var mode = guard.graderMode == null ? null : GraderMode.valueOf(guard.graderMode.name());
        var policy = guard.onGraderError == null ? null : OnGraderError.valueOf(guard.onGraderError.name());
        var decision = guard.decisionConfig == null ? null : guard.decisionConfig.get("model");
        var judge = guard.llmGraderModel;
        if (guard.llmConfig != null && Strings.isBlank(judge)) judge = guard.llmConfig.get("model");
        return new OutcomeRubricGuardConfig(rubric, probes, schema, guard.requiredEvidenceTools, mode, guard.grayZoneLow,
            guard.grayZoneHigh, decision, judge, guard.maxIterations, policy, guard.escalationTriggerJsonPaths, envelope);
    }

    private static OutcomeProbe probe(AgentOutcomeProbeConfig config) {
        return new OutcomeProbe(config.name, OutcomeProbeType.valueOf(config.type.name()), config.instructions, config.criteria,
            config.levels, config.failWhen, config.failThreshold, config.grayZoneLow, config.remediationHint);
    }

    private static void configureDoomLoop(AgentBuilder builder, AgentDoomLoopConfig config) {
        if (config == null) return;
        builder.doomLoopDetection(!Boolean.FALSE.equals(config.enabled));
        if (config.windowSize != null) builder.doomLoopWindowSize(config.windowSize);
        if (config.threshold != null) builder.doomLoopThreshold(config.threshold);
    }

    private static void configureOptions(AgentBuilder builder, ExecutionContext context, AgentBudgetConfig config,
                                         boolean failClosed, AgentHarnessSnapshot snapshot) {
        if (config == null && !failClosed) return;
        Supplier<RunBudget> factory = config == null ? null : () -> budget(config, snapshot);
        builder.harnessOptions(new AgentHarnessOptions(failClosed, factory));
        if (context != null) {
            RunHarnessState.attach(context).setDecideFailClosed(failClosed);
            if (factory != null) context.setRunBudget(factory.get());
        }
    }

    private static RunBudget budget(AgentBudgetConfig config, AgentHarnessSnapshot snapshot) {
        TimeBudget time = null;
        if (config.maxTimeSeconds != null) {
            long elapsedMs = snapshot != null ? Math.max(0L, snapshot.activeElapsedMs()) : 0L;
            long remainingMs = Math.max(30_000L, config.maxTimeSeconds * 1000L - elapsedMs);
            time = TimeBudget.ofMillis(remainingMs, 0L, System.nanoTime(), Instant.now(), System::nanoTime);
        }
        long total = config.maxTokens == null ? 0L : config.maxTokens;
        long output = config.maxOutputTokens == null ? 0L : config.maxOutputTokens;
        var tokens = total == 0 && output == 0 ? null : TokenBudget.of(total == 0 ? Long.MAX_VALUE : total, output, null, null, true);
        var cost = config.maxCostUsd == null || config.maxCostUsd == 0 ? null : CostBudget.ofUsd(config.maxCostUsd, null);
        if (snapshot != null && snapshot.budgetUsage() != null) {
            var usage = snapshot.budgetUsage();
            if (tokens != null && (usage.promptTokens() > 0 || usage.completionTokens() > 0)) {
                int prompt = (int) Math.min(Integer.MAX_VALUE, usage.promptTokens());
                int completion = (int) Math.min(Integer.MAX_VALUE, usage.completionTokens());
                tokens.record(new Usage(prompt, completion, prompt + completion));
            }
            if (cost != null && usage.costMicros() > 0) {
                cost.recordMicros(usage.costMicros());
            }
        }
        return new RunBudget(time, tokens, cost, new TokenEstimator(1.10), 0);
    }

    static void populateRunTelemetry(AgentRun run, Agent agent) {
        var context = agent == null ? null : agent.getExecutionContext();
        var state = RunHarnessState.of(context);
        var timings = new StageLatenciesRecord();
        timings.queueWaitMs = elapsed(run.queuedAt, run.startedAt);
        timings.totalMs = elapsed(run.queuedAt == null ? run.startedAt : run.queuedAt, run.completedAt);
        timings.llmMs = state == null ? 0L : state.stageTimings().llmMs();
        timings.mcpMs = state == null ? 0L : state.stageTimings().mcpMs();
        timings.decisionMs = state == null ? 0L : state.stageTimings().decisionMs();
        timings.outcomeGradeMs = state == null ? 0L : state.stageTimings().outcomeGradeMs();
        run.stageLatenciesMs = timings;
        if (agent == null) return;
        run.tokenUsage = AgentRunExecutionCore.tokenUsage(agent);
        run.costUsd = agent.getCurrentCostUsd();
        run.budgetExhausted = exhausted(context);
        var outcome = state == null ? null : state.terminalOutcome(run.status == RunStatus.COMPLETED);
        if (outcome != null) run.outcomeEvaluation = evaluation(outcome);
    }

    static void countCommitted(AgentRun run, Agent agent, RunHarnessCounters counters) {
        if (agent == null || counters == null) return;
        var state = RunHarnessState.of(agent.getExecutionContext());
        if (state != null) counters.recordOutcome(run.outcomeEvaluation == null ? null : run.outcomeEvaluation.status, state.schemaRetryCount());
    }

    private static long elapsed(ZonedDateTime start, ZonedDateTime end) {
        return start == null || end == null ? 0 : Math.max(0L, Duration.between(start, end).toMillis());
    }

    private static boolean exhausted(ExecutionContext context) {
        if (context == null) return false;
        var budget = context.getRunBudget();
        var token = context.getCancellationToken();
        return token != null && token.getReason() == CancelReason.BUDGET_LIMITED || budget != null
            && (budget.isHardLimitReached() || budget.time() != null && budget.time().isExpired()
            || budget.tokens() != null && budget.tokens().remainingOutputTokens() == 0);
    }

    private static OutcomeEvaluationRecord evaluation(OutcomeGuardResult result) {
        var record = new OutcomeEvaluationRecord();
        record.status = OutcomeGuardStatus.valueOf(result.status().name());
        record.schemaValid = result.schemaValid();
        record.nativeResponseFormatDegraded = result.nativeResponseFormatDegraded();
        record.evidenceTruncated = result.evidenceTruncated();
        record.iterationsUsed = result.iterationsUsed();
        record.graderMode = result.graderMode() == null ? null : OutcomeGraderMode.valueOf(result.graderMode().name());
        record.probeScores = result.probeScores();
        record.failedCriteria = result.failedCriteria();
        record.graderDegraded = result.graderDegraded();
        record.errorMessage = result.errorMessage();
        return record;
    }

    private AgentHarnessAssembler() {
    }
}
