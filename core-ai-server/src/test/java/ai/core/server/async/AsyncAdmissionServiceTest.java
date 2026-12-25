package ai.core.server.async;

import ai.core.api.server.async.AsyncAttachmentRef;
import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.AgentNameResolutionService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.ApiUserService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.User;
import ai.core.server.file.FileService;
import ai.core.server.run.AgentRunStore;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AsyncAdmissionService}.
 *
 * @author xander
 */
class AsyncAdmissionServiceTest {
    @Test
    void acceptsPublishedAgentAndPersistsRunAndInvocationAtomically() {
        var harness = harness();
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.empty());
        when(harness.agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(publishedDefinition("agent-1", DefinitionType.AGENT)));
        when(harness.invocationStore.insertIfAbsent(any())).thenReturn(Boolean.TRUE);

        var result = harness.service.submit(command("req-1", AsyncTargetType.AGENT, "agent-1", "hello", null, null));

        assertFalse(result.deduplicated());
        assertEquals(AsyncInvocationStatus.QUEUED, result.invocation().state);
        assertEquals(AsyncNotifyMode.POLL_ONLY, result.invocation().notifyMode);
        assertNotNull(result.invocation().runId);
        assertNotNull(result.invocation().dispatchPayload);
        verify(harness.agentRunStore).insert(any(AgentRun.class));
        verify(harness.invocationStore).insertIfAbsent(any(AsyncInvocation.class));
    }

    @Test
    void deduplicatesIdenticalRequestBeforeQuotaOrKafkaCheck() {
        var harness = harness();
        var hash = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello", null, null, AsyncNotifyMode.KAFKA, null));
        var existing = new AsyncInvocation();
        existing.id = "inv-1";
        existing.requestId = "req-1";
        existing.requestHash = hash;
        existing.runId = "run-1";
        existing.state = AsyncInvocationStatus.QUEUED;
        existing.notifyMode = AsyncNotifyMode.KAFKA;
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.of(existing));

        var result = harness.service.submit(command("req-1", AsyncTargetType.AGENT, "agent-1", "hello", null, AsyncNotifyMode.KAFKA));

        assertTrue(result.deduplicated());
        assertEquals("run-1", result.invocation().runId);
        verifyNoInteractions(harness.quotaService, harness.permissionService, harness.agentRunStore);
    }

    @Test
    void throwsConflictWhenSameRequestIdCarriesDifferentPayload() {
        var harness = harness();
        var existing = new AsyncInvocation();
        existing.id = "inv-1";
        existing.requestId = "req-1";
        existing.requestHash = "different-hash";
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.of(existing));

        var error = assertThrows(ConflictException.class,
                () -> harness.service.submit(command("req-1", AsyncTargetType.AGENT, "agent-1", "changed", null, null)));

        assertEquals(AsyncErrorCodes.IDEMPOTENCY_CONFLICT, error.errorCode());
        verifyNoInteractions(harness.agentRunStore);
    }

    @Test
    void rejectsExplicitKafkaNotifyModeWhenGlobalKafkaDisabled() {
        var harness = harness();
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.empty());

        var error = assertThrows(AsyncKafkaDisabledException.class,
                () -> harness.service.submit(command("req-1", AsyncTargetType.AGENT, "agent-1", "hello", null, AsyncNotifyMode.KAFKA)));

        assertEquals(AsyncErrorCodes.KAFKA_DISABLED, error.errorCode());
        verifyNoInteractions(harness.agentRunStore);
    }

    @Test
    void rejectsUnsupportedVideoAttachmentOnLlmCall() {
        var harness = harness();
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.empty());
        when(harness.agentDefinitionStore.get("llm-1")).thenReturn(Optional.of(publishedDefinition("llm-1", DefinitionType.LLM_CALL)));
        var video = new AsyncAttachmentRef();
        video.type = LLMCallRequest.AttachmentType.VIDEO;
        video.url = "https://example.com/v.mp4";

        var error = assertThrows(BadRequestException.class,
                () -> harness.service.submit(command("req-1", AsyncTargetType.LLM_CALL, "llm-1", "describe", List.of(video), null)));

        assertEquals(AsyncErrorCodes.INVALID_REQUEST, error.errorCode());
        verify(harness.agentRunStore, never()).insert(any());
    }

    @Test
    void rejectsUnpublishedDefinitionWithTargetNotAllowed() {
        var harness = harness();
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.empty());
        var draft = new AgentDefinition();
        draft.id = "agent-draft";
        draft.type = DefinitionType.AGENT;
        draft.status = AgentStatus.DRAFT;
        when(harness.agentDefinitionStore.get("agent-draft")).thenReturn(Optional.of(draft));

        var error = assertThrows(ForbiddenException.class,
                () -> harness.service.submit(command("req-1", AsyncTargetType.AGENT, "agent-draft", "hello", null, null)));

        assertEquals(AsyncErrorCodes.TARGET_NOT_ALLOWED, error.errorCode());
    }

    @Test
    void resolvesTargetNameToAgentIdBeforeHashingAndPersisting() {
        var harness = harness();
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.empty());
        when(harness.agentNameResolutionService.resolve("plan-agent", "api:biz-1")).thenReturn("agent-1");
        when(harness.agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(publishedDefinition("agent-1", DefinitionType.AGENT)));
        when(harness.invocationStore.insertIfAbsent(any())).thenReturn(Boolean.TRUE);

        var result = harness.service.submit(byNameCommand("req-1", AsyncTargetType.AGENT, null, "plan-agent", "hello", null));

        assertFalse(result.deduplicated());
        assertEquals("agent-1", result.invocation().targetId);
        var expectedHash = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello", null, null, null, null));
        assertEquals(expectedHash, result.invocation().requestHash);
        verify(harness.agentNameResolutionService).resolve("plan-agent", "api:biz-1");
    }

    @Test
    void deduplicatesNameRetryAgainstInvocationCreatedByTargetId() {
        var harness = harness();
        var hash = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello", null, null, AsyncNotifyMode.KAFKA, null));
        var existing = new AsyncInvocation();
        existing.id = "inv-1";
        existing.requestId = "req-1";
        existing.requestHash = hash;
        existing.runId = "run-1";
        existing.state = AsyncInvocationStatus.QUEUED;
        existing.notifyMode = AsyncNotifyMode.KAFKA;
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.of(existing));
        when(harness.agentNameResolutionService.resolve("plan-agent", "api:biz-1")).thenReturn("agent-1");

        var result = harness.service.submit(byNameCommand("req-1", AsyncTargetType.AGENT, null, "plan-agent", "hello", AsyncNotifyMode.KAFKA));

        assertTrue(result.deduplicated());
        assertEquals("run-1", result.invocation().runId);
        verifyNoInteractions(harness.quotaService, harness.permissionService, harness.agentRunStore);
    }

    @Test
    void rejectsTargetNameForLlmCallTargetType() {
        var harness = harness();

        var error = assertThrows(BadRequestException.class,
                () -> harness.service.submit(byNameCommand("req-1", AsyncTargetType.LLM_CALL, null, "plan-agent", "hello", null)));

        assertEquals(AsyncErrorCodes.INVALID_REQUEST, error.errorCode());
        verifyNoInteractions(harness.agentNameResolutionService, harness.invocationStore);
    }

    @Test
    void rejectsAmbiguousOrMissingTargetReference() {
        var harness = harness();

        var both = assertThrows(BadRequestException.class, () -> harness.service.submit(
                byNameCommand("req-1", AsyncTargetType.AGENT, "agent-1", "plan-agent", "hello", null)));
        assertEquals(AsyncErrorCodes.INVALID_REQUEST, both.errorCode());

        var neither = assertThrows(BadRequestException.class,
                () -> harness.service.submit(byNameCommand("req-1", AsyncTargetType.AGENT, null, null, "hello", null)));
        assertEquals(AsyncErrorCodes.INVALID_REQUEST, neither.errorCode());
        verifyNoInteractions(harness.invocationStore);
    }

    @Test
    void rejectsWhenBusinessPendingLimitReached() {
        var harness = harness();
        when(harness.invocationStore.findByIdempotencyKey("api:biz-1", "api:biz-1", "req-1")).thenReturn(Optional.empty());
        when(harness.agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(publishedDefinition("agent-1", DefinitionType.AGENT)));
        when(harness.invocationStore.countQueuedByBusiness("api:biz-1")).thenReturn(200L);

        assertThrows(CapacityExceededException.class,
                () -> harness.service.submit(command("req-1", AsyncTargetType.AGENT, "agent-1", "hello", null, null)));
    }

    private Harness harness() {
        var service = new AsyncAdmissionService();
        service.invocationStore = mock(AsyncInvocationStore.class);
        service.kafkaControlStore = mock(AsyncKafkaControlStore.class);
        service.agentRunStore = mock(AgentRunStore.class);
        service.agentDefinitionStore = mock(AgentDefinitionStore.class);
        service.agentNameResolutionService = mock(AgentNameResolutionService.class);
        service.userStore = mock(UserStore.class);
        service.permissionService = mock(PermissionService.class);
        service.apiUserQuotaService = mock(ApiUserQuotaService.class);
        service.fileService = mock(FileService.class);
        service.transactionRunner = BooleanSupplier::getAsBoolean;

        var user = new User();
        user.id = "api:biz-1";
        user.userType = ApiUserService.USER_TYPE_API;
        user.status = "active";
        when(service.userStore.get("api:biz-1")).thenReturn(Optional.of(user));
        when(service.kafkaControlStore.get()).thenReturn(AsyncKafkaControl.defaults());

        return new Harness(service, service.invocationStore, service.agentRunStore,
                service.agentDefinitionStore, service.agentNameResolutionService,
                service.permissionService, service.apiUserQuotaService);
    }

    private AgentDefinition publishedDefinition(String id, DefinitionType type) {
        var definition = new AgentDefinition();
        definition.id = id;
        definition.name = id;
        definition.userId = "owner-1";
        definition.type = type;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.model = "gpt-5";
        AgentDependencyAccessPolicy.markPublishedSkillsValidated(definition.publishedConfig);
        return definition;
    }

    private AsyncAdmissionService.AdmissionCommand command(String requestId, AsyncTargetType type, String targetId,
                                                           String input, List<AsyncAttachmentRef> attachments,
                                                           AsyncNotifyMode notifyMode) {
        return new AsyncAdmissionService.AdmissionCommand(AsyncAdmissionService.SOURCE_HTTP,
                "api:biz-1", "api:biz-1", 1, requestId, null, type, targetId, null,
                input, attachments, notifyMode, null, null, Map.of("order", "123"));
    }

    private AsyncAdmissionService.AdmissionCommand byNameCommand(String requestId, AsyncTargetType type, String targetId,
                                                                 String targetName, String input,
                                                                 AsyncNotifyMode notifyMode) {
        return new AsyncAdmissionService.AdmissionCommand(AsyncAdmissionService.SOURCE_HTTP,
                "api:biz-1", "api:biz-1", 1, requestId, null, type, targetId, targetName,
                input, null, notifyMode, null, null, Map.of("order", "123"));
    }

    private record Harness(AsyncAdmissionService service, AsyncInvocationStore invocationStore,
                           AgentRunStore agentRunStore, AgentDefinitionStore agentDefinitionStore,
                           AgentNameResolutionService agentNameResolutionService,
                           PermissionService permissionService, ApiUserQuotaService quotaService) {
    }
}
