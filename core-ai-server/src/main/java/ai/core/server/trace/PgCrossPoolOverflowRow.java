package ai.core.server.trace;

import core.framework.db.Column;

/**
 * One fallback reason's overflow count inside a window, read from the traces table.
 *
 * @author stephen
 */
public class PgCrossPoolOverflowRow {
    @Column(name = "fallback_reason")
    public String fallbackReason;

    @Column(name = "overflow_count")
    public Long overflowCount;
}
