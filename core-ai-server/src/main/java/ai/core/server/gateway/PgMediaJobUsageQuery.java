package ai.core.server.gateway;

import core.framework.db.Database;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Parameterized PostgreSQL aggregations over {@code app.media_jobs} for per-user usage reporting.
 *
 * @author xander
 */
final class PgMediaJobUsageQuery {
    private static final String TABLE = "app.media_jobs";
    private static final String UTC = "UTC";
    private static final String BUCKET_DAY = "day";
    private static final String BUCKET_HOUR = "hour";
    private static final String MEDIA_TYPE_IMAGE = "image";
    private static final String MEDIA_TYPE_VIDEO = "video";
    private static final String COST_SOURCE_UNAVAILABLE = "unavailable";
    private static final String JSON_NUMBER = "number";
    private static final String KEY_MEDIA_UNIT_TYPE = "mediaUnitType";
    private static final String KEY_MEDIA_UNITS = "mediaUnits";
    private static final String KEY_REQUESTED_COUNT = "requestedCount";
    private static final String KEY_REQUESTED_SECONDS = "requestedSeconds";
    private static final String KEY_COST_USD = "costUsd";
    private static final String KEY_REQUESTED_MODEL = "requestedModel";
    private static final String KEY_RESOLVED_MODEL = "resolvedModel";
    private static final String UNIT_IMAGE = "image";
    private static final String UNIT_SECOND = "second";
    private static final String EMPTY = "";
    private static final String UNKNOWN_MODEL = "unknown";

    static List<MediaJobStore.MediaUsageBucket> usageTrend(Database database, String userId,
                                                           ZonedDateTime from, ZonedDateTime to, boolean hourly) {
        var params = new ArrayList<Object>();
        var sql = new StringBuilder(1024);
        params.add(hourly ? BUCKET_HOUR : BUCKET_DAY);
        params.add(UTC);
        params.add(UTC);
        sql.append("SELECT (date_trunc(?, created_at AT TIME ZONE ?) AT TIME ZONE ?) AS bucket, ");
        appendImageJobs(sql, params);
        sql.append(" AS image_jobs, ");
        appendImageCount(sql, params);
        sql.append(" AS image_count, ");
        appendTypedCost(sql, params, true);
        sql.append(" AS image_cost_usd, ");
        appendTypedUnpriced(sql, params, true);
        sql.append(" AS image_unpriced_jobs, ");
        appendVideoJobs(sql, params);
        sql.append(" AS video_jobs, ");
        appendVideoSeconds(sql, params);
        sql.append(" AS video_seconds, ");
        appendVideoUnknownDuration(sql, params);
        sql.append(" AS video_unknown_duration_jobs, ");
        appendTypedCost(sql, params, false);
        sql.append(" AS video_cost_usd, ");
        appendTypedUnpriced(sql, params, false);
        sql.append(" AS video_unpriced_jobs FROM " + TABLE);
        appendWhereCompletedUserRange(sql, params, userId, from, to);
        sql.append(" GROUP BY 1 ORDER BY 1");

        return database.select(sql.toString(), PgMediaUsageBucketRow.class, params.toArray()).stream()
            .map(PgMediaJobUsageQuery::toBucket)
            .toList();
    }

    static List<MediaJobStore.MediaModelUsage> modelUsage(Database database, String userId,
                                                          ZonedDateTime from, ZonedDateTime to) {
        var params = new ArrayList<Object>();
        var sql = new StringBuilder(1024);
        params.add(MEDIA_TYPE_IMAGE);
        params.add(MEDIA_TYPE_IMAGE);
        params.add(MEDIA_TYPE_VIDEO);
        params.add(KEY_REQUESTED_MODEL);
        params.add(EMPTY);
        params.add(KEY_RESOLVED_MODEL);
        params.add(EMPTY);
        params.add(UNKNOWN_MODEL);
        sql.append("SELECT CASE WHEN media_type = ? THEN ? ELSE ? END AS media_type, "
            + "COALESCE(NULLIF(btrim(data ->> ?), ?), NULLIF(btrim(data ->> ?), ?), ?) AS model, "
            + "COUNT(*)::bigint AS job_count, ");
        appendImageCount(sql, params);
        sql.append(" AS image_count, ");
        appendVideoSeconds(sql, params);
        sql.append(" AS video_seconds, ");
        appendVideoUnknownDuration(sql, params);
        sql.append(" AS unknown_duration_jobs, ");
        appendCost(sql, params);
        sql.append(" AS cost_usd, ");
        appendUnpriced(sql, params);
        sql.append(" AS unpriced_jobs FROM " + TABLE);
        appendWhereCompletedUserRange(sql, params, userId, from, to);
        sql.append(" GROUP BY 1, 2 ORDER BY cost_usd DESC, job_count DESC, model ASC");

        return database.select(sql.toString(), PgMediaModelUsageRow.class, params.toArray()).stream()
            .map(PgMediaJobUsageQuery::toModel)
            .toList();
    }

