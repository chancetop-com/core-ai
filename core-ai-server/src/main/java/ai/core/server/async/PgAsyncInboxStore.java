package ai.core.server.async;

import ai.core.server.util.JsonSanitizer;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.util.List;

/**
 * PostgreSQL implementation of {@link AsyncInboxStore}.
 *
 * @author xander
 */
public class PgAsyncInboxStore implements AsyncInboxStore {
    public static final String DISPOSITION_QUARANTINED = "QUARANTINED";
    private static final String TABLE = "app.async_inbox";
    private static final String COLUMNS = "cluster_id, topic_name, partition_no, record_offset, business_user_id, "
            + "request_id, disposition, safe_error_code, payload_hash, payload_preview, recorded_at";

    private static AsyncInboxRecord toDomain(PgAsyncInboxRow row) {
        var record = new AsyncInboxRecord();
        record.clusterId = row.clusterId;
        record.topicName = row.topicName;
        record.partitionNo = row.partitionNo;
        record.recordOffset = row.recordOffset;
        record.businessUserId = row.businessUserId;
        record.requestId = row.requestId;
        record.disposition = row.disposition;
        record.safeErrorCode = row.safeErrorCode;
        record.payloadHash = row.payloadHash;
        record.payloadPreview = row.payloadPreview;
        record.recordedAt = row.recordedAt;
        return record;
    }

    @Inject
    public Database database;

    @Override
    public boolean insertIfAbsent(AsyncInboxRecord record) {
        return database.execute("INSERT INTO " + TABLE + " ("
                        + "cluster_id, topic_name, partition_no, record_offset, business_user_id, request_id, "
                        + "disposition, safe_error_code, payload_hash, payload_preview, recorded_at"
                        + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now()) "
                        + "ON CONFLICT (cluster_id, topic_name, partition_no, record_offset) DO NOTHING",
                record.clusterId,
                record.topicName,
                record.partitionNo,
                record.recordOffset,
                record.businessUserId,
                record.requestId,
                record.disposition,
                record.safeErrorCode,
                record.payloadHash,
                JsonSanitizer.text(record.payloadPreview)) > 0;
    }

    @Override
    public boolean exists(String clusterId, String topicName, int partitionNo, long recordOffset) {
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE
                        + " WHERE cluster_id = ? AND topic_name = ? AND partition_no = ? AND record_offset = ?",
                        PgAsyncCountRow.class, clusterId, topicName, partitionNo, recordOffset)
                .map(row -> row.total != null && row.total > 0)
                .orElse(Boolean.FALSE);
    }

    @Override
    public long countQuarantined() {
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE + " WHERE disposition = ?",
                        PgAsyncCountRow.class, DISPOSITION_QUARANTINED)
                .map(row -> row.total != null ? row.total : 0L)
                .orElse(0L);
    }

    @Override
    public List<AsyncInboxRecord> listQuarantined(int limit) {
        int effectiveLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        return database.select("SELECT " + COLUMNS + " FROM " + TABLE
                        + " WHERE disposition = ? ORDER BY recorded_at DESC LIMIT ?",
                        PgAsyncInboxRow.class, DISPOSITION_QUARANTINED, effectiveLimit)
                .stream().map(PgAsyncInboxStore::toDomain).toList();
    }
}
