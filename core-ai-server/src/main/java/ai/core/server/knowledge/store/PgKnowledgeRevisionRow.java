package ai.core.server.knowledge.store;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class PgKnowledgeRevisionRow {
    @Column(name = "document_id")
    public String documentId;

    @Column(name = "kb_id")
    public String kbId;

    @Column(name = "version")
    public Integer version;

    @Column(name = "path")
    public String path;

    @Column(name = "title")
    public String title;

    @Column(name = "content")
    public String content;

    @Column(name = "status")
    public String status;

    @Column(name = "change_note")
    public String changeNote;

    @Column(name = "source_ref")
    public String sourceRef;

    @Column(name = "changed_by")
    public String changedBy;

    @Column(name = "changed_at")
    public ZonedDateTime changedAt;
}
