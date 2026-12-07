package ai.core.server.sandbox.admin;

import core.framework.db.Column;

/**
 * @author xander
 */
public class PgSandboxEventCountRow {
    @Column(name = "total")
    public Long total;
}
