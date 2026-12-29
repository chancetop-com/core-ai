package ai.core.server.web.foryou;

import ai.core.server.gateway.MediaJobStore;
import ai.core.server.trace.AnalyticsStatsStore;
import ai.core.server.trace.TraceDailyStatsStore;
import ai.core.server.trace.TraceQuery;
import ai.core.server.trace.TraceStore;
import ai.core.server.web.foryou.ForYouService.DailyUsageItem;
import ai.core.server.web.foryou.ForYouService.HourlyUsageItem;
import ai.core.server.web.foryou.ForYouService.MediaUsageData;
import ai.core.server.web.foryou.ForYouService.ModelUsageItem;
import ai.core.server.web.foryou.ForYouService.TokenUsageData;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Aggregates daily, hourly, and per-model token usage for the For You dashboard.
 *
 * @author xander
 */
final class ForYouTokenUsageCalculator {
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final String UNKNOWN_MODEL = "unknown";

    private final TraceStore traceStore;
    private final TraceDailyStatsStore dailyStatsStore;
    private final AnalyticsStatsStore analyticsStatsStore;
    private final ForYouMediaUsageCalculator mediaCalculator;

    ForYouTokenUsageCalculator(TraceStore traceStore, TraceDailyStatsStore dailyStatsStore,
                               AnalyticsStatsStore analyticsStatsStore, MediaJobStore mediaJobStore) {
        this.traceStore = traceStore;
        this.dailyStatsStore = dailyStatsStore;
        this.analyticsStatsStore = analyticsStatsStore;
        this.mediaCalculator = new ForYouMediaUsageCalculator(mediaJobStore);
    }

    TokenUsageData compute(String userId, String range, String fromDate, String toDate, LocalDate today) {
        DateRange dateRange = resolveDateRange(range, fromDate, toDate, today);
        if (dateRange.from.isAfter(dateRange.to)) {
            return emptyUsage();
        }

        Map<LocalDate, UsageBucket> dailyMap = new TreeMap<>();
        for (LocalDate d = dateRange.from; !d.isAfter(dateRange.to); d = d.plusDays(1)) {
            dailyMap.put(d, new UsageBucket());
        }
        Map<String, ModelUsageItem> models = new HashMap<>();
        boolean singleDay = dateRange.from.equals(dateRange.to);
        Map<ZonedDateTime, UsageBucket> todayHourlyMap = singleDay && dateRange.from.equals(today)
            ? initHourlyMap(today) : null;

        boolean includeToday = !dateRange.from.isAfter(today) && !dateRange.to.isBefore(today);
        if (includeToday) {
            accumulateFromTraces(dailyMap, todayHourlyMap, models, userId,
                today.atStartOfDay(UTC), today.plusDays(1).atStartOfDay(UTC));
        }

        LocalDate historicalEnd = dateRange.to.isBefore(today) ? dateRange.to : today.minusDays(1);
        if (!dateRange.from.isAfter(historicalEnd)) {
            accumulateFromStats(dailyMap, userId, dateRange.from, historicalEnd);
            accumulateModelsFromStats(models, userId, dateRange.from, historicalEnd);
        }

        var data = buildResult(dailyMap);
        data.hourly = resolveHourly(userId, dateRange, today, todayHourlyMap, data);
        data.models = rankModels(models);
        data.media = mediaCalculator.compute(userId, dateRange.from, dateRange.to);
        return data;
    }

    private TokenUsageData emptyUsage() {
        var data = new TokenUsageData();
        data.daily = List.of();
        data.hourly = List.of();
        data.models = List.of();
        data.media = MediaUsageData.empty();
        return data;
    }

