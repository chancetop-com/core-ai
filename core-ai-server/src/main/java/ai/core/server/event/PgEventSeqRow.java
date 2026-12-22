package ai.core.server.event;

import core.framework.db.Column;

/**
 * PostgreSQL row view for sequence queries.
 *
 * @author stephen
 */
public class PgEventSeqRow {
    @Column(name = "seq")
    public Long seq;
}
