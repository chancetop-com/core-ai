package ai.core.server;

import ai.core.server.trace.AnalyticsStatsStore;
import ai.core.server.trace.PgAnalyticsStatsStore;
import ai.core.server.trace.PgTraceAnalytics;
import ai.core.server.trace.PgTraceDailyStatsStore;
import ai.core.server.trace.PgTraceStore;
import ai.core.server.trace.TraceDailyStatsStore;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.service.PgTracePayloadRepository;
import ai.core.server.trace.service.TracePayloadRepository;
import core.framework.module.Module;

/**
 * Binds the trace stores before any module that injects them: analytics, API users, memory, For You and
 * the trace module itself all resolve their fields when they are loaded, so the bindings cannot live in
 * TraceModule.
 *
 * <p>Traces and the two rollup tables share the same PostgreSQL database, otherwise the daily job would
 * write rows the analytics screen never reads.
 *
 * @author stephen
 */
public class TraceStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(PgTraceAnalytics.class);
        bind(TraceStore.class, bind(PgTraceStore.class));
        bind(TraceDailyStatsStore.class, bind(PgTraceDailyStatsStore.class));
        bind(AnalyticsStatsStore.class, bind(PgAnalyticsStatsStore.class));
        bind(TracePayloadRepository.class, bind(PgTracePayloadRepository.class));
    }
}