    private List<HourlyUsageItem> resolveHourly(String userId, DateRange dateRange, LocalDate today,
                                                Map<ZonedDateTime, UsageBucket> todayHourlyMap,
                                                TokenUsageData data) {
        if (!dateRange.from.equals(dateRange.to)) return List.of();
        if (todayHourlyMap != null) return buildHourlyResult(todayHourlyMap);
        if (dateRange.from.isAfter(today)) return buildHourlyResult(initHourlyMap(dateRange.from));

        ZonedDateTime dayStart = dateRange.from.atStartOfDay(UTC);
        ZonedDateTime dayEnd = dateRange.from.plusDays(1).atStartOfDay(UTC);
        var rows = traceStore.userHourlyTrend(userId, dayStart, dayEnd);
        if (rows.isEmpty() && (data.totalTokens > 0 || data.totalCostUsd > 0.0)) {
            return List.of();
        }
        var hourlyMap = initHourlyMap(dateRange.from);
        for (var row : rows) {
            if (row.bucket == null) continue;
            var hour = row.bucket.withZoneSameInstant(UTC).truncatedTo(ChronoUnit.HOURS);
            var bucket = hourlyMap.get(hour);
            if (bucket == null) continue;
            long input = row.inputTokens != null ? row.inputTokens : 0L;
            long output = row.outputTokens != null ? row.outputTokens : 0L;
            addUsage(bucket, input, output, input + output,
                row.cachedTokens != null ? row.cachedTokens : 0L,
                row.costUsd != null ? row.costUsd : 0.0);
        }
        return buildHourlyResult(hourlyMap);
    }

    private void accumulateFromTraces(Map<LocalDate, UsageBucket> dailyMap, Map<ZonedDateTime, UsageBucket> hourlyMap,
                                      Map<String, ModelUsageItem> models, String userId,
                                      ZonedDateTime start, ZonedDateTime end) {
        var query = new TraceQuery();
        query.userId = userId;
        query.startFrom = start;
        query.startBefore = end;
        for (var trace : traceStore.list(query)) {
            if (trace.startedAt == null) continue;
            var startedUtc = trace.startedAt.withZoneSameInstant(UTC);
            var daily = dailyMap.computeIfAbsent(startedUtc.toLocalDate(), d -> new UsageBucket());

            long input = trace.inputTokens != null ? trace.inputTokens : 0;
            long output = trace.outputTokens != null ? trace.outputTokens : 0;
            long cached = trace.cachedTokens != null ? trace.cachedTokens : 0;
            double cost = trace.costUsd != null ? trace.costUsd : 0;
            long total = trace.totalTokens != null ? trace.totalTokens : (input + output);

            addUsage(daily, input, output, total, cached, cost);
            if (hourlyMap != null) {
                var hourly = hourlyMap.get(startedUtc.truncatedTo(ChronoUnit.HOURS));
                if (hourly != null) {
                    addUsage(hourly, input, output, total, cached, cost);
                }
            }

            var model = modelUsage(models, trace.model);
            model.callCount++;
            model.inputTokens += input;
            model.outputTokens += output;
            model.cachedTokens += cached;
            model.costUsd += cost;
        }
    }

    private void accumulateFromStats(Map<LocalDate, UsageBucket> dailyMap, String userId,
                                     LocalDate from, LocalDate to) {
        for (var row : dailyStatsStore.dailyUsage(userId, from.atStartOfDay(UTC), to.atStartOfDay(UTC))) {
            if (row.date == null) continue;
            LocalDate date = row.date.withZoneSameInstant(UTC).toLocalDate();
            var daily = dailyMap.computeIfAbsent(date, k -> new UsageBucket());
            addUsage(daily,
                row.inputTokens != null ? row.inputTokens : 0L,
                row.outputTokens != null ? row.outputTokens : 0L,
                row.totalTokens != null ? row.totalTokens : 0L,
                row.cachedTokens != null ? row.cachedTokens : 0L,
                row.costUsd != null ? row.costUsd : 0.0);
        }
    }

    private void accumulateModelsFromStats(Map<String, ModelUsageItem> models, String userId,
                                           LocalDate from, LocalDate to) {
        for (var row : analyticsStatsStore.modelUsage(userId, from.atStartOfDay(UTC), to.atStartOfDay(UTC))) {
            var model = modelUsage(models, row.key);
            model.callCount += row.callCount != null ? row.callCount : 0L;
            model.inputTokens += row.inputTokens != null ? row.inputTokens : 0L;
            model.outputTokens += row.outputTokens != null ? row.outputTokens : 0L;
            model.cachedTokens += row.cachedTokens != null ? row.cachedTokens : 0L;
            model.costUsd += row.costUsd != null ? row.costUsd : 0.0;
        }
    }

    private void addUsage(UsageBucket bucket, long input, long output, long total, long cached, double cost) {
        bucket.inputTokens += input;
        bucket.outputTokens += output;
        bucket.totalTokens += total;
        bucket.cachedTokens += cached;
        bucket.costUsd += cost;
    }

