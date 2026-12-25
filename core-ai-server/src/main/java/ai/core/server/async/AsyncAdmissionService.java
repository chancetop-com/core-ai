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
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.file.FileService;
import ai.core.server.run.AgentRunStore;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.user.UserStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import core.framework.web.exception.UnauthorizedException;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Shared admission gateway for both HTTP and Kafka asynchronous invocation requests. Validates
 * identity, enforces idempotency prior to quota and capacity checks, resolves published target
 * snapshots, and commits {@code app.agent_runs} and {@code app.async_invocation} atomically.
 *
 * @author xander
 */
public class AsyncAdmissionService {
    public static final String SOURCE_HTTP = "HTTP";
    public static final String SOURCE_KAFKA = "KAFKA";
    private static final int MAX_REQUEST_ID_LENGTH = 128;
    private static final int MAX_TARGET_NAME_LENGTH = 256;
    private static final int MAX_CORRELATION_ID_LENGTH = 128;
    private static final int MAX_TIMEOUT_SECONDS = 3600;
    private static final int MAX_METADATA_ENTRIES = 16;
    private static final int MAX_METADATA_KEY_LENGTH = 64;
    private static final int MAX_METADATA_VALUE_LENGTH = 512;
    private static final int PENDING_RETRY_AFTER_SECONDS = 30;

