package ai.core.server.approval;

import core.framework.db.Column;

/**
 * @author Stephen
 */
public class PgToolApprovalCountRow {
    @Column(name = "total")
    public Long total;
}
