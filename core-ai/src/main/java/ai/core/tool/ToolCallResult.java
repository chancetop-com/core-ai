package ai.core.tool;

import ai.core.llm.LLMModelContextRegistry;
import ai.core.llm.domain.Usage;
import core.framework.util.Strings;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * @author stephen
 */
public final class ToolCallResult {

    public static ToolCallResult completed(String result) {
        var r = new ToolCallResult();
        r.status = Status.COMPLETED;
        r.result = result;
        return r;
    }

    public static ToolCallResult failed(String error) {
        return failed(error, new RuntimeException(error));
    }

    public static ToolCallResult failed(String error, Throwable e) {
        return failed(error, new RuntimeException(e));
    }

    public static ToolCallResult failed(String error, RuntimeException e) {
        var r = new ToolCallResult();
        r.status = Status.FAILED;
        r.result = error;
        r.runtimeException = e;
        return r;
    }

    /**
     * A failed call defaults to WARNING: the tool ran and reported a negative result the agent can act on
     * (a missing path, an invalid argument). Use this factory when the call could not run at all — an
     * executor fault, an unreachable sandbox, a timeout — so traces show it as an error instead.
     */
    public static ToolCallResult hardFailed(String error) {
        return failed(error).withSeverity(Severity.ERROR);
    }

    public static ToolCallResult hardFailed(String error, Throwable e) {
        return failed(error, e).withSeverity(Severity.ERROR);
    }

    public static ToolCallResult waitingForInput(String taskId, String message) {
        var r = new ToolCallResult();
        r.status = Status.WAITING_FOR_INPUT;
        r.taskId = taskId;
        r.result = message;
        return r;
    }

    public static ToolCallResult pending(String taskId, String message) {
        var r = new ToolCallResult();
        r.status = Status.PENDING;
        r.taskId = taskId;
        r.result = message;
        return r;
    }

    public static ToolCallResult asyncLaunched(String taskId, String result) {
        var r = new ToolCallResult();
        r.status = Status.ASYNC_LAUNCHED;
        r.taskId = taskId;
        r.result = result;
        return r;
    }

    public static ToolCallResult waitUserApproval(String callId, String toolName, String canonicalArgsJson, String reason) {
        var r = new ToolCallResult();
        r.status = Status.WAIT_USER_APPROVAL;
        r.taskId = callId;
        r.toolName = toolName;
        r.result = reason;
        if (canonicalArgsJson != null) {
            r.stats.put("canonicalArgsJson", canonicalArgsJson);
        }
        return r;
    }

    private Status status;
    private Severity severity = Severity.WARNING;
    private String taskId;
    private String result;

    private String toolName;
    private long durationMs;
    private final Map<String, Object> stats;
    private Boolean directReturn;
    private RuntimeException runtimeException;
    /** Set when this result reports the status of a task that a manager already tracks (a poll relay from async_task_output),
     * never fresh async work — the executor must not register it as a new async task. */
    private boolean managedTask;
    /** Set when the result text itself says how to follow the pending work up. */
    private boolean ownFollowUp;

    private String llmModel;
    private Usage llmUsage;
    private Double llmCostUsd;

    private ContentType type = ContentType.TEXT;
    private String imageBase64;
    private String imageFormat;
    private ai.core.media.MediaRef imageRef;

    private ToolCallResult() {
        this.stats = new HashMap<>();
    }

    @Override
    public String toString() {
        return Strings.format(
                "ToolCallResult{status={}, toolName='{}', durationMs={}, result='{}', stats={}, taskId='{}', llmModel='{}', llmCostUsd={}}",
                status, toolName, durationMs, result, stats, taskId, llmModel, llmCostUsd
        );
    }

    public boolean isCompleted() {
        return status == Status.COMPLETED;
    }

    public boolean isPending() {
        return status == Status.PENDING;
    }

    public boolean isWaitingForInput() {
        return status == Status.WAITING_FOR_INPUT;
    }

    public boolean isWaitingUserApproval() {
        return status == Status.WAIT_USER_APPROVAL;
    }

    public boolean isFailed() {
        return status == Status.FAILED;
    }

    /**
     * True when the call could not run at all (executor fault, sandbox unavailable, timeout), as opposed
     * to a tool that ran and reported a negative result the agent can recover from.
     */
    public boolean isHardFailure() {
        return status == Status.FAILED && severity == Severity.ERROR;
    }

    public Severity getSeverity() {
        return severity;
    }

    public ToolCallResult withSeverity(Severity severity) {
        this.severity = severity;
        return this;
    }

    public boolean isAsyncLaunched() {
        return status == Status.ASYNC_LAUNCHED;
    }

    public boolean isTerminal() {
        return status == Status.COMPLETED || status == Status.FAILED;
    }

    public Status getStatus() {
        return status;
    }

    public String getTaskId() {
        return taskId;
    }

    public ToolCallResult withTaskId(String taskId) {
        this.taskId = taskId;
        return this;
    }

    public String getResult() {
        return result;
    }

