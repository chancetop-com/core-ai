package ai.core.server.knowledge.store;

import core.framework.db.Column;

/**
 * @author xander
 */
public class PgKnowledgeCountRow {
    @Column(name = "total")
    public Long total;
}
