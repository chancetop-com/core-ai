package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;

/**
 * Maps PostgreSQL row views to async invocation domain objects.
 *
 * @author xander
 */
final class PgAsyncInvocationMapper {
    static AsyncInvocation toDomain(PgAsyncInvocationRow row) {
        var entity = new AsyncInvocation();
        entity.id = row.id;
        entity.businessUserId = row.businessUserId;
        entity.effectiveUserId = row.effectiveUserId;
        entity.source = row.source;
        entity.requestId = row.requestId;
        entity.requestHash = row.requestHash;
        entity.correlationId = row.correlationId;
        entity.targetType = row.targetType != null ? AsyncTargetType.valueOf(row.targetType) : null;
        entity.targetId = row.targetId;
        entity.notifyMode = row.notifyMode != null ? AsyncNotifyMode.valueOf(row.notifyMode) : null;
        entity.resultTopic = row.resultTopic;
        entity.runId = row.runId;
        entity.traceId = row.traceId;
        entity.state = row.state != null ? AsyncInvocationStatus.valueOf(row.state) : null;
        entity.stateVersion = row.stateVersion;
        entity.epoch = row.epoch;
        entity.ownerInstance = row.ownerInstance;
        entity.leaseUntil = row.leaseUntil;
        entity.attempts = row.attempts;
        entity.availableAt = row.availableAt;
        entity.deadlineAt = row.deadlineAt;
        entity.executionStartedAt = row.executionStartedAt;
        entity.cancelRequestedAt = row.cancelRequestedAt;
        entity.finishedAt = row.finishedAt;
        entity.output = row.output;
        entity.outputFileId = row.outputFileId;
        entity.outputTruncated = row.outputTruncated;
        entity.errorCode = row.errorCode;
        entity.errorMessage = row.errorMessage;
        entity.retryable = row.retryable;
        entity.effectsMayHaveOccurred = row.effectsMayHaveOccurred;
        entity.tokenInput = row.tokenInput;
        entity.tokenOutput = row.tokenOutput;
        entity.metadataJson = row.metadataJson;
        entity.artifactsJson = row.artifactsJson;
        entity.dispatchPayload = row.dispatchPayload;
        entity.createdAt = row.createdAt;
        entity.retainUntil = row.retainUntil;
        return entity;
    }

    private PgAsyncInvocationMapper() {
    }
}
