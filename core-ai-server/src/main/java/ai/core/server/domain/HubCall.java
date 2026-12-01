package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Audit record of one Hub execution (kind: {@code mcp_tool} / {@code api_tool} / {@code agent} /
 * {@code sandbox_tool} / {@code dataset} / {@code media} / {@code decision}). Full arguments/results
 * are never stored (they may contain sensitive data) — only a sha256 hash and a truncated preview.
 * {@code target} is the qualified name ({@code server/tool} or {@code app/service/operation}) or the
 * requested model of a gateway call, {@code group} the owning server/app (or media family) and
 * {@code name} the executed tool/operation name.
 * <p>
 * An agent run additionally records the A2A {@code task_id} of the turn, the {@code context_id}
 * that continues the conversation, and the token usage of the turn when it finished in-band.
 * <p>
 * A sandbox hub call ({@code kind=sandbox_tool}) records the sandbox it came from
 * ({@code sandbox_id}) and the kind of capability it reached ({@code tool_kind}).
 *
 * @author stephen
 */
public class HubCall {
    public String id;

    @NotNull
    public String kind;

    @NotNull
    public String userId;

    public String userType;

    public String source;

    public String target;

    public String refId;

    public String group;

    public String name;

    public String sandboxId;

    public String toolKind;

    public String sessionId;

    public String argsHash;

    public String argsPreview;

    public Boolean success;

    public Boolean isError;

    public Integer statusCode;

    public Long durationMs;

    public Integer outputBytes;

    public String errorMessage;

    public String taskId;

    public String contextId;

    public Long inputTokens;

    public Long outputTokens;

    @NotNull
    public ZonedDateTime createdAt;

    public Boolean aggregated;

    public String jobId;

    public Long callCount;

    public Long successCount;

    public Long errorCount;

    public Long minDurationMs;

    public Long maxDurationMs;

    public Long avgDurationMs;

    public ZonedDateTime firstCallAt;

    public ZonedDateTime lastCallAt;

    public String jobTraceId;

    public List<HubCallErrorSample> errorSamples;
}
