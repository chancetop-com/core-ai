package ai.core.agent;

import ai.core.llm.domain.Message;
import ai.core.session.permission.PermissionMode;
import ai.core.tool.approval.AgentPauseState;
import ai.core.tool.approval.ToolApprovalPolicy;

import java.util.List;
import java.util.function.Supplier;

/**
 * @author Stephen
 */
abstract class ExecutionContextApprovalBase {
    private ToolApprovalPolicy toolApprovalPolicy = ToolApprovalPolicy.AUTO_ALL;
    private volatile PermissionMode permissionMode = PermissionMode.DEFAULT;
    private volatile AgentPauseState pauseState;
    private volatile Supplier<List<Message>> parentMessagesSupplier;

    public ToolApprovalPolicy getToolApprovalPolicy() {
        return toolApprovalPolicy == null ? ToolApprovalPolicy.AUTO_ALL : toolApprovalPolicy;
    }

    public void setToolApprovalPolicy(ToolApprovalPolicy toolApprovalPolicy) {
        this.toolApprovalPolicy = toolApprovalPolicy == null ? ToolApprovalPolicy.AUTO_ALL : toolApprovalPolicy;
    }

    public PermissionMode getPermissionMode() {
        return permissionMode == null ? PermissionMode.DEFAULT : permissionMode;
    }

    public void setPermissionMode(PermissionMode permissionMode) {
        this.permissionMode = permissionMode == null ? PermissionMode.DEFAULT : permissionMode;
    }

    public AgentPauseState getPauseState() {
        return pauseState;
    }

    public void setPauseState(AgentPauseState pauseState) {
        this.pauseState = pauseState;
    }

    public boolean hasPendingApproval() {
        return pauseState != null && pauseState.getPendingApproval() != null;
    }

    public void clearPauseState() {
        this.pauseState = null;
    }

    public Supplier<List<Message>> getParentMessagesSupplier() {
        return parentMessagesSupplier;
    }

    public void setParentMessagesSupplier(Supplier<List<Message>> parentMessagesSupplier) {
        this.parentMessagesSupplier = parentMessagesSupplier;
    }
}
