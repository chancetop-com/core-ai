package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.LocalDate;

/**
 * Partial update of a NATIVE document guarded by optimistic locking on {@code base_version}.
 *
 * @author xander
 */
public class UpdateKnowledgeDocumentRequest {
    @NotNull
    @Property(name = "base_version")
    public Integer baseVersion;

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

    @Property(name = "status")
    public String status;

    @Property(name = "stale_after")
    public LocalDate staleAfter;

    @Property(name = "clear_stale_after")
    public Boolean clearStaleAfter;

    @Property(name = "pinned")
    public Boolean pinned;

    @Property(name = "pinned_priority")
    public Integer pinnedPriority;

    @Property(name = "change_note")
    public String changeNote;
}
