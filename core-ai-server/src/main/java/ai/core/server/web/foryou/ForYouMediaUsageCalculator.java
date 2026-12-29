package ai.core.server.web.foryou;

import ai.core.server.gateway.MediaJobStore;
import ai.core.server.gateway.MediaJobStore.MediaModelUsage;
import ai.core.server.gateway.MediaJobStore.MediaUsageBucket;
import ai.core.server.web.foryou.ForYouService.MediaBucketItem;
import ai.core.server.web.foryou.ForYouService.MediaModelUsageItem;
import ai.core.server.web.foryou.ForYouService.MediaUsageData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Aggregates per-user image and video generation usage from {@link MediaJobStore} for the For You dashboard.
 *
 * @author xander
 */
final class ForYouMediaUsageCalculator {
    private static final Logger LOGGER = LoggerFactory.getLogger(ForYouMediaUsageCalculator.class);
    private static final ZoneId UTC = ZoneId.of("UTC");

    private static double roundCost(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private static double roundSeconds(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private final MediaJobStore mediaJobStore;

    ForYouMediaUsageCalculator(MediaJobStore mediaJobStore) {
        this.mediaJobStore = mediaJobStore;
    }

    MediaUsageData compute(String userId, LocalDate from, LocalDate to) {
        if (from.isAfter(to)) return MediaUsageData.empty();
        if (mediaJobStore == null) return MediaUsageData.unavailable();

        ZonedDateTime start = from.atStartOfDay(UTC);
        ZonedDateTime end = to.plusDays(1).atStartOfDay(UTC);
        boolean singleDay = from.equals(to);
        try {
            var rows = mediaJobStore.usageTrend(userId, start, end, singleDay);
            if (!hasActivity(rows)) return MediaUsageData.empty();
            var models = mediaJobStore.modelUsage(userId, start, end);
            return singleDay
                ? buildSingleDay(from, rows, models)
                : buildMultiDay(from, to, rows, models);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to aggregate media usage, userId={}", userId, e);
            return MediaUsageData.unavailable();
        }
    }

    private boolean hasActivity(List<MediaUsageBucket> rows) {
        if (rows == null || rows.isEmpty()) return false;
        for (var row : rows) {
            if (row.imageJobs() > 0 || row.videoJobs() > 0) return true;
        }
        return false;
    }

    private MediaUsageData buildSingleDay(LocalDate day, List<MediaUsageBucket> rows, List<MediaModelUsage> models) {
        Map<ZonedDateTime, Accumulator> hourlyMap = new TreeMap<>();
        ZonedDateTime start = day.atStartOfDay(UTC);
        for (int h = 0; h < 24; h++) {
            hourlyMap.put(start.plusHours(h), new Accumulator());
        }
        var dayAcc = new Accumulator();
        for (var row : rows) {
            if (row.bucket() == null) continue;
            var hour = row.bucket().withZoneSameInstant(UTC).truncatedTo(ChronoUnit.HOURS);
            var hourAcc = hourlyMap.get(hour);
            if (hourAcc == null) continue;
            hourAcc.add(row);
            dayAcc.add(row);
        }

        var hourly = new ArrayList<MediaBucketItem>(24);
        for (var entry : hourlyMap.entrySet()) {
            hourly.add(toBucketItem(entry.getKey().toInstant().toString(), entry.getValue()));
        }
        var data = buildSummary(dayAcc);
        data.daily = List.of(toBucketItem(day.toString(), dayAcc));
        data.hourly = hourly;
        data.models = toModelItems(models);
        return data;
    }

    private MediaUsageData buildMultiDay(LocalDate from, LocalDate to, List<MediaUsageBucket> rows,
                                         List<MediaModelUsage> models) {
        Map<LocalDate, Accumulator> dailyMap = new TreeMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            dailyMap.put(d, new Accumulator());
        }
        var totalAcc = new Accumulator();
        for (var row : rows) {
            if (row.bucket() == null) continue;
            LocalDate date = row.bucket().withZoneSameInstant(UTC).toLocalDate();
            var dayAcc = dailyMap.get(date);
            if (dayAcc == null) continue;
            dayAcc.add(row);
            totalAcc.add(row);
        }

        var daily = new ArrayList<MediaBucketItem>(dailyMap.size());
        for (var entry : dailyMap.entrySet()) {
            daily.add(toBucketItem(entry.getKey().toString(), entry.getValue()));
        }
        var data = buildSummary(totalAcc);
        data.daily = daily;
        data.hourly = List.of();
        data.models = toModelItems(models);
        return data;
    }

    private MediaUsageData buildSummary(Accumulator acc) {
        var data = new MediaUsageData();
        data.available = true;
        data.imageJobs = acc.imageJobs;
        data.imageCount = acc.imageCount;
        data.imageCostUsd = roundCost(acc.imageCostUsd);
        data.imageUnpricedJobs = acc.imageUnpricedJobs;
        data.videoJobs = acc.videoJobs;
        data.videoSeconds = roundSeconds(acc.videoSeconds);
        data.videoUnknownDurationJobs = acc.videoUnknownDurationJobs;
        data.videoCostUsd = roundCost(acc.videoCostUsd);
        data.videoUnpricedJobs = acc.videoUnpricedJobs;
        data.totalCostUsd = roundCost(acc.imageCostUsd + acc.videoCostUsd);
        return data;
    }

    private MediaBucketItem toBucketItem(String bucket, Accumulator acc) {
        var item = new MediaBucketItem();
        item.bucket = bucket;
        item.imageJobs = acc.imageJobs;
        item.imageCount = acc.imageCount;
        item.imageCostUsd = roundCost(acc.imageCostUsd);
        item.imageUnpricedJobs = acc.imageUnpricedJobs;
        item.videoJobs = acc.videoJobs;
        item.videoSeconds = roundSeconds(acc.videoSeconds);
        item.videoUnknownDurationJobs = acc.videoUnknownDurationJobs;
        item.videoCostUsd = roundCost(acc.videoCostUsd);
        item.videoUnpricedJobs = acc.videoUnpricedJobs;
        item.totalCostUsd = roundCost(acc.imageCostUsd + acc.videoCostUsd);
        return item;
    }

    private List<MediaModelUsageItem> toModelItems(List<MediaModelUsage> rows) {
        if (rows == null || rows.isEmpty()) return List.of();
        var items = new ArrayList<MediaModelUsageItem>(rows.size());
        for (var row : rows) {
            if (row.jobCount() <= 0) continue;
            var item = new MediaModelUsageItem();
            item.model = row.model() == null || row.model().isBlank() ? "unknown" : row.model();
            item.mediaType = "image".equals(row.mediaType()) ? "image" : "video";
            item.jobCount = row.jobCount();
            item.imageCount = row.imageCount();
            item.videoSeconds = roundSeconds(row.videoSeconds());
            item.unknownDurationJobs = row.unknownDurationJobs();
            item.costUsd = roundCost(row.costUsd());
            item.unpricedJobs = row.unpricedJobs();
            items.add(item);
        }
        return items;
    }

    private static final class Accumulator {
        long imageJobs;
        long imageCount;
        double imageCostUsd;
        long imageUnpricedJobs;
        long videoJobs;
        double videoSeconds;
        long videoUnknownDurationJobs;
        double videoCostUsd;
        long videoUnpricedJobs;

        void add(MediaUsageBucket row) {
            imageJobs += row.imageJobs();
            imageCount += row.imageCount();
            imageCostUsd += row.imageCostUsd();
            imageUnpricedJobs += row.imageUnpricedJobs();
            videoJobs += row.videoJobs();
            videoSeconds += row.videoSeconds();
            videoUnknownDurationJobs += row.videoUnknownDurationJobs();
            videoCostUsd += row.videoCostUsd();
            videoUnpricedJobs += row.videoUnpricedJobs();
        }
    }
}
