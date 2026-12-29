package ai.core.server.yearreview;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author Xander
 */
public class PgYearReviewSlotRow {
    @Column(name = "last_at")
    public ZonedDateTime lastAt;

    @Column(name = "messages")
    public Long messages;
}
