package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * The last platform-side address a user talked from on a channel — for QQ that is the
 * {@code qqbot:c2c:<openid>} the inbound message carried. It is what makes a proactive send
 * targetable without asking the user to know their own platform id.
 *
 * @author stephen
 */
public class UserChannelTarget {
    public static String idOf(String userId, String channelId) {
        return userId + "|" + channelId;
    }

    /** deterministic: one row per (user, channel), replaced in place */
    public String id;

    @NotNull
    public String userId;

    @NotNull
    public String channelId;

    @NotNull
    public String recipient;

    public ZonedDateTime updatedAt;
}
