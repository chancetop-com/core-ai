package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Holds one share generation per session, using the session id as the immutable primary key.
 *
 * @author Xander
 */
public class SessionShare {
    @NotNull
    public String id;

    public String sessionId;

    @NotNull
    public String ownerUserId;

    @NotNull
    public String token;

    public String title;

    @NotNull
    public Long maxMessageSeq;

    @NotNull
    public Long messageCount;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime expiresAt;

    public ZonedDateTime revokedAt;

    @NotNull
    public List<String> traceIds;

    @NotNull
    public List<SessionShareFile> files;

    public Boolean allowFork;
}
