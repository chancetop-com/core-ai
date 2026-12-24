package ai.core.server.run;

import ai.core.api.server.run.AgentCallRequest;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.api.server.run.ListRunsRequest;
import ai.core.api.server.run.TriggerRunRequest;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.PersonalAssistantStubs;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.skill.SkillService;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.domain.Trace;
import ai.core.telemetry.TelemetryConfig;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentRunServiceTest {
    private static final List<LLMCallRequest.Attachment> NO_ATTACHMENTS = null;

    private static List<LLMCallRequest.Attachment> noAttachments() {
        return isNull();
    }

    @Test
    void triggerThreadsAuthenticatedCallerIntoAgentRunner() {
        var definition = definition();
        var runner = mock(AgentRunner.class);
        when(runner.runAs(definition, "hello", TriggerType.MANUAL, "agent-owner", NO_ATTACHMENTS)).thenReturn("run-1");
        var service = service(definition, runner, null);
        var request = new TriggerRunRequest();
        request.input = "hello";

        var response = service.trigger(definition.id, request, "agent-owner");

        assertEquals("run-1", response.runId);
        assertEquals("PENDING", response.status.name());
        verify(runner).runAs(definition, "hello", TriggerType.MANUAL, "agent-owner", NO_ATTACHMENTS);
    }

    @Test
    void triggerPassesAttachmentsToAgentRunner() {
        var definition = definition();
        var runner = mock(AgentRunner.class);
        var attachments = List.of(attachment());
        when(runner.runAs(definition, "look", TriggerType.MANUAL, "agent-owner", attachments)).thenReturn("run-1");
        var service = service(definition, runner, null);
        var request = new TriggerRunRequest();
        request.input = "look";
        request.attachments = attachments;

        service.trigger(definition.id, request, "agent-owner");

        verify(runner).runAs(definition, "look", TriggerType.MANUAL, "agent-owner", attachments);
    }

    @Test
    void synchronousCallThreadsAuthenticatedCallerIntoAgentRunner() {
        var definition = definition();
        var runner = mock(AgentRunner.class);
        when(runner.runAs(definition, "hello", TriggerType.MANUAL, "agent-owner", NO_ATTACHMENTS)).thenReturn("run-1");
        AgentRunStore runStore = mock(AgentRunStore.class);
        when(runStore.get("run-1")).thenReturn(Optional.of(run("run-1", RunStatus.COMPLETED, "done", null)));
        var service = service(definition, runner, runStore);
        var request = new AgentCallRequest();
        request.input = "hello";

        var response = service.call(definition.id, request, "agent-owner");

        assertEquals("done", response.output);
        assertEquals("COMPLETED", response.status.name());
        verify(runner).runAs(definition, "hello", TriggerType.MANUAL, "agent-owner", NO_ATTACHMENTS);
    }

    @Test
    void synchronousCallPassesAttachmentsToAgentRunner() {
        var definition = definition();
        var runner = mock(AgentRunner.class);
        var attachments = List.of(attachment());
        when(runner.runAs(definition, "look", TriggerType.MANUAL, "agent-owner", attachments)).thenReturn("run-1");
        AgentRunStore runStore = mock(AgentRunStore.class);
        when(runStore.get("run-1")).thenReturn(Optional.of(run("run-1", RunStatus.COMPLETED, "done", null)));
        var service = service(definition, runner, runStore);
        var request = new AgentCallRequest();
        request.input = "look";
        request.attachments = attachments;

        service.call(definition.id, request, "agent-owner");

        verify(runner).runAs(definition, "look", TriggerType.MANUAL, "agent-owner", attachments);
    }

    @Test
    void synchronousCallReportsFailureInStatusAndErrorInsteadOfOutput() {
        var definition = definition();
        var runner = mock(AgentRunner.class);
        when(runner.runAs(definition, "hello", TriggerType.MANUAL, "agent-owner", NO_ATTACHMENTS)).thenReturn("run-1");
        AgentRunStore runStore = mock(AgentRunStore.class);
        when(runStore.get("run-1")).thenReturn(Optional.of(run("run-1", RunStatus.FAILED, null, "rate limit exceeded")));
        var service = service(definition, runner, runStore);
        var request = new AgentCallRequest();
        request.input = "hello";

        var response = service.call(definition.id, request, "agent-owner");

        assertEquals("FAILED", response.status.name());
        assertNull(response.output);
        assertEquals("rate limit exceeded", response.error);
        assertEquals("run-1", response.runId);
    }

    @Test
    void synchronousCallReturnsUnfinishedRunWhenTheWaitRunsOut() {
        var definition = definition();
        definition.timeoutSeconds = 0;
        var runner = mock(AgentRunner.class);
        when(runner.runAs(definition, "hello", TriggerType.MANUAL, "agent-owner", NO_ATTACHMENTS)).thenReturn("run-1");
        AgentRunStore runStore = mock(AgentRunStore.class);
        when(runStore.get("run-1")).thenReturn(Optional.of(run("run-1", RunStatus.RUNNING, null, null)));
        var service = service(definition, runner, runStore);
        service.callWaitGraceSeconds = 0;
        service.callPollIntervalMillis = 1;
        var request = new AgentCallRequest();
        request.input = "hello";

        var response = service.call(definition.id, request, "agent-owner");

        assertEquals("RUNNING", response.status.name());
        assertEquals("run-1", response.runId);
        assertNull(response.output);
    }

    @Test
    void getMapsRejectedRunInsteadOfFailing() {
        var definition = definition();
        AgentRunStore runStore = mock(AgentRunStore.class);
        var rejected = run("run-1", RunStatus.REJECTED, null, "rejected by runtime admission: run_queue");
        when(runStore.get("run-1")).thenReturn(Optional.of(rejected));
        var service = service(definition, mock(AgentRunner.class), runStore);

        var view = service.get("run-1", "agent-owner");

        assertEquals("REJECTED", view.status.name());
    }

    @Test
    void getMissingRunIsNotFound() {
        var service = service(definition(), mock(AgentRunner.class), null);

        assertThrows(NotFoundException.class, () -> service.get("missing", "agent-owner"));
    }

    @Test
    void cancelMissingRunIsNotFound() {
        var runner = mock(AgentRunner.class);
        var service = service(definition(), runner, null);

        assertThrows(NotFoundException.class, () -> service.cancel("missing", "agent-owner"));
        verifyNoInteractions(runner);
    }

    @Test
    void listByAgentRejectsUnknownStatus() {
        var service = service(definition(), mock(AgentRunner.class), null);
        var request = new ListRunsRequest();
        request.status = "DONE";

        assertThrows(BadRequestException.class, () -> service.listByAgent("agent-1", request, "agent-owner"));
    }

    @Test
    void apiUserCannotReadOrCancelAnotherUsersRun() {
        var definition = definition();
        var runner = mock(AgentRunner.class);
        AgentRunStore runStore = mock(AgentRunStore.class);
        var otherRun = run("run-b", RunStatus.RUNNING, null, null);
        otherRun.userId = "api-biz-b";
        when(runStore.get("run-b")).thenReturn(Optional.of(otherRun));
        var service = service(definition, runner, runStore);
        when(service.permissionService.isApiUser("api-biz-a")).thenReturn(Boolean.TRUE);
        when(service.permissionService.has("api-biz-a", PermissionCodes.AGENT_MANAGE)).thenReturn(Boolean.TRUE);

        assertThrows(ForbiddenException.class, () -> service.get("run-b", "api-biz-a"));
        assertThrows(ForbiddenException.class, () -> service.cancel("run-b", "api-biz-a"));
        verifyNoInteractions(runner);
    }

    @Test
    void apiManagerCanReadAndCancelOwnSubUsersRunWithoutErrorStack() {
        var definition = definition();
        var runner = mock(AgentRunner.class);
        AgentRunStore runStore = mock(AgentRunStore.class);
        var subRun = run("run-sub", RunStatus.FAILED, null, "upstream error");
        subRun.userId = "api-sub-a";
        subRun.errorStack = "java.lang.IllegalStateException: secret stack";
        when(runStore.get("run-sub")).thenReturn(Optional.of(subRun));
        var service = service(definition, runner, runStore);
        when(service.permissionService.isApiUser("api-mgr-a")).thenReturn(Boolean.TRUE);
        when(service.permissionService.ownsApiUser("api-mgr-a", "api-sub-a")).thenReturn(Boolean.TRUE);

        var view = service.get("run-sub", "api-mgr-a");
        service.cancel("run-sub", "api-mgr-a");

        assertEquals("run-sub", view.id);
        assertNull(view.errorStack);
        verify(runner).cancel("run-sub");
    }

    @Test
    void apiUserListByAgentIsScopedToCallerAndOmitsErrorStack() {
        var definition = definition();
        AgentRunStore runStore = mock(AgentRunStore.class);
        var ownRun = run("run-own", RunStatus.FAILED, null, "boom");
        ownRun.userId = "api-biz-a";
        ownRun.errorStack = "java.lang.RuntimeException: internal";
        when(runStore.find(any(AgentRunQuery.class))).thenReturn(List.of(ownRun));
        when(runStore.count(any(AgentRunQuery.class))).thenReturn(1L);
        var service = service(definition, mock(AgentRunner.class), runStore);
        when(service.permissionService.isApiUser("api-biz-a")).thenReturn(Boolean.TRUE);
        when(service.permissionService.has("api-biz-a", PermissionCodes.AGENT_MANAGE)).thenReturn(Boolean.TRUE);

        var response = service.listByAgent("agent-1", new ListRunsRequest(), "api-biz-a");

        var queryCaptor = ArgumentCaptor.forClass(AgentRunQuery.class);
        verify(runStore).find(queryCaptor.capture());
        assertEquals("api-biz-a", queryCaptor.getValue().userId);
        verify(service.permissionService).check("api-biz-a", PermissionService.RESOURCE_TYPE_AGENT, "agent-1");
        assertEquals(1, response.runs.size());
        assertNull(response.runs.getFirst().errorStack);
    }

    @Test
    void internalAgentManagerCanReadAnotherUsersRunWithErrorStack() {
        var definition = definition();
        AgentRunStore runStore = mock(AgentRunStore.class);
        var otherRun = run("run-other", RunStatus.FAILED, null, "boom");
        otherRun.userId = "api-biz-b";
        otherRun.errorStack = "java.lang.RuntimeException: trace";
        when(runStore.get("run-other")).thenReturn(Optional.of(otherRun));
        var service = service(definition, mock(AgentRunner.class), runStore);
        when(service.permissionService.hasInternalPermission("admin-1", PermissionCodes.AGENT_MANAGE))
            .thenReturn(Boolean.TRUE);

        var view = service.get("run-other", "admin-1");

        assertEquals("java.lang.RuntimeException: trace", view.errorStack);
    }

    @Test
    void triggerRejectsAnotherUsersDraftAgent() {
        var definition = definition();
        var runner = mock(AgentRunner.class);
        var service = service(definition, runner, null);

        var error = assertThrows(IllegalArgumentException.class,
            () -> service.trigger(definition.id, new TriggerRunRequest(), "caller-1"));

        assertEquals("agent is unavailable", error.getMessage());
        verifyNoInteractions(runner);
    }

    @Test
    void triggerRejectsMissingSkillInOwnersEditableDraft() {
        var definition = definition();
        definition.skillIds = List.of("missing-skill");
        var runner = mock(AgentRunner.class);
        var service = service(definition, runner, null);
        when(service.skillService.resolveAccessibleSkills(List.of("missing-skill"), "agent-owner"))
                .thenThrow(new ForbiddenException("skill is unavailable"));

        var error = assertThrows(ForbiddenException.class,
                () -> service.trigger(definition.id, new TriggerRunRequest(), "agent-owner"));

        assertEquals("skill is unavailable", error.getMessage());
        verifyNoInteractions(runner);
    }

    @Test
    void synchronousCallRejectsAnotherUsersDraftLlmCall() {
        var definition = definition();
        definition.type = DefinitionType.LLM_CALL;
        var runner = mock(AgentRunner.class);
        var service = service(definition, runner, null);

        var error = assertThrows(IllegalArgumentException.class,
            () -> service.call(definition.id, new AgentCallRequest(), "caller-1"));

        assertEquals("agent is unavailable", error.getMessage());
        verifyNoInteractions(runner);
    }

    @Test
    void triggerRunsAnotherUsersPublishedAgentFromDetachedSnapshot() {
        var definition = definition();
        definition.status = AgentStatus.PUBLISHED;
        definition.model = "editable-model";
        definition.inputTemplate = "editable-secret-input";
        definition.skillIds = List.of("editable-private-skill");
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.model = "published-model";
        definition.publishedConfig.inputTemplate = "published-input";
        definition.publishedConfig.skillIds = List.of("frozen-published-skill");
        definition.publishedConfig.skillValidationVersion = 1;
        definition.publishedConfig.sandboxConfig = new AgentSandboxConfig();
        definition.publishedConfig.sandboxConfig.enabled = Boolean.TRUE;
        var runner = mock(AgentRunner.class);
        when(runner.runAs(any(AgentDefinition.class), eq("published-input"), eq(TriggerType.MANUAL), eq("caller-1"), noAttachments()))
            .thenReturn("run-1");
        var service = service(definition, runner, null);
        var request = new TriggerRunRequest();

        service.trigger(definition.id, request, "caller-1");

        var definitionCaptor = ArgumentCaptor.forClass(AgentDefinition.class);
        verify(runner).runAs(
            definitionCaptor.capture(), eq("published-input"), eq(TriggerType.MANUAL), eq("caller-1"), noAttachments());
        AgentDefinition executable = definitionCaptor.getValue();
        assertNotSame(definition, executable);
        assertNotSame(definition.publishedConfig, executable.publishedConfig);
        assertEquals("caller-1", executable.userId);
        assertEquals("published-model", executable.publishedConfig.model);
        assertNull(executable.model);
        assertNotSame(definition.publishedConfig.sandboxConfig, executable.sandboxConfig);
        assertEquals(Boolean.TRUE, executable.sandboxConfig.enabled);
        verify(service.skillService, never()).resolveAccessibleSkills(any(), eq("caller-1"));
    }

    @Test
    void triggerRejectsLegacyPublishedSkillsWithoutValidationProvenance() {
        var definition = definition();
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.skillIds = List.of("historical-skill");
        var runner = mock(AgentRunner.class);
        var service = service(definition, runner, null);

        var error = assertThrows(IllegalArgumentException.class,
            () -> service.trigger(definition.id, new TriggerRunRequest(), "viewer"));

        assertEquals("agent is unavailable", error.getMessage());
        verifyNoInteractions(runner);
        verifyNoInteractions(service.skillService);
    }

    @Test
    void llmCallRejectsLegacyPublishedMutableSystemPromptReference() {
        var definition = definition();
        definition.type = DefinitionType.LLM_CALL;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.systemPromptId = "legacy-live-prompt";
        var runner = mock(AgentRunner.class);
        var service = service(definition, runner, null);
        service.llmCallExecutor = mock(LLMCallExecutor.class);

        var error = assertThrows(IllegalArgumentException.class,
            () -> service.llmCall(definition.id, new LLMCallRequest(), "caller-1"));

        assertEquals("LLM call tool is unavailable", error.getMessage());
        verifyNoInteractions(service.llmCallExecutor);
    }

    @Test
    void llmCallMetersTokenUsageAgainstTheCaller() {
        var definition = definition();
        definition.type = DefinitionType.LLM_CALL;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = new AgentPublishedConfig();
        var runner = mock(AgentRunner.class);
        var service = service(definition, runner, null);
        service.llmCallExecutor = mock(LLMCallExecutor.class);
        var result = new LLMCallExecutor.Result("output", 120, 30);
        when(service.llmCallExecutor.execute(any(AgentDefinition.class), eq("hello"), any()))
                .thenReturn(result);
        var request = new LLMCallRequest();
        request.input = "hello";

        service.llmCall(definition.id, request, "caller-1");

        verify(service.apiUserQuotaService).recordUsage("caller-1", 120L, 30L);
    }

    @Test
    void synchronousLlmCallMetersTokenUsageAgainstTheCaller() {
        var definition = definition();
        definition.type = DefinitionType.LLM_CALL;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = new AgentPublishedConfig();
        var runner = mock(AgentRunner.class);
        var service = service(definition, runner, null);
        service.llmCallExecutor = mock(LLMCallExecutor.class);
        var result = new LLMCallExecutor.Result("output", 200, 50);
        var attachments = List.of(attachment());
        when(service.llmCallExecutor.execute(any(AgentDefinition.class), eq("hello"), eq(attachments))).thenReturn(result);
        var request = new AgentCallRequest();
        request.input = "hello";
        request.attachments = attachments;

        var response = service.call(definition.id, request, "caller-1");

        assertEquals("COMPLETED", response.status.name());
        assertEquals("output", response.output);
        verify(service.apiUserQuotaService).recordUsage("caller-1", 200L, 50L);
    }

    @Test
    void requireReadableEnforcesExistenceAndAccessControl() {
        var definition = definition();
        var run = run("run-acl", RunStatus.COMPLETED, "ok", null);
        run.userId = "run-owner";
        var runStore = mock(AgentRunStore.class);
        when(runStore.get("run-acl")).thenReturn(Optional.of(run));
        when(runStore.get("missing")).thenReturn(Optional.empty());
        var service = service(definition, mock(AgentRunner.class), runStore);

        assertEquals(run, service.requireReadable("run-acl", "run-owner"));
        assertEquals(run, service.requireReadable("run-acl", "agent-owner"));
        when(service.permissionService.hasInternalPermission("admin", PermissionCodes.AGENT_MANAGE)).thenReturn(Boolean.TRUE);
        assertEquals(run, service.requireReadable("run-acl", "admin"));

        assertThrows(ForbiddenException.class, () -> service.requireReadable("run-acl", "other-user"));
        assertThrows(NotFoundException.class, () -> service.requireReadable("missing", "run-owner"));
    }

    @Test
    void stopByTraceRequiresAdmin() {
        var runner = mock(AgentRunner.class);
        var service = service(definition(), runner, null);
        when(service.permissionService.isAdmin("agent-owner")).thenReturn(Boolean.FALSE);

        assertThrows(ForbiddenException.class, () -> service.stopByTrace("trace-1", "agent-owner"));
        verifyNoInteractions(runner, service.traceStore);
    }

    @Test
    void stopByTraceCancelsTheUnfinishedRunBehindTheTrace() {
        var runner = mock(AgentRunner.class);
        AgentRunStore runStore = mock(AgentRunStore.class);
        var run = run("run-1", RunStatus.RUNNING, null, null);
        run.traceId = "trace-1";
        when(runStore.get("run-1")).thenReturn(Optional.of(run));
        var service = service(definition(), runner, runStore);
        when(service.permissionService.isAdmin("admin")).thenReturn(Boolean.TRUE);
        var trace = new Trace();
        trace.traceId = "trace-1";
        trace.metadata = Map.of("agent_run_id", "run-1");
        when(service.traceStore.findByTraceId("trace-1")).thenReturn(trace);

        service.stopByTrace("trace-1", "admin");

        verify(runner).cancel("run-1");
    }

    @Test
    void stopByTraceLeavesFinishedRunAlone() {
        var runner = mock(AgentRunner.class);
        AgentRunStore runStore = mock(AgentRunStore.class);
        var run = run("run-1", RunStatus.TIMEOUT, null, "execution timed out");
        run.traceId = "trace-1";
        when(runStore.get("run-1")).thenReturn(Optional.of(run));
        var service = service(definition(), runner, runStore);
        when(service.permissionService.isAdmin("admin")).thenReturn(Boolean.TRUE);
        var trace = new Trace();
        trace.traceId = "trace-1";
        trace.sessionId = "run:run-1";
        when(service.traceStore.findByTraceId("trace-1")).thenReturn(trace);

        service.stopByTrace("trace-1", "admin");

        verifyNoInteractions(runner);
    }

    @Test
    void stopByTraceRejectsTraceWithoutAgentRun() {
        var runner = mock(AgentRunner.class);
        var service = service(definition(), runner, null);
        when(service.permissionService.isAdmin("admin")).thenReturn(Boolean.TRUE);
        var trace = new Trace();
        trace.traceId = "trace-1";
        trace.sessionId = "chat-session-1";
        when(service.traceStore.findByTraceId("trace-1")).thenReturn(trace);

        var error = assertThrows(BadRequestException.class, () -> service.stopByTrace("trace-1", "admin"));

        assertEquals("TRACE_NOT_AGENT_RUN", error.errorCode());
        verifyNoInteractions(runner);
    }

    @Test
    void stopByTraceMissingTraceIsNotFound() {
        var runner = mock(AgentRunner.class);
        var service = service(definition(), runner, null);
        when(service.permissionService.isAdmin("admin")).thenReturn(Boolean.TRUE);

        assertThrows(NotFoundException.class, () -> service.stopByTrace("missing", "admin"));
        verifyNoInteractions(runner);
    }

    @Test
    void stopByTraceRejectsRunLinkedToAnotherTrace() {
        var runner = mock(AgentRunner.class);
        AgentRunStore runStore = mock(AgentRunStore.class);
        var run = run("run-1", RunStatus.RUNNING, null, null);
        run.traceId = "trace-2";
        when(runStore.get("run-1")).thenReturn(Optional.of(run));
        var service = service(definition(), runner, runStore);
        when(service.permissionService.isAdmin("admin")).thenReturn(Boolean.TRUE);
        var trace = new Trace();
        trace.traceId = "trace-1";
        trace.metadata = Map.of("agent_run_id", "run-1");
        when(service.traceStore.findByTraceId("trace-1")).thenReturn(trace);

        var error = assertThrows(BadRequestException.class, () -> service.stopByTrace("trace-1", "admin"));

        assertEquals("RUN_TRACE_MISMATCH", error.errorCode());
        verifyNoInteractions(runner);
    }

    private LLMCallRequest.Attachment attachment() {
        var attachment = new LLMCallRequest.Attachment();
        attachment.url = "https://example.com/invoice.png";
        attachment.type = LLMCallRequest.AttachmentType.IMAGE;
        return attachment;
    }

    private AgentRun run(String id, RunStatus status, String output, String error) {
        var run = new AgentRun();
        run.id = id;
        run.agentId = "agent-1";
        run.userId = "agent-owner";
        run.triggeredBy = TriggerType.MANUAL;
        run.status = status;
        run.output = output;
        run.error = error;
        return run;
    }

    private AgentRunService service(AgentDefinition definition, AgentRunner runner,
                                    AgentRunStore runStore) {
        AgentDefinitionStore definitionStore = mock(AgentDefinitionStore.class);
        when(definitionStore.get(definition.id)).thenReturn(Optional.of(definition));
        var service = new AgentRunService();
        service.agentRunner = runner;
        service.agentDefinitionStore = definitionStore;
        service.agentRunStore = runStore != null ? runStore : mock(AgentRunStore.class);
        service.skillService = mock(SkillService.class);
        service.permissionService = mock(PermissionService.class);
        service.apiUserQuotaService = mock(ai.core.server.apiuser.ApiUserQuotaService.class);
        service.personalAssistantService = PersonalAssistantStubs.passThrough();
        service.traceStore = mock(TraceStore.class);
        service.agentRunTracer = new AgentRunTracer();
        service.agentRunTracer.telemetryConfig = TelemetryConfig.builder().build();
        return service;
    }

    private AgentDefinition definition() {
        var definition = new AgentDefinition();
        definition.id = "agent-1";
        definition.userId = "agent-owner";
        definition.type = DefinitionType.AGENT;
        return definition;
    }
}

