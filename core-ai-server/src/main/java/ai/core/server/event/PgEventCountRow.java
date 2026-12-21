package ai.core.server.event;

import core.framework.db.Column;

/**
 * PostgreSQL row view for count queries.
 *
 * @author stephen
 */
public class PgEventCountRow {
    @Column(name = "total")
    public Long total;
}
