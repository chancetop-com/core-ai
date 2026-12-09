package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.time.LocalDate;
import java.time.ZonedDateTime;

/**
 * One ranked hit: the best section of a document with a short line window and a versioned citation.
 *
 * @author xander
 */
public class KnowledgeSearchHitView {
    @Property(name = "kb_id")
    public String kbId;

    @Property(name = "doc_id")
    public String docId;

    @Property(name = "path")
    public String path;

    @Property(name = "title")
    public String title;

    @Property(name = "doc_version")
    public Integer docVersion;

    @Property(name = "heading_path")
    public String headingPath;

    @Property(name = "snippet")
    public String snippet;

    @Property(name = "snippet_start_line")
    public Integer snippetStartLine;

    @Property(name = "snippet_end_line")
    public Integer snippetEndLine;

    @Property(name = "section_start_line")
    public Integer sectionStartLine;

    @Property(name = "section_end_line")
    public Integer sectionEndLine;

    @Property(name = "score")
    public Double score;

    @Property(name = "coverage")
    public Double coverage;

    @Property(name = "managed_by")
    public String managedBy;

    @Property(name = "pinned")
    public Boolean pinned;

    @Property(name = "stale")
    public Boolean stale;

    @Property(name = "stale_after")
    public LocalDate staleAfter;

    @Property(name = "verified_at")
    public ZonedDateTime verifiedAt;

    @Property(name = "citation")
    public String citation;
}
