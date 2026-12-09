package ai.core.server.async;

import core.framework.db.Column;

/**
 * Generic scalar text row view for async PostgreSQL queries.
 *
 * @author xander
 */
public class PgAsyncStringRow {
    @Column(name = "value")
    public String value;
}
