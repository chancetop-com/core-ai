package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class KnowledgeRevisionView {
    @Property(name = "version")
    public Integer version;

    @Property(name = "path")
    public String path;

    @Property(name = "title")
    public String title;

    @Property(name = "status")
    public String status;

    @Property(name = "change_note")
    public String changeNote;

    @Property(name = "source_ref")
    public String sourceRef;

    @Property(name = "changed_by")
    public String changedBy;

    @Property(name = "changed_at")
    public ZonedDateTime changedAt;
}
