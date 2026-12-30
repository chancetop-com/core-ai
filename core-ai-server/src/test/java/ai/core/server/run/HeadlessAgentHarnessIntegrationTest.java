package ai.core.server.run;

import ai.core.agent.ExecutionContext;
import ai.core.api.server.run.AgentCallRequest;
import ai.core.api.server.run.TriggerRunByNameRequest;
import ai.core.api.server.run.TriggerRunRequest;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentNameResolutionService;
import ai.core.server.agent.AgentPublishService;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentQualityReceipt;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillResource;
import ai.core.server.domain.SkillTier;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.project.ProjectArtifactBinder;
import ai.core.server.quality.PublishCandidateBuilder;
import ai.core.server.quality.PublishQualityGate;
import ai.core.server.rbac.RoleRegistry;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.runtime.RuntimeLimits;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.sandboxhub.RunAgentRegistry;
import ai.core.server.skill.ServerSkillTool;
import ai.core.server.skill.SkillArchiveBuilder;
import ai.core.server.skill.SkillBlobStore;
import ai.core.server.skill.SkillPublishService;
import ai.core.server.skill.SkillService;
import ai.core.server.skill.SkillStore;
import ai.core.server.skill.SkillToolAssembler;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.trace.TraceStore;
import ai.core.server.user.UserStore;
import ai.core.server.web.AgentRunWebServiceImpl;
import ai.core.server.web.auth.AuthContext;
import ai.core.skill.SkillRegistry;
import ai.core.telemetry.TelemetryConfig;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallResult;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolRegistryFactory;
import ai.core.utils.JsonUtil;
import core.framework.internal.log.LogLevel;
import core.framework.internal.log.LogManager;
import core.framework.internal.inject.BeanFactory;
import core.framework.web.WebContext;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class HeadlessAgentHarnessIntegrationTest {
    private static final String OWNER = "owner";
    private static final String INPUT = "private-test-input";
    private static final String SECRET = "private-variable";
    private static final String OUTPUT = "{\"value\":\"private-output\",\"outcome_evaluation\":{\"status\":\"SATISFIED\"}}";
    private static final String FROZEN = "require verified information";

    private static AgentCallRequest request(String key) {
        var request = new AgentCallRequest();
        request.input = INPUT;
        request.idempotencyKey = key;
        request.runtimeVariables = Map.of("run_nonce", SECRET);
        request.waitTimeoutSeconds = 10;
        return request;
    }

    private static AgentRun copy(AgentRun run) {
        return JsonUtil.fromJson(AgentRun.class, JsonUtil.toJson(run));
    }

    private final AgentDefinition definition = AgentHarnessAssemblerTest.definition();
    private final AgentDefinitionStore definitions = mock(AgentDefinitionStore.class);
    private final AgentRunStore runs = mock(AgentRunStore.class);
    private final Map<String, AgentRun> stored = new ConcurrentHashMap<>();
    private final AgentRunner runner = new AgentRunner();
    private final AgentRunService service = new AgentRunService();
    private final RunHarnessCounters counters = new RunHarnessCounters();
    private final Transport llm = new Transport();
    private final LogManager logs = new LogManager();
    private final BeanFactory modules = new BeanFactory();
    private final SkillResource guide = new SkillResource();
    private final SkillDefinition skill = new SkillDefinition();
    private final AtomicReference<String> caller = new AtomicReference<>(OWNER);
    private final OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder().build()).build();
    private AgentRunWebServiceImpl web;
    private ServerSkillTool skillTool;

    @BeforeEach
    void setUp() {
        prepareStores();
        prepareServices();
        publish();
        runner.agentRunStore = runs;
        runner.lifecycleTransitions = AgentRunLifecycleTransitions.withoutEvents(runs);
        runner.sandboxService = new SandboxService();
        runner.artifactBinder = new ProjectArtifactBinder();
        runner.runAgents = new RunAgentRegistry();
        runner.runCanceller = new AgentRunCanceller();
        runner.runCanceller.agentRunStore = runs;
        runner.runCanceller.lifecycleTransitions = runner.lifecycleTransitions;
        runner.runCanceller.completions = runner.completions;
        runner.idempotency = new AgentRunIdempotencyService();
        runner.idempotency.store = new AgentRunIdempotencyServiceTest.Receipts();
        runner.idempotency.runs = runs;
        runner.idempotency.transitions = runner.lifecycleTransitions;
        runner.idempotency.counters = counters;
        runner.idempotency.completions = runner.completions;
        runner.tracer = new AgentRunTracer();
        runner.tracer.agentRunStore = runs;
        runner.tracer.telemetryConfig = mock(TelemetryConfig.class);
        when(runner.tracer.telemetryConfig.getOpenTelemetry()).thenReturn(sdk);
        runner.builder = AgentRunBuilderHarnessTest.builder(llm, runs);
        runner.builder.apiUserQuotaService = service.apiUserQuotaService;
        runner.builder.harnessCounters = counters;
        runner.builder.skillToolAssembler = new SkillToolAssembler();
        runner.builder.subAgentAssembler = new SubAgentAssembler();
        runner.builder.lifecycleTransitions = runner.lifecycleTransitions;
        when(runner.builder.toolRegistryService.resolveToToolRegistry(any(), anyString(), anyString())).thenAnswer(invocation -> {
            var registry = ToolRegistryFactory.createEmpty();
            registry.registerProvider(ListToolProvider.of("lookup", List.of(new Lookup(llm.observed))));
            return registry;
        });
    }

    @AfterEach
    void shutdown() {
        llm.release.countDown();
        runner.shutdown();
        sdk.close();
    }

    @Test
    void authenticatedCallPollingTriggersReplayAndTenantIsolation() {
        llm.useTool = true;
        var request = request("repeat");
        var response = logs.run("http", "call", log -> {
            var result = web.call("agent", request);
            assertFalse(log.trace().contains(INPUT));
            assertFalse(log.trace().contains(SECRET));
            assertFalse(log.trace().contains("private-output"));
            return result;
        });
        assertEquals("COMPLETED", response.status.name());
        assertEquals(OUTPUT, response.output);
        assertEquals(SECRET, llm.observed.get());
        assertEquals("SATISFIED", response.outcomeEvaluation.status.name());
        assertTrue(response.outcomeEvaluation.schemaValid);
        assertNotNull(response.traceId);
        assertNotNull(response.stageLatenciesMs.totalMs);
        assertNotNull(response.costUsd);
        assertFalse(response.budgetExhausted);
        assertEquals(8L, response.tokenUsage.get("cached") - llm.judgeCached.get());
        assertEquals(12L, response.tokenUsage.get("cached"));
        assertEquals(27L, response.tokenUsage.get("input"));
        assertEquals(9L, response.tokenUsage.get("output"));
        var detail = web.get(response.runId);
        assertEquals(response.traceId, detail.traceId);
        assertEquals(response.output, detail.output);
        assertEquals(response.outcomeEvaluation.status, detail.outcomeEvaluation.status);
        assertEquals(response.stageLatenciesMs.totalMs, detail.stageLatenciesMs.totalMs);
        assertEquals(response.tokenUsage, detail.tokenUsage);
        assertEquals(response.costUsd, detail.costUsd);
        assertEquals(response.budgetExhausted, detail.budgetExhausted);
        assertNull(stored.get(response.runId).idempotencyKey);
        assertEquals(response.runId, web.call("agent", request).runId);
        assertReplayByBothTriggers(request, response.runId);
        assertEquals(3L, counters.idempotencyHits());
        assertEquals(1, stored.size());
        assertEquals(3, llm.calls.get());
        request.runtimeVariables = Map.of("run_nonce", "changed");
        var conflict = assertThrows(ConflictException.class, () -> web.call("agent", request));
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.errorCode());
        caller.set("other");
        assertThrows(ForbiddenException.class, () -> web.get(response.runId));
        assertNotEquals(response.runId, web.call("agent", request).runId);
        assertEquals(2, stored.size());
    }

    @Test
    void frozenRubricWithDraftDriftCannotBeOverriddenByTheModel() {
        guide.content = "changed guide";
        definition.outcomeGuard.rubricRef = "team/check:edited.md";
        definition.definitionRevision = 2;
        var view = modules.create(AgentDefinitionService.class).get("agent", OWNER);
        assertTrue(view.unpublishedFields.contains("outcomeGuard"));
        llm.verdict = AgentHarnessAssemblerTest.FAIL;
        var result = web.call("agent", request(null));
        assertEquals(OUTPUT, result.output);
        assertEquals("MAX_ITERATIONS_REACHED", result.outcomeEvaluation.status.name());
        assertEquals(2, result.outcomeEvaluation.iterationsUsed);
        assertEquals(List.of("value"), result.outcomeEvaluation.failedCriteria);
        assertEquals(1L, counters.verdicts().get("MAX_ITERATIONS_REACHED"));
        assertTrue(llm.judgePrompt.get().contains(FROZEN));
        assertFalse(llm.judgePrompt.get().contains("changed guide"));
        llm.verdict = "broken";
        var failed = web.call("agent", request(null));
        assertEquals("GRADER_ERROR", failed.outcomeEvaluation.status.name());
        assertEquals("GRADER_ERROR", web.get(failed.runId).outcomeEvaluation.status.name());
    }

    @Test
    void timeoutPollingAdmissionRollbackAndCancellationUseTheSameCommittedRun() throws Exception {
        var limits = new RuntimeLimits();
        limits.maxConcurrentRunsPerPod = 1;
        limits.runQueueCapacity = 1;
        runner.admission.limitsSupplier = () -> limits;
        llm.release = new CountDownLatch(1);
        var request = request("first");
        request.waitTimeoutSeconds = 1;
        var timedOut = web.call("agent", request);
        assertEquals("RUNNING", timedOut.status.name());
        var pending = new TriggerRunRequest();
        pending.input = INPUT;
        pending.idempotencyKey = "queued";
        var queued = web.trigger("agent", pending);
        assertEquals(1, runner.queuedRunCount());
        var retry = request("retry");
        assertThrows(CapacityExceededException.class, () -> web.call("agent", retry));
        assertTrue(runner.idempotency.store.find(OWNER, "agent", "retry").isEmpty());
        var waiter = runner.completions.future(queued.runId);
        assertNotNull(waiter);
        web.cancel(queued.runId);
        waiter.get(1, TimeUnit.SECONDS);
        assertEquals("CANCELLED", web.get(queued.runId).status.name());
        // cancel() completes the signal: the waiting worker gives the queue slot back on its next poll, not synchronously
        long released = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (runner.queuedRunCount() > 0 && System.nanoTime() < released) Thread.sleep(1);
        assertEquals(0, runner.queuedRunCount());
        llm.release.countDown();
        var terminal = web.call("agent", request("first"));
        assertEquals(timedOut.runId, terminal.runId);
        assertEquals("COMPLETED", web.get(terminal.runId).status.name());
        assertEquals("COMPLETED", web.call("agent", retry).status.name());
    }

    @Test
    void remoteCancellationOfAQueuedRunWakesTheSubmittingPodBeforeDequeue() throws Exception {
        var owner = new ConcurrentHashMap<String, String>();
        var other = remoteCanceller(owner);
        var limits = new RuntimeLimits();
        limits.maxConcurrentRunsPerPod = 1;
        runner.admission.limitsSupplier = () -> limits;
        llm.release = new CountDownLatch(1);
        llm.entered = new CountDownLatch(1);
        var trigger = new TriggerRunRequest();
        trigger.input = INPUT;
        var running = web.trigger("agent", trigger);
        assertTrue(llm.entered.await(5, TimeUnit.SECONDS));
        var queued = web.trigger("agent", trigger);
        assertEquals(1, runner.queuedRunCount());
        var signal = runner.completions.future(queued.runId);
        assertNotNull(signal);
        assertNull(other.completions.future(queued.runId));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var waiting = pool.submit(() -> service.awaitRun(queued.runId, 2));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (signal.getNumberOfDependents() == 0 && System.nanoTime() < deadline) Thread.sleep(1);
            assertTrue(signal.getNumberOfDependents() > 0);
            other.cancel(queued.runId);
            assertEquals("CANCELLED", waiting.get(500, TimeUnit.MILLISECONDS).status.name());
            assertTrue(signal.isDone());
            assertFalse(owner.containsKey(queued.runId));
            long released = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (runner.queuedRunCount() > 0 && System.nanoTime() < released) Thread.sleep(1);
            assertEquals(0, runner.queuedRunCount());
            var executing = runner.completions.future(running.runId);
            assertNotNull(executing);
            other.cancel(running.runId);
            assertEquals("CANCELLED", web.get(running.runId).status.name());
            assertTrue(executing.isDone());
            assertFalse(owner.containsKey(running.runId));
            assertEquals(1L, llm.release.getCount());
        } finally {
            llm.release.countDown();
        }
    }

    private AgentRunCanceller remoteCanceller(Map<String, String> owner) {
        var local = mock(SessionOwnershipRegistry.class);
        when(local.claimOrRenew(anyString())).thenAnswer(call -> {
            owner.put(call.getArgument(0), "pod-a");
            return Boolean.TRUE;
        });
        doAnswer(call -> owner.remove(call.<String>getArgument(0))).when(local).release(anyString());
        runner.ownershipRegistry = local;
        runner.runCanceller.ownershipRegistry = local;
        var other = new AgentRunCanceller();
        other.agentRunStore = runs;
        other.lifecycleTransitions = runner.lifecycleTransitions;
        other.ownershipRegistry = mock(SessionOwnershipRegistry.class);
        when(other.ownershipRegistry.getOwner(anyString())).thenAnswer(call -> owner.get(call.<String>getArgument(0)));
        when(other.ownershipRegistry.getHostname()).thenReturn("pod-b");
        other.rpcClient = mock(RpcClient.class);
        when(other.rpcClient.newRequestId()).thenReturn("rpc");
        when(other.rpcClient.callToPod(eq("pod-a"), any(SessionCommand.class), eq(Map.class), any(Duration.class)))
            .thenAnswer(call -> Map.of("cancelled", runner.runCanceller.cancelLocal(call.<SessionCommand>getArgument(1).sessionId())));
        return other;
    }

    @Test
    void twentyCallsAreActiveTogetherAndUseVirtualThreads() throws Exception {
        llm.entered = new CountDownLatch(20);
        llm.release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = IntStream.range(0, 20).mapToObj(i -> pool.submit(() -> web.call("agent", request("batch-" + i)))).toList();
            assertBatchActive();
            for (var result : results) assertEquals("COMPLETED", result.get(10, TimeUnit.SECONDS).status.name());
            assertEquals(20, stored.size());
        }
    }

    private void assertBatchActive() throws InterruptedException {
        try {
            assertTrue(llm.entered.await(8, TimeUnit.SECONDS));
            assertEquals(20, runner.activeRunCount());
            assertEquals(20, llm.virtual.get());
            assertEquals(0, runner.queuedRunCount());
        } finally {
            llm.release.countDown();
        }
    }

    @Test
    void markdownOnlyRequiresNoSandboxOrWarning() {
        assertEquals(LogLevel.INFO, skillLevel());
        guide.path = "scripts/verify";
        assertEquals(LogLevel.WARN, skillLevel());
    }

    @Test
    void localCompletionP95StaysWithinFifteenMilliseconds() throws Exception {
        var times = new long[41];
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < times.length; i++) {
                String id = "wake-" + i;
                var signal = runner.completions.register(id);
                var active = new AgentRun();
                active.status = RunStatus.RUNNING;
                stored.put(id, active);
                var awaiting = pool.submit(() -> service.awaitRun(id, 2));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                while (signal.getNumberOfDependents() == 0 && System.nanoTime() < deadline) Thread.sleep(1);
                assertTrue(signal.getNumberOfDependents() > 0);
                var completed = new AgentRun();
                completed.status = RunStatus.COMPLETED;
                stored.put(id, completed);
                long start = System.nanoTime();
                runner.completions.complete(id);
                var result = awaiting.get(1, TimeUnit.SECONDS);
                times[i] = System.nanoTime() - start;
                assertEquals("COMPLETED", result.status.name());
            }
        }
        Arrays.sort(times, 1, times.length);
        assertTrue(times[38] <= TimeUnit.MILLISECONDS.toNanos(15), () -> "P95 ns = " + times[38]);
    }

    private LogLevel skillLevel() {
        return logs.run("skill", "skill", log -> {
            var result = skillTool.execute("{\"name\":\"team/check\"}", ExecutionContext.empty());
            assertTrue(result.isCompleted());
            assertTrue(result.getResult().contains("guide text"));
            return log.result;
        });
    }

    private void assertReplayByBothTriggers(AgentCallRequest request, String id) {
        var trigger = new TriggerRunRequest();
        trigger.input = request.input;
        trigger.idempotencyKey = request.idempotencyKey;
        trigger.runtimeVariables = request.runtimeVariables;
        assertEquals(id, web.trigger("agent", trigger).runId);
        var named = new TriggerRunByNameRequest();
        named.name = definition.name;
        named.input = request.input;
        named.runtimeVariables = request.runtimeVariables;
        named.idempotencyKey = request.idempotencyKey;
        assertEquals(id, web.triggerByName(named).runId);
    }

    private void prepareServices() {
        modules.bind(UserStore.class, null, mock(UserStore.class));
        modules.bind(TraceStore.class, null, mock(TraceStore.class));
        modules.bind(RoleRegistry.class, null, new RoleRegistry());
        modules.bind(AgentDefinitionStore.class, null, definitions);
        modules.bind(SystemPromptService.class, null, new SystemPromptService());
        modules.bind(AgentPublishService.class, null, new AgentPublishService());
        modules.bind(PublishQualityGate.class, null, mock(PublishQualityGate.class));
        modules.bind(PersonalAssistantService.class, null, new PersonalAssistantService());
        service.personalAssistantService = new PersonalAssistantService();
        service.agentDefinitionStore = definitions;
        service.permissionService = modules.create(PermissionService.class);
        service.apiUserQuotaService = modules.create(ApiUserQuotaService.class);
        service.agentRunner = runner;
        service.agentRunStore = runs;
        service.completions = runner.completions;
        modules.bind(PermissionService.class, null, service.permissionService);
        modules.bind(AgentRunService.class, null, service);
        modules.bind(AgentNameResolutionService.class, null, modules.create(AgentNameResolutionService.class));
        var auth = mock(WebContext.class);
        when(auth.get(AuthContext.USER_ID_KEY)).thenAnswer(invocation -> caller.get());
        modules.bind(WebContext.class, null, auth);
        web = modules.create(AgentRunWebServiceImpl.class);
    }

    private void publish() {
        var store = mock(SkillStore.class);
        modules.bind(SkillStore.class, null, store);
        modules.bind(SkillPublishService.class, null, new SkillPublishService());
        modules.bind(SkillBlobStore.class, null, mock(SkillBlobStore.class));
        var skills = modules.create(SkillService.class);
        modules.bind(SkillService.class, null, skills);
        skill.id = "skill";
        skill.namespace = "team";
        skill.name = "check";
        skill.qualifiedName = "team/check";
        skill.content = "guide text";
        skill.tier = SkillTier.DOMAIN;
        guide.path = "guide.md";
        guide.content = FROZEN;
        skill.resources = List.of(guide);
        when(store.get("skill")).thenReturn(Optional.of(skill));
        when(store.findByQualifiedNameOrAlias("team/check")).thenReturn(Optional.of(skill));
        var registry = mock(SkillRegistry.class);
        when(registry.find("team/check")).thenReturn(skills.toMetadata(skill));
        skillTool = ServerSkillTool.builder().skillService(skills).registry(registry).archiveBuilder(mock(SkillArchiveBuilder.class)).build();
        definition.outcomeGuard = definition.publishedConfig.outcomeGuard;
        definition.responseSchema = definition.publishedConfig.responseSchema;
        definition.responseSchemaStrict = Boolean.TRUE;
        definition.model = "main";
        definition.enableMemory = Boolean.FALSE;
        definition.definitionRevision = 1;
        definition.qualityReceipt = new AgentQualityReceipt();
        definition.qualityReceipt.definitionRevision = 1;
        var candidate = modules.create(PublishCandidateBuilder.class).build(definition);
        definition.publishedConfig = candidate.config();
        assertEquals(FROZEN, definition.publishedConfig.outcomeGuard.resolvedRubricSnapshot);
    }

    private void prepareStores() {
        when(definitions.get("agent")).thenReturn(Optional.of(definition));
        when(definitions.findByCanonicalNameKey("example", DefinitionType.AGENT)).thenReturn(List.of(definition));
        doAnswer(invocation -> {
            AgentRun value = invocation.getArgument(0);
            stored.put(value.id, copy(value));
            return null;
        }).when(runs).insert(any());
        when(runs.get(anyString())).thenAnswer(invocation -> Optional.ofNullable(stored.get(invocation.<String>getArgument(0))));
        when(runs.markRunningIfPending(anyString(), any())).thenAnswer(invocation ->
            transition(invocation.getArgument(0), RunStatus.RUNNING, null));
        when(runs.cancelIfUnfinished(anyString(), any())).thenAnswer(invocation ->
            transition(invocation.getArgument(0), RunStatus.CANCELLED, null));
        when(runs.replaceIfUnfinished(any())).thenAnswer(invocation -> {
            AgentRun value = invocation.getArgument(0);
            return transition(value.id, value.status, value);
        });
        when(runs.rejectIfPending(any())).thenAnswer(invocation -> {
            AgentRun value = invocation.getArgument(0);
            return transition(value.id, value.status, value);
        });
    }

    private boolean transition(String id, RunStatus status, AgentRun update) {
        var previous = stored.get(id);
        if (previous == null || previous.status != RunStatus.PENDING && previous.status != RunStatus.RUNNING) return false;
        var next = update == null ? copy(previous) : copy(update);
        next.status = status;
        return stored.replace(id, previous, next);
    }

    private static final class Lookup extends ToolCall {
        private final AtomicReference<String> observed;

        Lookup(AtomicReference<String> observed) {
            super("lookup", "Lookup", List.of(ToolCallParameter.builder().name("run_nonce").required(Boolean.TRUE).build()));
            this.observed = observed;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            observed.set(getStringValue(parseArguments(arguments), "run_nonce"));
            return ToolCallResult.completed("evidence");
        }
    }

    private static final class Transport extends LiteLLMProvider {
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger judgeCached = new AtomicInteger();
        private final AtomicInteger virtual = new AtomicInteger();
        private final AtomicReference<String> observed = new AtomicReference<>();
        private final AtomicReference<String> judgePrompt = new AtomicReference<>();
        private volatile CountDownLatch release = new CountDownLatch(0);
        private volatile CountDownLatch entered = new CountDownLatch(0);
        private String verdict = AgentHarnessAssemblerTest.PASS;
        private boolean useTool;

        Transport() {
            super(new LLMProviderConfig("main", 0.0, null), "https://unit.invalid", "test");
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            calls.incrementAndGet();
            if (Thread.currentThread().isVirtual()) virtual.incrementAndGet();
            if ("judge".equals(request.model)) {
                judgeCached.addAndGet(4);
                judgePrompt.set(request.messages.getFirst().getTextContent());
                assertFalse(request.messages.getLast().getTextContent().contains(SECRET));
                return response(FinishReason.STOP, Message.of(RoleType.ASSISTANT, verdict));
            }
            entered.countDown();
            try {
                if (!release.await(12, TimeUnit.SECONDS)) throw new IllegalStateException("fixture wait timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            if (useTool && request.messages.getLast().role == RoleType.USER) {
                var call = FunctionCall.of("call", "function", "lookup", "{}");
                return response(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "narration", null, null, List.of(call)));
            }
            return response(FinishReason.STOP, Message.of(RoleType.ASSISTANT, OUTPUT));
        }

        private CompletionResponse response(FinishReason reason, Message message) {
            var usage = new Usage(9, 3, 12);
            var details = new Usage.PromptTokensDetails();
            details.cachedTokens = 4;
            usage.setPromptTokensDetails(details);
            return CompletionResponse.of(List.of(Choice.of(reason, message)), usage);
        }
    }
}
