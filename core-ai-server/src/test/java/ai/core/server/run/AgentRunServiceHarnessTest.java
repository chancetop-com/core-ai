package ai.core.server.run;

import ai.core.api.server.run.AgentCallRequest;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.api.server.run.TriggerRunRequest;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.PersonalAssistantStubs;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.OutcomeEvaluationRecord;
import ai.core.server.domain.OutcomeGraderMode;
import ai.core.server.domain.OutcomeGuardStatus;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.StageLatenciesRecord;
import ai.core.server.domain.TokenUsage;
import ai.core.server.domain.TriggerType;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class AgentRunServiceHarnessTest {
    private final AgentDefinition definition = new AgentDefinition();
    private final AgentRunService service = new AgentRunService();

    AgentRunServiceHarnessTest() {
        definition.id = "agent";
        definition.userId = "owner";
        definition.type = DefinitionType.AGENT;
        service.agentRunner = mock(AgentRunner.class);
        service.agentRunStore = mock(AgentRunStore.class);
        service.agentDefinitionStore = mock(AgentDefinitionStore.class);
        when(service.agentDefinitionStore.get("agent")).thenReturn(Optional.of(definition));
        service.personalAssistantService = PersonalAssistantStubs.passThrough();
        service.permissionService = mock(PermissionService.class);
        service.apiUserQuotaService = mock(ApiUserQuotaService.class);
        service.llmCallExecutor = mock(LLMCallExecutor.class);
    }

    @Test
    void callAndTriggerForwardVariablesAndAttachmentsAndMapTheSameMetricsAsPolling() {
        var request = new AgentCallRequest();
        request.input = "task";
        request.runtimeVariables = Map.of("key", "value");
        request.attachments = List.of(new LLMCallRequest.Attachment());
        request.waitTimeoutSeconds = Integer.MAX_VALUE;
        when(service.agentRunner.runAs(definition, "task", TriggerType.MANUAL, "owner", request.runtimeVariables, request.attachments)).thenReturn("run");
        var run = completed();
        when(service.agentRunStore.get("run")).thenReturn(Optional.of(run));
        var response = service.call("agent", request, "owner");
        var detail = service.get("run", "owner");
        assertEquals("trace", response.traceId);
        assertEquals("SATISFIED", response.outcomeEvaluation.status.name());
        assertEquals("LLM_ONLY", response.outcomeEvaluation.graderMode.name());
        assertEquals(13L, response.tokenUsage.get("cached"));
        assertEquals(5L, response.stageLatenciesMs.llmMs);
        assertEquals(0.2, response.costUsd);
        assertTrue(response.budgetExhausted);
        assertEquals(response.outcomeEvaluation.status, detail.outcomeEvaluation.status);
        assertEquals(response.stageLatenciesMs.llmMs, detail.stageLatenciesMs.llmMs);
        assertEquals(response.costUsd, detail.costUsd);
        assertEquals(response.budgetExhausted, detail.budgetExhausted);
        assertEquals(response.tokenUsage, detail.tokenUsage);
        var trigger = new TriggerRunRequest();
        trigger.input = request.input;
        trigger.runtimeVariables = request.runtimeVariables;
        trigger.attachments = request.attachments;
        assertEquals("run", service.trigger("agent", trigger, "owner").runId);
    }

    @Test
    void validationPrecedesAnyChargeableCall() {
        var request = new AgentCallRequest();
        request.input = "task";
        request.waitTimeoutSeconds = 0;
        assertThrows(BadRequestException.class, () -> service.call("agent", request, "owner"));
        request.waitTimeoutSeconds = 1;
        definition.type = DefinitionType.LLM_CALL;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = new AgentPublishedConfig();
        request.idempotencyKey = "key";
        assertThrows(BadRequestException.class, () -> service.call("agent", request, "owner"));
        request.idempotencyKey = null;
        request.runtimeVariables = Map.of("v", "v".repeat(16384));
        assertThrows(BadRequestException.class, () -> service.call("agent", request, "owner"));
        verifyNoInteractions(service.agentRunner, service.llmCallExecutor);
    }

    @Test
    void localCompletionWakesAllWaitersWithoutThePollingDelay() throws Exception {
        var store = new AtomicReference<>(completed());
        var waiting = new CountDownLatch(2);
        when(service.agentRunStore.get("run")).thenAnswer(invocation -> {
            var run = store.get();
            if (run.status == RunStatus.RUNNING) waiting.countDown();
            return Optional.of(run);
        });
        service.callPollIntervalMillis = 30_000;
        assertEquals("COMPLETED", service.awaitRun("run", 0).status.name());
        var pending = completed();
        pending.status = RunStatus.RUNNING;
        store.set(pending);
        service.completions.register("run");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> service.awaitRun("run", 10));
            var second = pool.submit(() -> service.awaitRun("run", 10));
            assertTrue(waiting.await(3, TimeUnit.SECONDS));
            store.set(completed());
            long start = System.nanoTime();
            service.completions.complete("run");
            assertEquals("COMPLETED", first.get(1, TimeUnit.SECONDS).status.name());
            assertEquals("COMPLETED", second.get(1, TimeUnit.SECONDS).status.name());
            long elapsed = System.nanoTime() - start;
            assertTrue(elapsed <= TimeUnit.MILLISECONDS.toNanos(15), "completion latency in ns: " + elapsed);
        }
    }

    @Test
    void crossPodFallbackRechecksStorageAndTimeoutDoesNotCancel() {
        var pending = completed();
        pending.status = RunStatus.RUNNING;
        service.callPollIntervalMillis = 1;
        when(service.agentRunStore.get("run")).thenReturn(Optional.of(pending)).thenReturn(Optional.of(pending)).thenReturn(Optional.of(completed()));
        assertEquals("RUNNING", service.awaitRun("run", 0).status.name());
        assertEquals("COMPLETED", service.awaitRun("run", 1).status.name());
        verifyNoInteractions(service.agentRunner);
    }

    private AgentRun completed() {
        var run = new AgentRun();
        run.id = "run";
        run.agentId = "agent";
        run.userId = "owner";
        run.triggeredBy = TriggerType.MANUAL;
        run.status = RunStatus.COMPLETED;
        run.traceId = "trace";
        run.outcomeEvaluation = new OutcomeEvaluationRecord();
        run.outcomeEvaluation.status = OutcomeGuardStatus.SATISFIED;
        run.outcomeEvaluation.graderMode = OutcomeGraderMode.LLM_ONLY;
        run.stageLatenciesMs = new StageLatenciesRecord();
        run.stageLatenciesMs.llmMs = 5L;
        run.tokenUsage = new TokenUsage();
        run.tokenUsage.cached = 13L;
        run.costUsd = 0.2;
        run.budgetExhausted = Boolean.TRUE;
        return run;
    }
}