    private static String normalizeRequiredId(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(fieldName + " is required", AsyncErrorCodes.INVALID_REQUEST);
        }
        var trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new BadRequestException(fieldName + " exceeds max length " + maxLength, AsyncErrorCodes.INVALID_REQUEST);
        }
        return trimmed;
    }

    private static String normalizeOptionalId(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) return null;
        var trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new BadRequestException(fieldName + " exceeds max length " + maxLength, AsyncErrorCodes.INVALID_REQUEST);
        }
        return trimmed;
    }

    private static void validateMetadata(Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty()) return;
        if (metadata.size() > MAX_METADATA_ENTRIES) {
            throw new BadRequestException("metadata exceeds max entries " + MAX_METADATA_ENTRIES, AsyncErrorCodes.INVALID_REQUEST);
        }
        for (var entry : metadata.entrySet()) {
            var key = entry.getKey();
            var val = entry.getValue();
            if (key == null || key.isBlank() || key.length() > MAX_METADATA_KEY_LENGTH) {
                throw new BadRequestException("invalid metadata key", AsyncErrorCodes.INVALID_REQUEST);
            }
            if (val != null && val.length() > MAX_METADATA_VALUE_LENGTH) {
                throw new BadRequestException("metadata value exceeds max length " + MAX_METADATA_VALUE_LENGTH,
                        AsyncErrorCodes.INVALID_REQUEST);
            }
        }
    }

    @Inject
    AsyncInvocationStore invocationStore;
    @Inject
    AsyncKafkaControlStore kafkaControlStore;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    AgentDefinitionStore agentDefinitionStore;
    @Inject
    AgentNameResolutionService agentNameResolutionService;
    @Inject
    UserStore userStore;
    @Inject
    PermissionService permissionService;
    @Inject
    ApiUserQuotaService apiUserQuotaService;
    @Inject
    FileService fileService;
    @Inject
    AsyncTransactionRunner transactionRunner;

    public AdmissionResult submit(AdmissionCommand command) {
        int schemaVersion = command.schemaVersion() != null ? command.schemaVersion() : AsyncViewMapper.SCHEMA_VERSION;
        if (schemaVersion != AsyncViewMapper.SCHEMA_VERSION) {
            throw new BadRequestException("unsupported schema_version: " + schemaVersion, AsyncErrorCodes.INVALID_REQUEST);
        }
        var requestId = normalizeRequiredId(command.requestId(), "request_id", MAX_REQUEST_ID_LENGTH);
        var targetReference = resolveTargetReference(command);
        var correlationId = normalizeOptionalId(command.correlationId(), "correlation_id", MAX_CORRELATION_ID_LENGTH);
        validateTimingAndMetadata(command);

        var identity = resolveCallerIdentity(command.businessUserId(), command.effectiveUserId());
        var targetId = resolveTargetId(targetReference, identity.effectiveUserId());
        var requestHash = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                schemaVersion, command.targetType(), targetId, command.input(),
                command.attachments(), command.timeoutSeconds(), command.notifyMode(), correlationId));

        var existing = invocationStore.findByIdempotencyKey(identity.businessUserId(), identity.effectiveUserId(), requestId)
                .orElse(null);
        if (existing != null) {
            return verifyExistingOrConflict(existing, requestHash);
        }

        var control = kafkaControlStore.get();
        var notifyResolution = resolveNotifyMode(command.source(), command.notifyMode(), control);
        permissionService.check(identity.effectiveUserId(), PermissionService.RESOURCE_TYPE_AGENT, targetId);
        apiUserQuotaService.checkQuota(identity.effectiveUserId());

        var definition = resolveExecutableDefinition(command.targetType(), targetId, identity.effectiveUserId());
        var resolvedInput = resolveInput(command.targetType(), definition, command.input(), command.attachments());
        validateAttachments(command.source(), command.targetType(), command.attachments(), identity);

        if (invocationStore.countQueuedByBusiness(identity.businessUserId()) >= control.maxPendingPerBiz()) {
            throw new CapacityExceededException("business_pending", PENDING_RETRY_AFTER_SECONDS,
                    "pending async invocations limit reached for business");
        }

        var validated = new ValidatedRequest(identity, requestId, requestHash, correlationId,
                notifyResolution, definition, resolvedInput);
        return persistNewInvocation(command, validated);
    }

    private TargetReference resolveTargetReference(AdmissionCommand command) {
        if (command.targetType() == null) {
            throw new BadRequestException("target_type is required", AsyncErrorCodes.INVALID_REQUEST);
        }
        var targetId = normalizeOptionalId(command.targetId(), "target_id", MAX_REQUEST_ID_LENGTH);
        var targetName = normalizeOptionalId(command.targetName(), "target_name", MAX_TARGET_NAME_LENGTH);
        if (targetId != null && targetName != null) {
            throw new BadRequestException("specify either target_id or target_name, not both", AsyncErrorCodes.INVALID_REQUEST);
        }
        if (targetId == null && targetName == null) {
            throw new BadRequestException("target_id or target_name is required", AsyncErrorCodes.INVALID_REQUEST);
        }
        if (targetName != null && command.targetType() != AsyncTargetType.AGENT) {
            throw new BadRequestException("target_name is only supported for target_type AGENT", AsyncErrorCodes.INVALID_REQUEST);
        }
        return new TargetReference(targetId, targetName);
    }

    private String resolveTargetId(TargetReference targetReference, String effectiveUserId) {
        if (targetReference.targetId() != null) return targetReference.targetId();
        ActionLogContext.put("requested_agent_name", targetReference.targetName());
        var resolved = agentNameResolutionService.resolve(targetReference.targetName(), effectiveUserId);
        ActionLogContext.put("resolved_target_id", resolved);
        return resolved;
    }

    private void validateTimingAndMetadata(AdmissionCommand command) {
        if (command.timeoutSeconds() != null && (command.timeoutSeconds() < 1 || command.timeoutSeconds() > MAX_TIMEOUT_SECONDS)) {
            throw new BadRequestException("timeout_seconds must be between 1 and " + MAX_TIMEOUT_SECONDS,
                    AsyncErrorCodes.INVALID_REQUEST);
        }
        if (command.deadlineAt() != null && !command.deadlineAt().isAfter(ZonedDateTime.now())) {
            throw new BadRequestException("deadline_at must be in the future", AsyncErrorCodes.INVALID_REQUEST);
        }
        validateMetadata(command.metadata());
    }

    private CallerIdentity resolveCallerIdentity(String businessUserId, String effectiveUserId) {
        if (effectiveUserId == null || effectiveUserId.isBlank()) {
            throw new UnauthorizedException("caller identity is required");
        }
        var effectiveUser = userStore.get(effectiveUserId).orElse(null);
        if (effectiveUser == null || !"active".equals(effectiveUser.status)) {
            throw new UnauthorizedException("caller user is inactive or missing");
        }
        String resolvedBusinessId = businessUserId;
        if (resolvedBusinessId == null || resolvedBusinessId.isBlank()) {
            resolvedBusinessId = effectiveUser.ownerId != null && !effectiveUser.ownerId.isBlank()
                    ? effectiveUser.ownerId
                    : effectiveUser.id;
        }
        if (!resolvedBusinessId.equals(effectiveUser.id)) {
            var businessUser = userStore.get(resolvedBusinessId).orElse(null);
            if (businessUser == null || !"active".equals(businessUser.status)) {
                throw new UnauthorizedException("business user is inactive or missing");
            }
        }
        return new CallerIdentity(resolvedBusinessId, effectiveUser.id);
    }

    private AdmissionResult verifyExistingOrConflict(AsyncInvocation existing, String requestHash) {
        if (!Objects.equals(existing.requestHash, requestHash)) {
            throw new ConflictException("idempotency conflict for request_id=" + existing.requestId,
                    AsyncErrorCodes.IDEMPOTENCY_CONFLICT);
        }
        return new AdmissionResult(existing, true);
    }

    private NotifyResolution resolveNotifyMode(String source, AsyncNotifyMode requested, AsyncKafkaControl control) {
        if (requested == AsyncNotifyMode.KAFKA) {
            if (!control.outboundReady()) {
                throw new AsyncKafkaDisabledException("kafka notification is disabled");
            }
            return new NotifyResolution(AsyncNotifyMode.KAFKA, control.resultTopic);
        }
        if (requested == AsyncNotifyMode.POLL_ONLY) {
            return new NotifyResolution(AsyncNotifyMode.POLL_ONLY, null);
        }
        if (SOURCE_KAFKA.equals(source)) {
            if (!control.outboundReady()) {
                throw new AsyncKafkaDisabledException("kafka notification is disabled");
            }
            return new NotifyResolution(AsyncNotifyMode.KAFKA, control.resultTopic);
        }
        if (control.outboundReady()) {
            return new NotifyResolution(AsyncNotifyMode.KAFKA, control.resultTopic);
        }
        return new NotifyResolution(AsyncNotifyMode.POLL_ONLY, null);
    }

    private AgentDefinition resolveExecutableDefinition(AsyncTargetType targetType, String targetId, String effectiveUserId) {
        var source = agentDefinitionStore.get(targetId)
                .orElseThrow(() -> new NotFoundException("target not found, id=" + targetId, AsyncErrorCodes.NOT_FOUND));
        if (targetType == AsyncTargetType.AGENT && source.type != DefinitionType.AGENT
                || targetType == AsyncTargetType.LLM_CALL && source.type != DefinitionType.LLM_CALL) {
            throw new BadRequestException("target_type does not match definition type", AsyncErrorCodes.INVALID_REQUEST);
        }
        try {
            return targetType == AsyncTargetType.LLM_CALL
                    ? AgentDependencyAccessPolicy.executablePublishedLlmCall(source, effectiveUserId)
                    : AgentDependencyAccessPolicy.executablePublishedAgent(source, effectiveUserId);
        } catch (IllegalArgumentException e) {
            throw new ForbiddenException(e.getMessage(), AsyncErrorCodes.TARGET_NOT_ALLOWED, e);
        }
    }

    private String resolveInput(AsyncTargetType targetType, AgentDefinition definition, String input,
                                List<AsyncAttachmentRef> attachments) {
        var resolved = input;
        if ((resolved == null || resolved.isBlank()) && targetType == AsyncTargetType.AGENT
                && definition.publishedConfig != null && definition.publishedConfig.inputTemplate != null
                && !definition.publishedConfig.inputTemplate.isBlank()) {
            resolved = definition.publishedConfig.inputTemplate;
        }
        boolean hasAttachments = attachments != null && !attachments.isEmpty();
        if ((resolved == null || resolved.isBlank()) && !hasAttachments) {
            throw new BadRequestException("input or attachments is required", AsyncErrorCodes.INVALID_REQUEST);
        }
        return resolved != null ? resolved : "";
    }

    private void validateAttachments(String source, AsyncTargetType targetType, List<AsyncAttachmentRef> attachments,
                                     CallerIdentity identity) {
        if (attachments == null || attachments.isEmpty()) return;
        for (var attachment : attachments) {
            if (attachment == null || attachment.type == null) {
                throw new BadRequestException("attachment type is required", AsyncErrorCodes.INVALID_REQUEST);
            }
            if (targetType == AsyncTargetType.LLM_CALL
                    && attachment.type != LLMCallRequest.AttachmentType.IMAGE
                    && attachment.type != LLMCallRequest.AttachmentType.PDF) {
                throw new BadRequestException("LLM_CALL only supports IMAGE and PDF attachments", AsyncErrorCodes.INVALID_REQUEST);
            }
            boolean hasFileId = attachment.fileId != null && !attachment.fileId.isBlank();
            boolean hasUrl = attachment.url != null && !attachment.url.isBlank();
            boolean hasData = attachment.data != null && !attachment.data.isBlank();
            if (!hasFileId && !hasUrl && !hasData) {
                throw new BadRequestException("attachment must specify file_id, url, or data", AsyncErrorCodes.INVALID_REQUEST);
            }
            if (hasData && SOURCE_KAFKA.equals(source)) {
                throw new BadRequestException("inline base64 attachment data is not allowed over Kafka",
                        AsyncErrorCodes.INVALID_REQUEST);
            }
            if (hasFileId) {
                validateOwnedFile(attachment.fileId.trim(), identity);
            }
        }
    }

    private void validateOwnedFile(String fileId, CallerIdentity identity) {
        var record = fileService.get(fileId);
        if (!Objects.equals(record.userId, identity.effectiveUserId())
                && !Objects.equals(record.userId, identity.businessUserId())) {
            throw new ForbiddenException("attachment file does not belong to caller", AsyncErrorCodes.FORBIDDEN);
        }
    }

    private AdmissionResult persistNewInvocation(AdmissionCommand command, ValidatedRequest validated) {
        var now = ZonedDateTime.now();
        var runEntity = buildRunRecord(validated.definition(), validated.resolvedInput(), validated.identity().effectiveUserId(), now);
        var invocation = buildInvocation(command, validated, runEntity.id, now);
        boolean inserted = transactionRunner.runInTransaction(() -> {
            agentRunStore.insert(runEntity);
            return invocationStore.insertIfAbsent(invocation);
        });
        if (inserted) {
            return new AdmissionResult(invocation, false);
        }
        var existing = invocationStore.findByIdempotencyKey(
                        validated.identity().businessUserId(), validated.identity().effectiveUserId(), validated.requestId())
                .orElseThrow(() -> new IllegalStateException("idempotent invocation disappeared after conflict, requestId=" + validated.requestId()));
        return verifyExistingOrConflict(existing, validated.requestHash());
    }

    private AgentRun buildRunRecord(AgentDefinition definition, String input, String effectiveUserId, ZonedDateTime now) {
        var run = new AgentRun();
        run.id = UUID.randomUUID().toString();
        run.agentId = definition.id;
        run.userId = effectiveUserId;
        run.triggeredBy = TriggerType.API;
        run.status = RunStatus.PENDING;
        run.input = input;
        run.startedAt = now;
        run.queuedAt = now;
        return run;
    }

    private AsyncInvocation buildInvocation(AdmissionCommand command, ValidatedRequest validated, String runId, ZonedDateTime now) {
        var dispatch = new AsyncDispatchPayload();
        dispatch.definition = validated.definition();
        dispatch.input = validated.resolvedInput();
        dispatch.attachments = command.attachments();
        dispatch.timeoutSeconds = command.timeoutSeconds();

        var invocation = new AsyncInvocation();
        invocation.id = UUID.randomUUID().toString();
        invocation.businessUserId = validated.identity().businessUserId();
        invocation.effectiveUserId = validated.identity().effectiveUserId();
        invocation.source = command.source();
        invocation.requestId = validated.requestId();
        invocation.requestHash = validated.requestHash();
        invocation.correlationId = validated.correlationId();
        invocation.targetType = command.targetType();
        invocation.targetId = validated.definition().id;
        invocation.notifyMode = validated.notification().notifyMode();
        invocation.resultTopic = validated.notification().resultTopic();
        invocation.runId = runId;
        invocation.state = AsyncInvocationStatus.QUEUED;
        invocation.stateVersion = 1;
        invocation.epoch = 0L;
        invocation.attempts = 0;
        invocation.availableAt = now;
        invocation.deadlineAt = command.deadlineAt();
        invocation.outputTruncated = Boolean.FALSE;
        invocation.effectsMayHaveOccurred = Boolean.FALSE;
        invocation.metadataJson = command.metadata() != null && !command.metadata().isEmpty()
                ? JsonUtil.toJson(command.metadata())
                : null;
        invocation.dispatchPayload = JsonUtil.toJson(dispatch);
        invocation.createdAt = now;
        return invocation;
    }

    public record AdmissionCommand(String source, String businessUserId, String effectiveUserId, Integer schemaVersion,
                                   String requestId, String correlationId, AsyncTargetType targetType, String targetId,
                                   String targetName, String input, List<AsyncAttachmentRef> attachments,
                                   AsyncNotifyMode notifyMode, Integer timeoutSeconds, ZonedDateTime deadlineAt,
                                   Map<String, String> metadata) {
    }

    private record TargetReference(String targetId, String targetName) {
    }

    public record AdmissionResult(AsyncInvocation invocation, boolean deduplicated) {
    }

    private record CallerIdentity(String businessUserId, String effectiveUserId) {
    }

    private record NotifyResolution(AsyncNotifyMode notifyMode, String resultTopic) {
    }

    private record ValidatedRequest(CallerIdentity identity, String requestId, String requestHash, String correlationId,
                                    NotifyResolution notification, AgentDefinition definition, String resolvedInput) {
    }
}
