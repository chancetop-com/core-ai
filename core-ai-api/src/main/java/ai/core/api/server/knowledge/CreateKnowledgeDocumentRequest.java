package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.LocalDate;

/**
 * Creates a NATIVE document maintained inside the platform.
 *
 * @author xander
 */
public class CreateKnowledgeDocumentRequest {
    @NotNull
    @Property(name = "path")
    public String path;

    @Property(name = "title")
    public String title;

    @Property(name = "summary")
    public String summary;

    @NotNull
    @Property(name = "content")
    public String content;

    @Property(name = "doc_type")
    public String docType;

    @Property(name = "status")
    public String status;

    @Property(name = "stale_after")
    public LocalDate staleAfter;

    @Property(name = "pinned")
    public Boolean pinned;

    @Property(name = "pinned_priority")
    public Integer pinnedPriority;

    @Property(name = "change_note")
    public String changeNote;
}
