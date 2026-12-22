package ai.core.server.event;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.event_log}.
 *
 * @author stephen
 */
public class PgEventLogRow {
    @Column(name = "event_id")
    public String eventId;

    @Column(name = "subject_type")
    public String subjectType;

    @Column(name = "subject_id")
    public String subjectId;

    @Column(name = "subject_seq")
    public Long subjectSeq;

    @Column(name = "event_type")
    public String eventType;

    @Column(name = "dedupe_key")
    public String dedupeKey;

    @Column(name = "schema_version")
    public Integer schemaVersion;

    @Column(name = "payload")
    public String payload;

    @Column(name = "attributes")
    public String attributes;

    @Column(name = "causal_depth")
    public Integer causalDepth;

    @Column(name = "root_correlation_id")
    public String rootCorrelationId;

    @Column(name = "occurred_at")
    public ZonedDateTime occurredAt;

    @Column(name = "recorded_at")
    public ZonedDateTime recordedAt;
}
