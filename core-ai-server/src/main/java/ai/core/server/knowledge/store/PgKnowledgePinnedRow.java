package ai.core.server.knowledge.store;

import core.framework.db.Column;

/**
 * A pinned (required reading) document: identity plus content for prompt injection.
 *
 * @author xander
 */
public class PgKnowledgePinnedRow {
    @Column(name = "id")
    public String id;

    @Column(name = "kb_id")
    public String kbId;

    @Column(name = "path")
    public String path;

    @Column(name = "title")
    public String title;

    @Column(name = "version")
    public Integer version;

    @Column(name = "pinned_priority")
    public Integer pinnedPriority;

    @Column(name = "managed_by")
    public String managedBy;

    @Column(name = "content")
    public String content;
}
