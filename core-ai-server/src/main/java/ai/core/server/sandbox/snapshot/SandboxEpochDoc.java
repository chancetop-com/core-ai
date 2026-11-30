package ai.core.server.sandbox.snapshot;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * Per-session sandbox instance counter. Incremented on every sandbox acquire;
 * a capture whose recorded epoch no longer matches is stale and must be discarded.
 * The session id is the _id, so lookups never need a secondary index.
 *
 * @author xander
 */
public class SandboxEpochDoc {
    public String id;

    @NotNull
    public Long epoch;

    @NotNull
    public ZonedDateTime updatedAt;
}
