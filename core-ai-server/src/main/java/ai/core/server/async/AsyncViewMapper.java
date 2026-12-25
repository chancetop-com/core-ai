package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotificationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncResultEventMessage;
import ai.core.api.server.async.AsyncRunView;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;

import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Converts durable {@link AsyncInvocation} records into HTTP views and Kafka outbox events.
 *
 * @author xander
 */
public final class AsyncViewMapper {
    public static final int SCHEMA_VERSION = 1;
    public static final String EVENT_RUN_TERMINAL = "RUN_TERMINAL";
    public static final String EVENT_REQUEST_REJECTED = "REQUEST_REJECTED";
    public static final String EVENT_APPROVAL_REQUIRED = "APPROVAL_REQUIRED";

    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new StringMapType();
    private static final TypeReference<List<AsyncRunView.AsyncArtifactRef>> ARTIFACT_LIST_TYPE = new ArtifactListType();

    public static AsyncRunView toRunView(AsyncInvocation invocation, AsyncNotificationStatus notificationStatus) {
        var view = new AsyncRunView();
        view.schemaVersion = SCHEMA_VERSION;
        view.invocationId = invocation.id;
        view.requestId = invocation.requestId;
        view.runId = invocation.runId;
        view.correlationId = invocation.correlationId;
        view.targetType = invocation.targetType;
        view.targetId = invocation.targetId;
        view.status = invocation.state;
        view.stateVersion = invocation.stateVersion != null ? invocation.stateVersion : 1;
        view.notificationStatus = notificationStatus;
        view.traceId = invocation.traceId;
        view.result = toResultView(invocation);
        view.error = toErrorView(invocation);
        view.metadata = parseMetadata(invocation.metadataJson);
        view.createdAt = invocation.createdAt;
        view.startedAt = invocation.executionStartedAt;
        view.finishedAt = invocation.finishedAt;
        return view;
    }

    public static AsyncNotificationStatus resolveNotificationStatus(AsyncInvocation invocation, String latestOutboxState) {
        if (invocation.notifyMode != AsyncNotifyMode.KAFKA) {
            return AsyncNotificationStatus.NOT_REQUESTED;
        }
        if (latestOutboxState == null) {
            return AsyncNotificationStatus.PENDING;
        }
        return switch (latestOutboxState) {
            case "SENT" -> AsyncNotificationStatus.SENT;
            case "BLOCKED" -> AsyncNotificationStatus.BLOCKED;
            default -> AsyncNotificationStatus.PENDING;
        };
    }

    public static AsyncOutboxEvent buildOutboxEvent(AsyncInvocation invocation, String eventType, int stateVersion,
                                                    ZonedDateTime occurredAt) {
        var eventId = UUID.randomUUID().toString();
        var message = new AsyncResultEventMessage();
        message.schemaVersion = SCHEMA_VERSION;
        message.eventId = eventId;
        message.eventType = eventType;
        message.stateVersion = stateVersion;
        message.businessUserId = invocation.businessUserId;
        message.effectiveUserId = invocation.effectiveUserId;
        message.invocationId = invocation.id;
        message.runId = invocation.runId;
        message.requestId = invocation.requestId;
        message.requestHash = invocation.requestHash;
        message.correlationId = invocation.correlationId;
        message.targetType = invocation.targetType;
        message.targetId = invocation.targetId;
        message.status = invocation.state;
        message.result = toResultView(invocation);
        message.error = toErrorView(invocation);
        message.metadata = parseMetadata(invocation.metadataJson);
        message.occurredAt = occurredAt != null ? occurredAt : ZonedDateTime.now();

        var outbox = new AsyncOutboxEvent();
        outbox.eventId = eventId;
        outbox.dedupeKey = eventType + ":" + invocation.id + ":" + stateVersion;
        outbox.invocationId = invocation.id;
        outbox.businessUserId = invocation.businessUserId;
        outbox.targetType = invocation.targetType.name();
        outbox.targetId = invocation.targetId;
        outbox.destination = invocation.resultTopic;
        outbox.partitionKey = invocation.correlationId != null && !invocation.correlationId.isBlank()
                ? invocation.correlationId
                : invocation.requestId;
        outbox.eventType = eventType;
        outbox.statusLabel = invocation.state.name();
        outbox.payloadJson = JsonUtil.toJson(message);
        outbox.state = "PENDING";
        outbox.epoch = 0L;
        outbox.attempts = 0;
        outbox.availableAt = message.occurredAt;
        outbox.createdAt = message.occurredAt;
        return outbox;
    }

