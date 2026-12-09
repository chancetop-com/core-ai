package ai.core.server.knowledge.store;

import core.framework.db.Column;

import java.time.LocalDate;
import java.time.ZonedDateTime;

/**
 * One candidate section joined with its document, produced by the lexical prefilter.
 *
 * @author xander
 */
public class PgKnowledgeSectionHitRow {
    @Column(name = "section_id")
    public String sectionId;

    @Column(name = "kb_id")
    public String kbId;

    @Column(name = "document_id")
    public String documentId;

    @Column(name = "heading_path")
    public String headingPath;

    @Column(name = "content")
    public String content;

    @Column(name = "start_line")
    public Integer startLine;

    @Column(name = "end_line")
    public Integer endLine;

    @Column(name = "path")
    public String path;

    @Column(name = "title")
    public String title;

    @Column(name = "version")
    public Integer version;

    @Column(name = "managed_by")
    public String managedBy;

    @Column(name = "stale_after")
    public LocalDate staleAfter;

    @Column(name = "verified_at")
    public ZonedDateTime verifiedAt;

    @Column(name = "pinned")
    public Boolean pinned;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;

    @Column(name = "raw_hits")
    public Integer rawHits;
}
