package ai.core.server.trace.maintenance;

import ai.core.server.trace.domain.Trace;

import java.util.List;

/**
 * Package-private static helpers for trace maintenance operations.
 *
 * @author stephen
 */
final class TraceMaintenanceHelper {
    static List<String> extractTraceIds(List<Trace> traces) {
        return traces.stream()
                .map(t -> t.traceId)
                .filter(id -> id != null && !id.isEmpty())
                .toList();
    }

    private TraceMaintenanceHelper() {
    }
}