    public static AsyncOutboxEvent buildApprovalRequiredOutboxEvent(AsyncInvocation invocation, ToolApprovalRecord approval,
                                                                    String approvalPageUrl, int stateVersion,
                                                                    ZonedDateTime occurredAt) {
        var outbox = buildOutboxEvent(invocation, EVENT_APPROVAL_REQUIRED, stateVersion, occurredAt);
        var message = JsonUtil.fromJson(AsyncResultEventMessage.class, outbox.payloadJson);
        var meta = new LinkedHashMap<String, String>();
        if (message.metadata != null) meta.putAll(message.metadata);
        meta.put("approvalId", approval.approvalId);
        meta.put("hostType", approval.hostType.name());
        meta.put("hostId", approval.hostId);
        meta.put("toolName", approval.toolName);
        meta.put("argsSha256", approval.argsSha256);
        if (approvalPageUrl != null) meta.put("approvalPageUrl", approvalPageUrl);
        if (approval.businessGuideUrl != null) meta.put("businessGuideUrl", approval.businessGuideUrl);
        if (approval.waitExpiresAt != null) meta.put("waitExpiresAt", approval.waitExpiresAt.toInstant().toString());
        message.metadata = meta;
        outbox.payloadJson = JsonUtil.toJson(message);
        return outbox;
    }

    public static List<AsyncRunView.AsyncArtifactRef> toArtifactRefs(List<AgentRunArtifact> artifacts) {
        if (artifacts == null || artifacts.isEmpty()) return null;
        return artifacts.stream().map(artifact -> {
            var ref = new AsyncRunView.AsyncArtifactRef();
            ref.fileId = artifact.fileId;
            ref.fileName = artifact.fileName;
            ref.contentType = artifact.contentType;
            ref.size = artifact.size;
            ref.title = artifact.title;
            return ref;
        }).toList();
    }

    private static AsyncRunView.AsyncResultView toResultView(AsyncInvocation invocation) {
        var artifacts = parseArtifacts(invocation.artifactsJson);
        boolean hasResult = invocation.state == AsyncInvocationStatus.SUCCEEDED
                || invocation.output != null
                || invocation.outputFileId != null
                || artifacts != null
                || invocation.tokenInput != null
                || invocation.tokenOutput != null;
        if (!hasResult) return null;

        var result = new AsyncRunView.AsyncResultView();
        result.output = invocation.output;
        result.outputTruncated = Boolean.TRUE.equals(invocation.outputTruncated);
        result.outputFileId = invocation.outputFileId;
        result.artifacts = artifacts;
        if (invocation.tokenInput != null || invocation.tokenOutput != null) {
            var usage = new AsyncRunView.TokenUsageView();
            usage.inputTokens = invocation.tokenInput != null ? invocation.tokenInput : 0L;
            usage.outputTokens = invocation.tokenOutput != null ? invocation.tokenOutput : 0L;
            result.usage = usage;
        }
        return result;
    }

    private static AsyncRunView.AsyncErrorView toErrorView(AsyncInvocation invocation) {
        if (invocation.errorCode == null && invocation.errorMessage == null) return null;
        var error = new AsyncRunView.AsyncErrorView();
        error.code = invocation.errorCode != null ? invocation.errorCode : invocation.state.name();
        error.message = invocation.errorMessage != null ? invocation.errorMessage : error.code;
        error.retryable = Boolean.TRUE.equals(invocation.retryable);
        error.effectsMayHaveOccurred = Boolean.TRUE.equals(invocation.effectsMayHaveOccurred);
        return error;
    }

    private static Map<String, String> parseMetadata(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) return null;
        return JsonUtil.fromJson(STRING_MAP_TYPE, metadataJson);
    }

    private static List<AsyncRunView.AsyncArtifactRef> parseArtifacts(String artifactsJson) {
        if (artifactsJson == null || artifactsJson.isBlank()) return null;
        var list = JsonUtil.fromJson(ARTIFACT_LIST_TYPE, artifactsJson);
        return list != null && !list.isEmpty() ? list : null;
    }

    private AsyncViewMapper() {
    }

    private static final class StringMapType extends TypeReference<Map<String, String>> {
    }

    private static final class ArtifactListType extends TypeReference<List<AsyncRunView.AsyncArtifactRef>> {
    }
}