    private Map<ZonedDateTime, UsageBucket> initHourlyMap(LocalDate date) {
        Map<ZonedDateTime, UsageBucket> map = new TreeMap<>();
        ZonedDateTime start = date.atStartOfDay(UTC);
        for (int h = 0; h < 24; h++) {
            map.put(start.plusHours(h), new UsageBucket());
        }
        return map;
    }

    private ModelUsageItem modelUsage(Map<String, ModelUsageItem> models, String name) {
        return models.computeIfAbsent(name == null || name.isBlank() ? UNKNOWN_MODEL : name, key -> {
            var item = new ModelUsageItem();
            item.model = key;
            return item;
        });
    }

    private List<ModelUsageItem> rankModels(Map<String, ModelUsageItem> models) {
        var ranked = new ArrayList<ModelUsageItem>(models.size());
        for (var item : models.values()) {
            item.totalTokens = item.inputTokens + item.outputTokens;
            item.costUsd = Math.round(item.costUsd * 10000.0) / 10000.0;
            if (item.totalTokens > 0 || item.costUsd > 0) ranked.add(item);
        }
        ranked.sort(Comparator.comparingLong((ModelUsageItem item) -> item.totalTokens).reversed()
            .thenComparing(item -> item.model));
        return ranked;
    }

    private DateRange resolveDateRange(String range, String fromDate, String toDate, LocalDate today) {
        if (fromDate != null && toDate != null && !fromDate.isBlank() && !toDate.isBlank()) {
            return new DateRange(LocalDate.parse(fromDate), LocalDate.parse(toDate));
        }
        String effectiveRange = range != null ? range : "7d";
        return switch (effectiveRange) {
            case "today" -> new DateRange(today, today);
            case "yesterday" -> {
                LocalDate yesterday = today.minusDays(1);
                yield new DateRange(yesterday, yesterday);
            }
            case "30d" -> new DateRange(today.minusDays(29), today);
            default -> new DateRange(today.minusDays(6), today);
        };
    }

    private TokenUsageData buildResult(Map<LocalDate, UsageBucket> dailyMap) {
        long totalInput = 0;
        long totalOutput = 0;
        long totalCached = 0;
        double totalCost = 0;

        var data = new TokenUsageData();
        data.daily = new ArrayList<>(dailyMap.size());
        for (var entry : dailyMap.entrySet()) {
            var d = entry.getValue();
            var item = new DailyUsageItem();
            item.date = entry.getKey().toString();
            item.inputTokens = d.inputTokens;
            item.outputTokens = d.outputTokens;
            item.totalTokens = d.totalTokens;
            item.cachedTokens = d.cachedTokens;
            item.costUsd = Math.round(d.costUsd * 10000.0) / 10000.0;
            data.daily.add(item);

            totalInput += d.inputTokens;
            totalOutput += d.outputTokens;
            totalCached += d.cachedTokens;
            totalCost += d.costUsd;
        }

        data.totalInputTokens = totalInput;
        data.totalOutputTokens = totalOutput;
        data.totalTokens = totalInput + totalOutput;
        data.totalCachedTokens = totalCached;
        data.totalCostUsd = Math.round(totalCost * 10000.0) / 10000.0;
        return data;
    }

    private List<HourlyUsageItem> buildHourlyResult(Map<ZonedDateTime, UsageBucket> hourlyMap) {
        var result = new ArrayList<HourlyUsageItem>(hourlyMap.size());
        for (var entry : hourlyMap.entrySet()) {
            var d = entry.getValue();
            var item = new HourlyUsageItem();
            item.hour = entry.getKey().toInstant().toString();
            item.inputTokens = d.inputTokens;
            item.outputTokens = d.outputTokens;
            item.totalTokens = d.totalTokens;
            item.cachedTokens = d.cachedTokens;
            item.costUsd = Math.round(d.costUsd * 10000.0) / 10000.0;
            result.add(item);
        }
        return result;
    }

    private record DateRange(LocalDate from, LocalDate to) {
    }

    private static final class UsageBucket {
        long inputTokens;
        long outputTokens;
        long totalTokens;
        long cachedTokens;
        double costUsd;
    }
}
