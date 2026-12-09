package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;

import java.time.ZonedDateTime;

/**
 * Authoritative durable state of a single asynchronous agent or LLM invocation.
 *
 * @author xander
 */
public class AsyncInvocation {
    public String id;
    public String businessUserId;
    public String effectiveUserId;
    public String source;
    public String requestId;
    public String requestHash;
    public String correlationId;
    public AsyncTargetType targetType;
    public String targetId;
    public AsyncNotifyMode notifyMode;
    public String resultTopic;
    public String runId;
    public String traceId;
    public AsyncInvocationStatus state;
    public Integer stateVersion;
    public Long epoch;
    public String ownerInstance;
    public ZonedDateTime leaseUntil;
    public Integer attempts;
    public ZonedDateTime availableAt;
    public ZonedDateTime deadlineAt;
    public ZonedDateTime executionStartedAt;
    public ZonedDateTime cancelRequestedAt;
    public ZonedDateTime finishedAt;
    public String output;
    public String outputFileId;
    public Boolean outputTruncated;
    public String errorCode;
    public String errorMessage;
    public Boolean retryable;
    public Boolean effectsMayHaveOccurred;
    public Long tokenInput;
    public Long tokenOutput;
    public String metadataJson;
    public String artifactsJson;
    public String dispatchPayload;
    public ZonedDateTime createdAt;
    public ZonedDateTime retainUntil;

    public boolean isTerminal() {
        return state == AsyncInvocationStatus.SUCCEEDED
                || state == AsyncInvocationStatus.FAILED
                || state == AsyncInvocationStatus.TIMED_OUT
                || state == AsyncInvocationStatus.CANCELLED
                || state == AsyncInvocationStatus.UNKNOWN
                || state == AsyncInvocationStatus.REJECTED;
    }
}
