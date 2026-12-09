package ai.core.server.knowledge.store;

import core.framework.db.Column;

/**
 * Lightweight projection used to resolve internal Markdown links inside a read slice to real document ids.
 *
 * @author xander
 */
public class PgKnowledgeLinkedDocRow {
    @Column(name = "id")
    public String id;

    @Column(name = "path")
    public String path;

    @Column(name = "title")
    public String title;
}
