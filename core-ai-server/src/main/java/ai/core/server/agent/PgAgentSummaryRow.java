package ai.core.server.agent;

import core.framework.db.Column;

/**
 * @author stephen
 */
public class PgAgentSummaryRow {
    @Column(name = "id")
    public String id;

    @Column(name = "user_id")
    public String userId;

    @Column(name = "name")
    public String name;

    @Column(name = "type")
    public String type;

    @Column(name = "status")
    public String status;

    @Column(name = "system_default")
    public Boolean systemDefault;

    @Column(name = "description")
    public String description;

    @Column(name = "published_name")
    public String publishedName;

    @Column(name = "published_description")
    public String publishedDescription;

    @Column(name = "display_name")
    public String displayName;

    @Column(name = "published_display_name")
    public String publishedDisplayName;

    @Column(name = "model")
    public String model;

    @Column(name = "definition_revision")
    public Integer definitionRevision;

    @Column(name = "published_definition_revision")
    public Integer publishedDefinitionRevision;
}
