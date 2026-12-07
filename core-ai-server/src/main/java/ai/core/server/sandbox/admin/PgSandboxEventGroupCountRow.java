package ai.core.server.sandbox.admin;

import core.framework.db.Column;

/**
 * @author xander
 */
public class PgSandboxEventGroupCountRow {
    @Column(name = "failure_code")
    public String failureCode;

    @Column(name = "total")
    public Long total;
}
