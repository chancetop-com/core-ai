package ai.core.a2a;

import ai.core.api.a2a.Artifact;
import ai.core.api.a2a.Message;
import ai.core.api.a2a.StreamResponse;
import ai.core.api.a2a.Task;
import ai.core.api.a2a.TaskState;
import ai.core.api.a2a.TaskStatus;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.AgentSession;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * @author stephen
 */
public class A2ATaskState {
    public final String taskId;
    public final String contextId;
    public final AgentSession session;

    private final AtomicBoolean eventListenerClosed = new AtomicBoolean(false);
    private volatile TaskState state = TaskState.SUBMITTED;
    private volatile String awaitCallId;
    private volatile String awaitTool;
    private volatile String awaitArguments;
    private volatile String awaitApprovalId;
    private volatile String awaitApprovalPageUrl;
    private volatile String awaitArgsSha256;
    private volatile String awaitExpiresAt;
    private volatile AgentEventListener eventListener;
    private volatile Runnable streamCloser;
    private volatile long updatedAtMillis = System.currentTimeMillis();
    private final StringBuilder outputBuffer = new StringBuilder();

    public volatile Long inputTokens;
    public volatile Long outputTokens;
    public volatile String errorMessage;

    public A2ATaskState(String taskId, String contextId, AgentSession session) {
        this.taskId = taskId;
        this.contextId = contextId;
        this.session = session;
    }

    public TaskState getState() {
        return state;
    }

    public void setState(TaskState state) {
        this.state = state;
        touch();
    }

    public boolean isTerminal() {
        return state == TaskState.COMPLETED
                || state == TaskState.FAILED
                || state == TaskState.CANCELED
                || state == TaskState.REJECTED;
    }

    public void attachEventListener(AgentEventListener listener) {
        this.eventListener = listener;
        session.onEvent(listener);
    }

    public void detachEventListener() {
        if (!eventListenerClosed.compareAndSet(false, true)) return;
        var listener = eventListener;
        if (listener != null) {
            session.removeEvent(listener);
        }
        closeStream();
    }

    public void setStreamCloser(Runnable streamCloser) {
        this.streamCloser = streamCloser;
    }

    public void resumeStream(Consumer<StreamResponse> streamSender, Runnable streamCloser) {
        var listener = eventListener;
        if (listener instanceof A2AEventAdapter adapter) {
            adapter.startStreaming(streamSender);
            setStreamCloser(() -> {
                adapter.stopStreaming();
                if (streamCloser != null) streamCloser.run();
            });
        }
    }

    public void closeStream() {
        var closer = streamCloser;
        if (closer != null) {
            closer.run();
        }
    }

    public String getAwaitCallId() {
        return awaitCallId;
    }

    public void setAwait(String callId, String tool, String arguments) {
        this.awaitCallId = callId;
        this.awaitTool = tool;
        this.awaitArguments = arguments;
        touch();
    }

    public void setAwaitApproval(String approvalId, String approvalPageUrl, String argsSha256, String waitExpiresAt) {
        this.awaitApprovalId = approvalId;
        this.awaitApprovalPageUrl = approvalPageUrl;
        this.awaitArgsSha256 = argsSha256;
        this.awaitExpiresAt = waitExpiresAt;
        touch();
    }

    public void clearAwait() {
        this.awaitCallId = null;
        this.awaitTool = null;
        this.awaitArguments = null;
        this.awaitApprovalId = null;
        this.awaitApprovalPageUrl = null;
        this.awaitArgsSha256 = null;
        this.awaitExpiresAt = null;
        touch();
    }

    public String getAwaitTool() {
        return awaitTool;
    }

    public String getAwaitArguments() {
        return awaitArguments;
    }

    public String getAwaitApprovalId() {
        return awaitApprovalId;
    }

    public String getAwaitApprovalPageUrl() {
        return awaitApprovalPageUrl;
    }

    public String getAwaitArgsSha256() {
        return awaitArgsSha256;
    }

    public String getAwaitExpiresAt() {
        return awaitExpiresAt;
    }

    public void appendOutput(String chunk) {
        synchronized (outputBuffer) {
            outputBuffer.append(chunk);
        }
        touch();
    }

    public String getFullOutput() {
        synchronized (outputBuffer) {
            return outputBuffer.toString();
        }
    }

    public long updatedAtMillis() {
        return updatedAtMillis;
    }

    private void touch() {
        updatedAtMillis = System.currentTimeMillis();
    }

    public Task toTask() {
        var task = new Task();
        task.id = taskId;
        task.contextId = contextId;
        task.status = TaskStatus.of(state);
        var output = getFullOutput();
        if (!output.isEmpty()) {
            task.artifacts = List.of(Artifact.text(output));
        }
        if (state == TaskState.INPUT_REQUIRED && awaitCallId != null) {
            var detail = awaitTool != null ? awaitTool : "tool approval required";
            task.status = TaskStatus.of(state, Message.agent("Tool requires approval: " + detail));
        }
        if (errorMessage != null) {
            task.status = TaskStatus.of(TaskState.FAILED, Message.agent(errorMessage));
        }
        return task;
    }
}
