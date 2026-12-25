package ai.core.server.approval;

import core.framework.db.Column;

/**
 * @author Stephen
 */
public class PgToolApprovalHostKeyRow {
    @Column(name = "host_type")
    public String hostType;

    @Column(name = "host_id")
    public String hostId;
}
