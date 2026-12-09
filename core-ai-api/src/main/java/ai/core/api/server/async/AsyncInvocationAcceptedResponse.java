package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * Response returned when an asynchronous invocation is accepted or deduplicated.
 *
 * @author xander
 */
public class AsyncInvocationAcceptedResponse {
    @NotNull
    @Property(name = "invocation_id")
    public String invocationId;

    @NotNull
    @Property(name = "request_id")
    public String requestId;

    @Property(name = "run_id")
    public String runId;

    @NotNull
    @Property(name = "status")
    public AsyncInvocationStatus status;

    @NotNull
    @Property(name = "notify_mode")
    public AsyncNotifyMode notifyMode;

    @NotNull
    @Property(name = "deduplicated")
    public Boolean deduplicated;
}
