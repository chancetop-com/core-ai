package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * A notice the platform pushed to a user on one of their channels, kept so the conversation it points
 * at can still be found afterwards. The row is what makes a reply answerable: the notice itself is
 * already out of the platform's hands (it lives in the user's QQ/WeChat), and nothing else records
 * that the receiving side ever saw it.
 *
 * <p>"Answered" is not a judgement about the reply: any inbound message from the same channel and
 * address counts, so no model has to tell a real answer from an unrelated question.
 *
 * @author stephen
 */
public class SessionNotice {
    /** First kind of notice there is; scheduled-task results and cost alerts can reuse the collection. */
    public static final String KIND_SESSION_COMPLETION = "session_completion";

    public String id;

    /** The session's owner — the only user who may be told about it. */
    @NotNull
    public String userId;

    @NotNull
    public String channelId;

    /** Platform-side address the notice went to ({@code qqbot:c2c:<openid>}). */
    @NotNull
    public String recipient;

    @NotNull
    public String kind;

    /** The conversation the notice is about, as {@code read_session} addresses it. */
    @NotNull
    public String sessionId;

    public String agentId;

    public String title;

    /** What the user was told, short enough to quote back into a prompt. */
    public String summary;

    @NotNull
    public Boolean answered = Boolean.FALSE;

    public ZonedDateTime answeredAt;

    public ZonedDateTime createdAt;
}
