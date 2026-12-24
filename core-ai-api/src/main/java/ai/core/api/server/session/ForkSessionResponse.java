package ai.core.api.server.session;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * Response returned immediately after creating a forked session.
 *
 * @author xander
 */
public class ForkSessionResponse {
    @NotNull
    @Property(name = "session_id")
    public String sessionId;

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
}
