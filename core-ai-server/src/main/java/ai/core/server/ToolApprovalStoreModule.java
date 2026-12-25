package ai.core.server;

import ai.core.server.approval.PgToolApprovalCheckpointRow;
import ai.core.server.approval.PgToolApprovalCountRow;
import ai.core.server.approval.PgToolApprovalHostKeyRow;
import ai.core.server.approval.PgToolApprovalRow;
import ai.core.server.approval.PgToolApprovalStore;
import ai.core.server.approval.PgToolApprovalTokenRow;
import ai.core.server.approval.ToolApprovalStore;
import core.framework.module.Module;

/**
 * Registers PostgreSQL row views and store bindings for host-agnostic tool call approvals.
 *
 * @author Stephen
 */
public class ToolApprovalStoreModule extends Module {
    @Override
    protected void initialize() {
        db().view(PgToolApprovalRow.class);
        db().view(PgToolApprovalTokenRow.class);
        db().view(PgToolApprovalCheckpointRow.class);
        db().view(PgToolApprovalCountRow.class);
        db().view(PgToolApprovalHostKeyRow.class);
        bind(ToolApprovalStore.class, bind(PgToolApprovalStore.class));
    }
}
