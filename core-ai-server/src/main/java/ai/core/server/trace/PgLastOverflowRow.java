package ai.core.server.trace;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class PgLastOverflowRow {
    @Column(name = "last_overflow_at")
    public ZonedDateTime lastOverflowAt;
}