    private static void appendWhereCompletedUserRange(StringBuilder sql, List<Object> params,
                                                      String userId, ZonedDateTime from, ZonedDateTime to) {
        params.add(userId);
        params.add(from);
        params.add(to);
        params.add(MEDIA_TYPE_IMAGE);
        params.add(MEDIA_TYPE_VIDEO);
        sql.append(" WHERE user_id = ? AND completed_at IS NOT NULL AND created_at >= ? AND created_at < ? "
            + "AND (media_type IS NULL OR media_type IN (?, ?))");
    }

    private static void appendImageJobs(StringBuilder sql, List<Object> params) {
        params.add(MEDIA_TYPE_IMAGE);
        sql.append("SUM(CASE WHEN media_type = ? THEN 1 ELSE 0 END)::bigint");
    }

    private static void appendVideoJobs(StringBuilder sql, List<Object> params) {
        params.add(MEDIA_TYPE_VIDEO);
        sql.append("SUM(CASE WHEN media_type IS NULL OR media_type = ? THEN 1 ELSE 0 END)::bigint");
    }

    private static void appendImageCount(StringBuilder sql, List<Object> params) {
        params.add(MEDIA_TYPE_IMAGE);
        params.add(KEY_MEDIA_UNIT_TYPE);
        params.add(UNIT_IMAGE);
        params.add(KEY_MEDIA_UNITS);
        params.add(JSON_NUMBER);
        params.add(KEY_MEDIA_UNITS);
        params.add(KEY_MEDIA_UNITS);
        params.add(KEY_REQUESTED_COUNT);
        params.add(JSON_NUMBER);
        params.add(KEY_REQUESTED_COUNT);
        params.add(KEY_REQUESTED_COUNT);
        sql.append("SUM(CASE WHEN media_type = ? THEN "
            + "CASE WHEN data ->> ? = ? AND jsonb_typeof(data -> ?) = ? AND (data ->> ?)::float8 > 0 "
            + "THEN GREATEST(ROUND((data ->> ?)::float8)::bigint, 1) "
            + "WHEN jsonb_typeof(data -> ?) = ? AND (data ->> ?)::float8 > 0 "
            + "THEN GREATEST(ROUND((data ->> ?)::float8)::bigint, 1) "
            + "ELSE 1 END ELSE 0 END)::bigint");
    }

    private static void appendVideoSeconds(StringBuilder sql, List<Object> params) {
        params.add(MEDIA_TYPE_VIDEO);
        params.add(KEY_MEDIA_UNIT_TYPE);
        params.add(UNIT_SECOND);
        params.add(KEY_MEDIA_UNITS);
        params.add(JSON_NUMBER);
        params.add(KEY_MEDIA_UNITS);
        params.add(KEY_MEDIA_UNITS);
        params.add(KEY_REQUESTED_SECONDS);
        params.add(JSON_NUMBER);
        params.add(KEY_REQUESTED_SECONDS);
        params.add(KEY_REQUESTED_SECONDS);
        sql.append("SUM(CASE WHEN media_type IS NULL OR media_type = ? THEN "
            + "CASE WHEN data ->> ? = ? AND jsonb_typeof(data -> ?) = ? AND (data ->> ?)::float8 > 0 "
            + "THEN (data ->> ?)::float8 "
            + "WHEN jsonb_typeof(data -> ?) = ? AND (data ->> ?)::float8 > 0 "
            + "THEN (data ->> ?)::float8 "
            + "ELSE 0 END ELSE 0 END)");
    }

