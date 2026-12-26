package ai.core.cli.listener;

import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.BatchToolStartEvent;
import ai.core.api.server.session.EnvironmentOutputChunkEvent;
import ai.core.api.server.session.ErrorEvent;
import ai.core.api.server.session.OnToolEvent;
import ai.core.api.server.session.PlanUpdateEvent;
import ai.core.api.server.session.ReasoningChunkEvent;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.TaskStatusEvent;
import ai.core.api.server.session.TextChunkEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.cli.ui.DialogGate;

/**
 * Renders session events through the {@link DialogGate}, so the running turn waits with its output while the user
 * answers a question. The approval request is the question itself and goes straight through.
 *
 * @author xander
 */
final class DialogAwareListener implements AgentEventListener {
    private final AgentEventListener renderer;
    private final DialogGate dialogs;

    DialogAwareListener(AgentEventListener renderer, DialogGate dialogs) {
        this.renderer = renderer;
        this.dialogs = dialogs;
    }

    @Override
    public void onTextChunk(TextChunkEvent event) {
        dialogs.output(() -> renderer.onTextChunk(event));
    }

    @Override
    public void onReasoningChunk(ReasoningChunkEvent event) {
        dialogs.output(() -> renderer.onReasoningChunk(event));
    }

    @Override
    public void onToolStart(ToolStartEvent event) {
        dialogs.output(() -> renderer.onToolStart(event));
    }

    @Override
    public void onToolResult(ToolResultEvent event) {
        dialogs.output(() -> renderer.onToolResult(event));
    }

    @Override
    public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
        renderer.onToolApprovalRequest(event);
    }

    @Override
    public void onTurnComplete(TurnCompleteEvent event) {
        dialogs.output(() -> renderer.onTurnComplete(event));
    }

    @Override
    public void onError(ErrorEvent event) {
        dialogs.output(() -> renderer.onError(event));
    }

    @Override
    public void onStatusChange(StatusChangeEvent event) {
        dialogs.output(() -> renderer.onStatusChange(event));
    }

    @Override
    public void onOnTool(OnToolEvent event) {
        dialogs.output(() -> renderer.onOnTool(event));
    }

    @Override
    public void onPlanUpdate(PlanUpdateEvent event) {
        dialogs.output(() -> renderer.onPlanUpdate(event));
    }

    @Override
    public void onEnvironmentOutput(EnvironmentOutputChunkEvent event) {
        dialogs.output(() -> renderer.onEnvironmentOutput(event));
    }

    @Override
    public void onBatchToolStart(BatchToolStartEvent event) {
        dialogs.output(() -> renderer.onBatchToolStart(event));
    }

    @Override
    public void onTaskStatus(TaskStatusEvent event) {
        dialogs.output(() -> renderer.onTaskStatus(event));
    }
}
