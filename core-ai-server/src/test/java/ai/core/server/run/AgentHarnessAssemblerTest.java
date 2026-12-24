package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.doomloop.DoomLoopLifecycle;
import ai.core.agent.guard.GuardStatus;
import ai.core.agent.guard.JsonSchemaCompletionGuard;
import ai.core.agent.guard.OutcomeRubricGuard;
import ai.core.agent.guard.RunHarnessState;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.decision.DecisionUsage;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.domain.AgentBudgetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentDoomLoopConfig;
import ai.core.server.domain.AgentOutcomeGuardConfig;
import ai.core.server.domain.AgentOutcomeProbeConfig;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.OutcomeGraderMode;
import ai.core.server.domain.OutcomeProbeType;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillResource;
import ai.core.server.skill.SkillService;
import ai.core.telemetry.AgentTracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class AgentHarnessAssemblerTest {
    static final String PASS = "{\"verdict\":\"PASS\",\"failed_criteria\":[],\"feedback\":\"\"}";
    static final String FAIL = "{\"verdict\":\"FAIL\",\"failed_criteria\":[\"value\"],\"feedback\":\"fix value\"}";
    static final String OUTPUT = "{\"value\":42}";

    static AgentDefinition definition() {
        var definition = new AgentDefinition();
        definition.id = "agent";
        definition.userId = "owner";
        definition.name = "example";
        definition.type = DefinitionType.AGENT;
        definition.status = AgentStatus.PUBLISHED;
        var config = new AgentPublishedConfig();
        definition.publishedConfig = config;
        config.enableMemory = Boolean.FALSE;
        config.model = "main";
        config.systemPrompt = "test";
        config.responseSchema = "{\"type\":\"object\",\"required\":[\"value\"]}";
        config.responseSchemaStrict = Boolean.TRUE;
        config.decideFailClosed = Boolean.TRUE;
        config.budgetConfig = new AgentBudgetConfig();
        config.budgetConfig.maxTimeSeconds = 60L;
        config.budgetConfig.maxTokens = 50_000L;
        config.doomLoopConfig = new AgentDoomLoopConfig();
        config.doomLoopConfig.windowSize = 4;
        config.doomLoopConfig.threshold = 2;
        config.outcomeGuard = new AgentOutcomeGuardConfig();
        config.outcomeGuard.enabled = Boolean.TRUE;
        config.outcomeGuard.rubricRef = "team/check:guide.md";
        config.outcomeGuard.resolvedRubricSnapshot = "frozen rules";
        config.outcomeGuard.graderMode = OutcomeGraderMode.LLM_ONLY;
        config.outcomeGuard.llmGraderModel = "judge";
        var probe = new AgentOutcomeProbeConfig();
        probe.name = "valid";
        probe.instructions = "check the value";
        probe.type = OutcomeProbeType.NOUL;
        config.outcomeGuard.probes = List.of(probe);
        return definition;
    }

    @Test
    void publishedConfigurationOverridesDraftAndSupportsLazyContext() {
        var definition = definition();
        definition.responseSchema = "invalid draft schema";
        definition.outcomeGuard = new AgentOutcomeGuardConfig();
        definition.outcomeGuard.rubric = "edited rubric";
        var llm = new ScriptedProvider(OUTPUT, PASS);
        var builder = Agent.builder().llmProvider(llm).compression(false);
        AgentHarnessAssembler.apply(builder, definition, null, null);
        var agent = builder.build();
        assertInstanceOf(JsonSchemaCompletionGuard.class, agent.getCompletionGuards().getFirst());
        assertInstanceOf(OutcomeRubricGuard.class, agent.getCompletionGuards().getLast());
        var context = ExecutionContext.empty();
        assertNull(context.getDecisionProvider());
        assertEquals(OUTPUT, agent.run("query", context));
        assertTrue(RunHarnessState.isDecideFailClosed(context));
        assertEquals(GuardStatus.SATISFIED, RunHarnessState.of(context).outcomeGuardResult().status());
        assertEquals(50_000L, context.getRunBudget().tokens().limitTokens());
        assertEquals(24L, context.getRunBudget().tokens().spentTokens());
        assertNotNull(context.getRunBudget().time());
        assertTrue(context.getLifecycle().stream().anyMatch(DoomLoopLifecycle.class::isInstance));
        assertTrue(llm.requests.getFirst().responseFormat.jsonSchema.strict);
        var system = llm.requests.getLast().messages.getFirst().getTextContent();
        assertTrue(system.contains("frozen rules"));
        assertTrue(system.contains("check the value"));
        assertFalse(system.contains("edited rubric"));
        assertEquals("judge", llm.requests.getLast().model);
    }

    @Test
    void draftReferenceIsResolvedAtConstructionAndMissingPublishedSnapshotFailsClosed() {
        var definition = definition();
        definition.publishedConfig.outcomeGuard.resolvedRubricSnapshot = null;
        assertThrows(IllegalStateException.class, () -> AgentHarnessAssembler.apply(Agent.builder(), definition, null, null));
        definition.outcomeGuard = definition.publishedConfig.outcomeGuard;
        definition.publishedConfig = null;
        definition.status = AgentStatus.DRAFT;
        var skill = new SkillDefinition();
        skill.id = "ref";
        var guide = new SkillResource();
        guide.path = "guide.md";
        guide.content = "draft instructions";
        skill.resources = List.of(guide);
        var skills = mock(SkillService.class);
        when(skills.findByQualifiedNameOrNull("team/check")).thenReturn(skill);
        var llm = new ScriptedProvider(OUTPUT, PASS);
        var builder = Agent.builder().llmProvider(llm).compression(false);
        AgentHarnessAssembler.apply(builder, definition, null, skills);
        guide.content = "different";
        assertEquals(OUTPUT, builder.build().run("query"));
        assertTrue(llm.requests.getLast().messages.getFirst().getTextContent().contains("draft instructions"));
    }

    @Test
    void exhaustedOutputBudgetPreventsNewPaidReviews() {
        verifyBudget(OutcomeGraderMode.LLM_ONLY, 256, 0, 0, GuardStatus.MAX_ITERATIONS_REACHED);
        verifyBudget(OutcomeGraderMode.DECISION_WITH_LLM_FALLBACK, 256, 0, 0, GuardStatus.MAX_ITERATIONS_REACHED);
        verifyBudget(OutcomeGraderMode.DECISION_WITH_LLM_FALLBACK, 258, 1, 0, GuardStatus.GRADER_ERROR);
    }

    @Test
    void judgeReceivesRemainingOutputAllowanceAndIsChargedOnce() {
        verifyBudget(OutcomeGraderMode.LLM_ONLY, 512, 0, 1, GuardStatus.SATISFIED);
        verifyBudget(OutcomeGraderMode.DECISION_WITH_LLM_FALLBACK, 512, 1, 1, GuardStatus.SATISFIED);
    }

    @Test
    void overreportedUsageCannotTurnAnExhaustedReviewIntoAPass() {
        verifyBudget(OutcomeGraderMode.LLM_ONLY, 258, 0, 1, GuardStatus.GRADER_ERROR);
    }

    private void verifyBudget(OutcomeGraderMode mode, long limit, int decisions, int judges, GuardStatus expected) {
        var definition = definition();
        definition.publishedConfig.budgetConfig.maxOutputTokens = limit;
        definition.publishedConfig.outcomeGuard.graderMode = mode;
        var context = ExecutionContext.empty();
        var count = new AtomicInteger();
        context.setDecisionProvider(request -> {
            count.incrementAndGet();
            var answer = new DecisionAnswer("valid", DecisionType.NOUL, 0.1, null, null, null, null, null);
            return new DecisionResponse(Map.of("valid", answer), "decision", new DecisionUsage(6, 2));
        });
        var llm = new ScriptedProvider(OUTPUT, PASS);
        llm.mainOutputTokens = 256;
        var builder = Agent.builder().llmProvider(llm).compression(false);
        AgentHarnessAssembler.apply(builder, definition, context, null);
        var agent = builder.build();
        agent.run("query", context);
        var run = new AgentRun();
        run.status = RunStatus.COMPLETED;
        AgentHarnessAssembler.populateRunTelemetry(run, agent);
        assertEquals(decisions, count.get());
        assertEquals(1 + judges, llm.requests.size());
        if (judges == 1) assertEquals(limit - 256 - 2L * decisions, llm.requests.getLast().maxCompletionTokens.longValue());
        var spent = 256 + 2 * decisions + 3 * judges;
        assertEquals(spent, context.getRunBudget().tokens().completionTokens());
        assertEquals(spent, agent.getCurrentTokenUsage().getCompletionTokens());
        assertEquals(expected.name(), run.outcomeEvaluation.status.name());
        assertEquals(limit <= spent, run.budgetExhausted);
    }

    @Test
    void unconfiguredAgentHasNoNewBehavior() {
        var context = ExecutionContext.empty();
        var builder = Agent.builder().llmProvider(new ScriptedProvider("answer")).compression(false);
        AgentHarnessAssembler.apply(builder, new AgentDefinition(), context, null);
        var agent = builder.build();
        assertFalse(agent.hasStructuredOrOutcomeGuard());
        assertNull(context.getRunBudget());
        assertEquals("answer", agent.run("question", context));
        assertNull(RunHarnessState.of(context).outcomeGuardResult());
    }

    @Test
    void assemblerWiresTracerAndTranscriptIncludesGraderEvents() {
        var definition = definition();
        definition.publishedConfig.outcomeGuard.graderMode = OutcomeGraderMode.DECISION_WITH_LLM_FALLBACK;
        var recorder = new SpanRecorder();
        try (var sdk = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(recorder).build()).build()) {
            var tracer = new AgentTracer(sdk, true);
            var context = ExecutionContext.empty();
            context.setDecisionProvider(request -> {
                var answer = new DecisionAnswer("valid", DecisionType.NOUL, 0.35, null, null, null, null, null);
                return new DecisionResponse(Map.of("valid", answer), "decision", new DecisionUsage(6, 2));
            });
            var llm = new ScriptedProvider(OUTPUT, FAIL, OUTPUT, PASS);
            var builder = Agent.builder().llmProvider(llm).compression(false).tracer(tracer);
            AgentHarnessAssembler.apply(builder, definition, context, null, tracer);
            var agent = builder.build();
            assertEquals(OUTPUT, agent.run("query", context));
            assertTrue(recorder.spans.stream().anyMatch(s -> "agent.outcome_rubric_guard".equals(s.getName())));
            var transcript = AgentTranscriptBuilder.fromAgent(agent);
            var graderEntries = transcript.stream().filter(e -> "grader".equals(e.role)).toList();
            assertEquals(2, graderEntries.size());
            assertEquals("NEEDS_REVISION", graderEntries.getFirst().status);
            assertTrue(graderEntries.getFirst().content.contains("fix value"));
            assertTrue(graderEntries.getFirst().result.contains("\"probe_scores\""));
            assertEquals("SATISFIED", graderEntries.getLast().status);
            var run = new AgentRun();
            run.status = RunStatus.COMPLETED;
            AgentHarnessAssembler.populateRunTelemetry(run, agent);
            var summary = new ai.core.api.server.run.AgentRunView();
            AgentRunViewMapper.fillSummary(summary, run);
            assertNotNull(summary.outcomeEvaluation);
            assertEquals("SATISFIED", summary.outcomeEvaluation.status.name());
            assertEquals(2, summary.outcomeEvaluation.iterationsUsed);
            assertNotNull(summary.stageLatenciesMs);
        }
    }

    private static final class SpanRecorder implements SpanProcessor {
        final List<SpanData> spans = new ArrayList<>();

        @Override
        public void onStart(Context parentContext, ReadWriteSpan span) {
        }

        @Override
        public boolean isStartRequired() {
            return false;
        }

        @Override
        public void onEnd(ReadableSpan span) {
            spans.add(span.toSpanData());
        }

        @Override
        public boolean isEndRequired() {
            return true;
        }
    }

    static final class ScriptedProvider extends LiteLLMProvider {
        final List<CompletionRequest> requests = new ArrayList<>();
        int mainOutputTokens = 3;
        private final Queue<String> replies = new ConcurrentLinkedQueue<>();

        ScriptedProvider(String... responses) {
            super(new LLMProviderConfig("main", 0.0, null), "https://unit.invalid", "test");
            replies.addAll(List.of(responses));
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            requests.add(request);
            String content = replies.remove();
            int output = requests.size() == 1 ? mainOutputTokens : 3;
            var usage = new Usage(9, output, 9 + output);
            var details = new Usage.PromptTokensDetails();
            details.cachedTokens = 4;
            usage.setPromptTokensDetails(details);
            var choice = Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, content));
            return CompletionResponse.of(List.of(choice), usage);
        }
    }
}
