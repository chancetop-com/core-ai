package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.time.LocalDate;
import java.time.ZonedDateTime;

/**
 * Full document, or a historical revision when {@code version} is older than {@code current_version}.
 *
 * @author xander
 */
public class KnowledgeDocumentView {
    @Property(name = "id")
    public String id;

    @Property(name = "kb_id")
    public String kbId;

    @Property(name = "path")
    public String path;

    @Property(name = "title")
    public String title;

    @Property(name = "summary")
    public String summary;

    @Property(name = "content")
    public String content;

    @Property(name = "doc_type")
    public String docType;

    @Property(name = "managed_by")
    public String managedBy;

    @Property(name = "status")
    public String status;

    @Property(name = "version")
    public Integer version;

    @Property(name = "current_version")
    public Integer currentVersion;

    @Property(name = "source_version")
    public Long sourceVersion;

    @Property(name = "source_url")
    public String sourceUrl;

    @Property(name = "source_ref")
    public String sourceRef;

    @Property(name = "pinned")
    public Boolean pinned;

    @Property(name = "pinned_priority")
    public Integer pinnedPriority;

    @Property(name = "stale_after")
    public LocalDate staleAfter;

    @Property(name = "stale")
    public Boolean stale;

    @Property(name = "verified_by")
    public String verifiedBy;

    @Property(name = "verified_at")
    public ZonedDateTime verifiedAt;

    @Property(name = "char_count")
    public Integer charCount;

    @Property(name = "created_by")
    public String createdBy;

    @Property(name = "created_at")
    public ZonedDateTime createdAt;

    @Property(name = "updated_by")
    public String updatedBy;

    @Property(name = "updated_at")
    public ZonedDateTime updatedAt;
}
