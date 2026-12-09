package ai.core.server.knowledge.store;

import core.framework.db.Column;

import java.time.LocalDate;
import java.time.ZonedDateTime;

/**
 * Document row; listings select {@code NULL AS content} to skip the body.
 *
 * @author xander
 */
public class PgKnowledgeDocumentRow {
    @Column(name = "id")
    public String id;

    @Column(name = "kb_id")
    public String kbId;

    @Column(name = "path")
    public String path;

    @Column(name = "doc_type")
    public String docType;

    @Column(name = "managed_by")
    public String managedBy;

    @Column(name = "title")
    public String title;

    @Column(name = "summary")
    public String summary;

    @Column(name = "content")
    public String content;

    @Column(name = "content_sha256")
    public String contentSha256;

    @Column(name = "version")
    public Integer version;

    @Column(name = "source_version")
    public Long sourceVersion;

    @Column(name = "source_url")
    public String sourceUrl;

    @Column(name = "source_ref")
    public String sourceRef;

    @Column(name = "stale_after")
    public LocalDate staleAfter;

    @Column(name = "verified_by")
    public String verifiedBy;

    @Column(name = "verified_at")
    public ZonedDateTime verifiedAt;

    @Column(name = "pinned")
    public Boolean pinned;

    @Column(name = "pinned_priority")
    public Integer pinnedPriority;

    @Column(name = "status")
    public String status;

    @Column(name = "char_count")
    public Integer charCount;

    @Column(name = "read_count")
    public Integer readCount;

    @Column(name = "last_read_at")
    public ZonedDateTime lastReadAt;

    @Column(name = "created_by")
    public String createdBy;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "updated_by")
    public String updatedBy;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;
}