    public String getToolName() {
        return toolName;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public boolean isDirectReturn() {
        return directReturn != null && directReturn;
    }

    public boolean isManagedTask() {
        return managedTask;
    }

    public ToolCallResult withManagedTask() {
        this.managedTask = true;
        return this;
    }

    /**
     * Shows a pending result to the model as written. The generic text points it to async_task_output,
     * which cannot wait for work that no task manager of this session tracks.
     */
    public ToolCallResult withOwnFollowUp() {
        this.ownFollowUp = true;
        return this;
    }

    /**
     * An independent copy for another reader (a wait result, a second waiter). Model usage and cost stay
     * with the original call: reading a finished task again must not account the same tokens twice.
     */
    public ToolCallResult snapshotCopy() {
        var copy = new ToolCallResult();
        copy.status = status;
        copy.severity = severity;
        copy.taskId = taskId;
        copy.result = result;
        copy.toolName = toolName;
        copy.durationMs = durationMs;
        copy.stats.putAll(stats);
        copy.directReturn = directReturn;
        copy.runtimeException = runtimeException;
        copy.managedTask = managedTask;
        copy.ownFollowUp = ownFollowUp;
        copy.type = type;
        copy.imageBase64 = imageBase64;
        copy.imageFormat = imageFormat;
        copy.imageRef = imageRef;
        return copy;
    }

    public Map<String, Object> getStats() {
        return stats;
    }

    public ToolCallResult withToolName(String toolName) {
        this.toolName = toolName;
        return this;
    }

    public ToolCallResult withDuration(long durationMs) {
        this.durationMs = durationMs;
        return this;
    }

    public ToolCallResult withResult(String result) {
        this.result = result;
        return this;
    }

    public ToolCallResult withStats(String key, Object value) {
        this.stats.put(key, value);
        return this;
    }

    public ToolCallResult withStats(Map<String, Object> stats) {
        this.stats.putAll(stats);
        return this;
    }

    public ToolCallResult withDirectReturn(Boolean directReturn) {
        this.directReturn = directReturn;
        return this;
    }

    public RuntimeException getRuntimeException() {
        return runtimeException;
    }

    public ToolCallResult withRuntimeException(RuntimeException runtimeException) {
        this.runtimeException = runtimeException;
        return this;
    }

    /**
     * Attaches the token usage and estimated cost of an LLM call made inside this tool
     * (e.g. caption_image), so the agent can accumulate them into session usage/cost.
     */
    public ToolCallResult withLlmUsage(String model, Usage usage) {
        this.llmModel = model;
        this.llmUsage = usage;
        if (usage != null) {
            var cachedTokens = usage.getPromptTokensDetails() != null
                    ? usage.getPromptTokensDetails().cachedTokens : 0;
            this.llmCostUsd = LLMModelContextRegistry.getInstance().estimateCostUsd(
                    model, usage.getPromptTokens(), usage.getCompletionTokens(), cachedTokens, Instant.now());
        }
        return this;
    }

    public String getLlmModel() {
        return llmModel;
    }

    public Usage getLlmUsage() {
        return llmUsage;
    }

    public Double getLlmCostUsd() {
        return llmCostUsd;
    }

    public ToolCallResult withCostUsd(double costUsd) {
        this.llmCostUsd = costUsd;
        return this;
    }

    public Double getCostUsd() {
        return llmCostUsd;
    }

    public ContentType getType() {
        return type;
    }

    public String getImageBase64() {
        return imageBase64;
    }

    public String getImageFormat() {
        return imageFormat;
    }

    public boolean hasImage() {
        var hasBase64 = imageBase64 != null && !imageBase64.isEmpty();
        return type == ContentType.IMAGE && (hasBase64 || imageRef != null);
    }

    public ai.core.media.MediaRef getImageRef() {
        return imageRef;
    }

    /** Image bytes already persisted by the caller; avoids carrying base64 through the message build. */
    public ToolCallResult withImageRef(ai.core.media.MediaRef imageRef) {
        this.type = ContentType.IMAGE;
        this.imageRef = imageRef;
        return this;
    }

    public ToolCallResult withImage(String base64, String format) {
        this.type = ContentType.IMAGE;
        this.imageBase64 = base64;
        this.imageFormat = format;
        return this;
    }

    public String toResultForLLM() {
        return switch (status) {
            case COMPLETED -> result;
            case PENDING -> formatPendingMessage();
            case WAITING_FOR_INPUT -> formatWaitingMessage();
            case WAIT_USER_APPROVAL -> "[WAIT_USER_APPROVAL] Tool '" + toolName + "' requires user approval.";
            case ASYNC_LAUNCHED -> result;
            case FAILED -> "Error: " + result;
        };
    }

    private String formatPendingMessage() {
        if (ownFollowUp && result != null) return result;
        var sb = new StringBuilder(160);
        sb.append("[ASYNC_TASK_STARTED] taskId=").append(taskId).append('\n');
        if (result != null) {
            sb.append(result).append('\n');
        }
        sb.append("The task is running asynchronously. Use 'async_task_output' tool to check progress or wait for completion.");
        return sb.toString();
    }

    private String formatWaitingMessage() {
        var sb = new StringBuilder(100);
        sb.append("[WAITING_FOR_INPUT] taskId=").append(taskId).append('\n');
        if (result != null) {
            sb.append(result).append('\n');
        }
        sb.append("Please ask the user to provide the required input.");
        return sb.toString();
    }


    public enum Status {
        COMPLETED,
        PENDING,
        WAITING_FOR_INPUT,
        WAIT_USER_APPROVAL,
        ASYNC_LAUNCHED,
        FAILED
    }

    public enum Severity {
        WARNING,
        ERROR
    }

    public enum ContentType {
        TEXT,
        IMAGE
    }
}
