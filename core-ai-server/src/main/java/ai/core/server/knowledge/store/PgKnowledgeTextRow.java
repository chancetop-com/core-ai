package ai.core.server.knowledge.store;

import core.framework.db.Column;

/**
 * @author stephen
 */
public class PgKnowledgeTextRow {
    @Column(name = "value")
    public String value;
}
