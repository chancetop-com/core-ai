package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * Lightweight read-side counters maintained by the skill hub endpoints
 * (fire-and-forget {@code $inc}); not an audit trail.
 *
 * @author stephen
 */
public class SkillStats {
    public Integer pullCount;

    public Integer showCount;

    public ZonedDateTime lastPulledAt;
}
