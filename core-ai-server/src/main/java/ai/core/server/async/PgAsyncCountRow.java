package ai.core.server.async;

import core.framework.db.Column;

/**
 * Generic scalar count row view for async PostgreSQL queries.
 *
 * @author xander
 */
public class PgAsyncCountRow {
    @Column(name = "total")
    public Long total;
}
