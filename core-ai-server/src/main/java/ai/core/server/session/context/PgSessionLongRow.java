package ai.core.server.session.context;

import core.framework.db.Column;

/**
 * @author xander
 */
public class PgSessionLongRow {
    @Column(name = "val")
    public Long val;
}
