package ai.core.api.server.conversation;

import core.framework.api.json.Property;
import core.framework.api.validate.NotBlank;
import core.framework.api.validate.NotNull;

/**
 * Idempotent request for forking a remote desktop conversation.
 *
 * @author xander
 */
public class ConversationForkSessionRequest {
    @NotNull
    @NotBlank
    @Property(name = "client_request_id")
    public String clientRequestId;

    @Property(name = "up_to_message_seq")
    public Long upToMessageSeq;

    @Property(name = "target_agent_id")
    public String targetAgentId;

    @Property(name = "detach_agent")
    public Boolean detachAgent;

    @Property(name = "title")
    public String title;

    @Property(name = "prompt")
    public String prompt;
}
