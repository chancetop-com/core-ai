package ai.core.server.yearreview;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author Xander
 */
public class PgYearReviewRecordsRow {
    @Column(name = "first_at")
    public ZonedDateTime firstAt;
}
