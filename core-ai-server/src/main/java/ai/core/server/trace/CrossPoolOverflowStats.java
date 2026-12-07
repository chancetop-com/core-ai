package ai.core.server.trace;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Cross-pool overflow activity read from persisted traces: how many calls were served by an overflow pool
 * inside a window, and why.
 *
 * @author stephen
 */
public record CrossPoolOverflowStats(long count, ZonedDateTime lastOverflowAt, List<ReasonCount> byReason) {
    public record ReasonCount(String reason, long count) {
    }
}
