package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.time.LocalDate;
import java.time.ZonedDateTime;

/**
 * Document metadata without content, used by tree listings.
 *
 * @author xander
 */
public class KnowledgeDocumentSummaryView {
    @Property(name = "id")
    public String id;

    @Property(name = "path")
    public String path;

    @Property(name = "title")
    public String title;

    @Property(name = "summary")
    public String summary;

    @Property(name = "doc_type")
    public String docType;

    @Property(name = "managed_by")
    public String managedBy;

    @Property(name = "status")
    public String status;

    @Property(name = "version")
    public Integer version;

    @Property(name = "source_url")
    public String sourceUrl;

    @Property(name = "pinned")
    public Boolean pinned;

    @Property(name = "pinned_priority")
    public Integer pinnedPriority;

    @Property(name = "stale_after")
    public LocalDate staleAfter;

    @Property(name = "stale")
    public Boolean stale;

    @Property(name = "verified_at")
    public ZonedDateTime verifiedAt;

    @Property(name = "char_count")
    public Integer charCount;

    @Property(name = "read_count")
    public Integer readCount;

    @Property(name = "last_read_at")
    public ZonedDateTime lastReadAt;

    @Property(name = "updated_by")
    public String updatedBy;

    @Property(name = "updated_at")
    public ZonedDateTime updatedAt;
}