    private static void appendVideoUnknownDuration(StringBuilder sql, List<Object> params) {
        params.add(MEDIA_TYPE_VIDEO);
        params.add(KEY_MEDIA_UNIT_TYPE);
        params.add(UNIT_SECOND);
        params.add(KEY_MEDIA_UNITS);
        params.add(JSON_NUMBER);
        params.add(KEY_MEDIA_UNITS);
        params.add(KEY_REQUESTED_SECONDS);
        params.add(JSON_NUMBER);
        params.add(KEY_REQUESTED_SECONDS);
        sql.append("SUM(CASE WHEN media_type IS NULL OR media_type = ? THEN "
            + "CASE WHEN (data ->> ? = ? AND jsonb_typeof(data -> ?) = ? AND (data ->> ?)::float8 > 0) "
            + "OR (jsonb_typeof(data -> ?) = ? AND (data ->> ?)::float8 > 0) "
            + "THEN 0 ELSE 1 END ELSE 0 END)::bigint");
    }

    private static void appendTypedCost(StringBuilder sql, List<Object> params, boolean image) {
        params.add(image ? MEDIA_TYPE_IMAGE : MEDIA_TYPE_VIDEO);
        params.add(COST_SOURCE_UNAVAILABLE);
        params.add(KEY_COST_USD);
        params.add(JSON_NUMBER);
        params.add(KEY_COST_USD);
        var typeGuard = image ? "media_type = ?" : "(media_type IS NULL OR media_type = ?)";
        sql.append("SUM(CASE WHEN ").append(typeGuard)
            .append(" AND cost_source IS DISTINCT FROM ? AND jsonb_typeof(data -> ?) = ? "
                + "THEN (data ->> ?)::float8 ELSE 0 END)");
    }

    private static void appendTypedUnpriced(StringBuilder sql, List<Object> params, boolean image) {
        params.add(image ? MEDIA_TYPE_IMAGE : MEDIA_TYPE_VIDEO);
        params.add(COST_SOURCE_UNAVAILABLE);
        params.add(KEY_COST_USD);
        params.add(JSON_NUMBER);
        var typeGuard = image ? "media_type = ?" : "(media_type IS NULL OR media_type = ?)";
        sql.append("SUM(CASE WHEN ").append(typeGuard)
            .append(" AND (cost_source = ? OR jsonb_typeof(data -> ?) IS DISTINCT FROM ?) "
                + "THEN 1 ELSE 0 END)::bigint");
    }

    private static void appendCost(StringBuilder sql, List<Object> params) {
        params.add(COST_SOURCE_UNAVAILABLE);
        params.add(KEY_COST_USD);
        params.add(JSON_NUMBER);
        params.add(KEY_COST_USD);
        sql.append("SUM(CASE WHEN cost_source IS DISTINCT FROM ? AND jsonb_typeof(data -> ?) = ? "
            + "THEN (data ->> ?)::float8 ELSE 0 END)");
    }

    private static void appendUnpriced(StringBuilder sql, List<Object> params) {
        params.add(COST_SOURCE_UNAVAILABLE);
        params.add(KEY_COST_USD);
        params.add(JSON_NUMBER);
        sql.append("SUM(CASE WHEN cost_source = ? OR jsonb_typeof(data -> ?) IS DISTINCT FROM ? "
            + "THEN 1 ELSE 0 END)::bigint");
    }

    private static MediaJobStore.MediaUsageBucket toBucket(PgMediaUsageBucketRow row) {
        return new MediaJobStore.MediaUsageBucket(
            row.bucket,
            value(row.imageJobs),
            value(row.imageCount),
            value(row.imageCostUsd),
            value(row.imageUnpricedJobs),
            value(row.videoJobs),
            value(row.videoSeconds),
            value(row.videoUnknownDurationJobs),
            value(row.videoCostUsd),
            value(row.videoUnpricedJobs)
        );
    }

    private static MediaJobStore.MediaModelUsage toModel(PgMediaModelUsageRow row) {
        return new MediaJobStore.MediaModelUsage(
            row.mediaType,
            row.model,
            value(row.jobCount),
            value(row.imageCount),
            value(row.videoSeconds),
            value(row.unknownDurationJobs),
            value(row.costUsd),
            value(row.unpricedJobs)
        );
    }

    private static long value(Long v) {
        return v == null ? 0L : v;
    }

    private static double value(Double v) {
        return v == null ? 0.0 : v;
    }

    private PgMediaJobUsageQuery() {
    }
}
