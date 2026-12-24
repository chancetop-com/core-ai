package ai.core.api.server.conversation;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * Response returned when forking a remote desktop conversation.
 *
 * @author xander
 */
public class ConversationForkSessionResponse {
    @NotNull
    @Property(name = "session_id")
    public String sessionId;

    @Property(name = "agent_id")
    public String agentId;

    @Property(name = "agent_name")
    public String agentName;

    @Property(name = "title")
    public String title;

    @NotNull
    @Property(name = "forked_from_session_id")
    public String forkedFromSessionId;

    @Property(name = "forked_from_message_seq")
    public Long forkedFromMessageSeq;

    @NotNull
    @Property(name = "truncated_active_turn")
    public Boolean truncatedActiveTurn = Boolean.FALSE;

    @NotNull
    @Property(name = "prompt_dispatched")
    public Boolean promptDispatched = Boolean.FALSE;

    @Property(name = "initial_command_id")
    public String initialCommandId;

    @NotNull
    @Property(name = "created")
    public Boolean created = Boolean.TRUE;

    @Property(name = "request_status")
    public String requestStatus;
}
