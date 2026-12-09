package ai.core.server.async;

import ai.core.api.server.async.AsyncAttachmentRef;
import ai.core.server.domain.AgentDefinition;

import java.util.List;

/**
 * Frozen execution snapshot stored in {@code app.async_invocation.dispatch_payload} while an
 * invocation is queued or running, and cleared when it reaches a terminal state.
 *
 * @author xander
 */
public class AsyncDispatchPayload {
    public AgentDefinition definition;
    public String input;
    public List<AsyncAttachmentRef> attachments;
    public Integer timeoutSeconds;
}
