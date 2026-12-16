package ai.core.server.analytics;

import ai.core.server.trace.LlmModelMetricsRow;
import ai.core.server.trace.LlmThroughputRow;
import ai.core.server.trace.SpanStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * LLM operations metrics for the admin dashboard: call/token throughput per time bucket (RPM/TPM),
 * time spent inside LLM calls (TTFT / reasoning / answer streaming), and per-model latency, TTFT and
 * error metrics.
 * <p>
 * The source is the raw LLM spans, not the daily rollups: the rollups are day-granular and carry no
 * latency, and this view is about what the fleet is doing minute to minute. Spans are removed by the
 * trace retention window, so the window cannot extend past it.
 *
 * @author stephen
 */
public class LlmMetricsService {
    public static final int MAX_WINDOW_MINUTES = 7 * 24 * 60;
    // protects the dashboard from a minute-resolution query over a week (and the payload that follows)
    private static final int MAX_POINTS = 2000;
    private static final Duration MAX_WINDOW = Duration.ofMinutes(MAX_WINDOW_MINUTES);

    private static long value(Long value) {
        return value != null ? value : 0L;
    }

    private static double value(Double value) {
        return value != null ? value : 0.0;
    }

    private static Long round(Double value) {
        return value != null ? Math.round(value) : null;
    }

    @Inject
    SpanStore spanStore;

    public AnalyticsModels.LlmMetrics metrics(Integer minutes, Integer bucketMinutes, ZonedDateTime from, ZonedDateTime to) {
        ZonedDateTime start;
        ZonedDateTime end;
        if (from != null || to != null) {
            if (from == null || to == null) throw new BadRequestException("from and to must be provided together");
            if (!to.isAfter(from)) throw new BadRequestException("to must be after from");
            start = from;
            end = to;
        } else {
            int window = minutes == null ? 60 : minutes;
            if (window < 1 || window > MAX_WINDOW_MINUTES) {
                throw new BadRequestException("minutes must be between 1 and " + MAX_WINDOW_MINUTES);
            }
            end = ZonedDateTime.now();
            start = end.minusMinutes(window);
        }

        var duration = Duration.between(start, end);
        if (duration.compareTo(MAX_WINDOW) > 0) {
            throw new BadRequestException("window must be at most " + MAX_WINDOW_MINUTES + " minutes");
        }
        int window = (int) Math.max(1, (duration.toMillis() + 59_999) / 60_000);
        int bucket = bucketMinutes == null ? 1 : bucketMinutes;
        if (bucket < 1) throw new BadRequestException("bucketMinutes must be at least 1");
        bucket = Math.max(bucket, (window + MAX_POINTS - 1) / MAX_POINTS);
        if (bucket > window) bucket = window;

        return new AnalyticsModels.LlmMetrics(window, bucket,
            toPoints(spanStore.llmThroughput(start, end, bucket)),
            toModels(spanStore.llmModelMetrics(start, end)));
    }

    private List<AnalyticsModels.LlmThroughputPoint> toPoints(List<LlmThroughputRow> rows) {
        var points = new ArrayList<AnalyticsModels.LlmThroughputPoint>(rows.size());
        for (var row : rows) {
            points.add(new AnalyticsModels.LlmThroughputPoint(
                row.bucketStart != null ? row.bucketStart.toInstant().toString() : "",
                value(row.calls), value(row.errors),
                value(row.inputTokens), value(row.outputTokens), value(row.cachedTokens),
                value(row.costUsd),
                value(row.callMs), value(row.ttftMs), value(row.streamMs), value(row.thinkMs)));
        }
        return points;
    }

    private List<AnalyticsModels.LlmModelMetrics> toModels(List<LlmModelMetricsRow> rows) {
        var models = new ArrayList<AnalyticsModels.LlmModelMetrics>(rows.size());
        for (var row : rows) {
            models.add(new AnalyticsModels.LlmModelMetrics(
                row.model, value(row.calls), value(row.errors), value(row.callsWithTtft),
                value(row.inputTokens), value(row.outputTokens), value(row.cachedTokens), value(row.costUsd),
                round(row.avgTtftMs), round(row.p50TtftMs), round(row.p95TtftMs),
                round(row.avgDurationMs), round(row.p50DurationMs), round(row.p95DurationMs),
                row.avgOutputTokensPerSecond, row.p50OutputTokensPerSecond, row.p95OutputTokensPerSecond,
                value(row.callsWithDecode), row.avgTpotMs, row.p50TpotMs, row.p95TpotMs,
                value(row.totalDurationMs), value(row.totalTtftMs), value(row.totalStreamMs), value(row.totalThinkMs)));
        }
        return models;
    }
}
