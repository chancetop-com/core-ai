package ai.core.session;

import ai.core.llm.domain.FunctionCall;
import ai.core.llm.streaming.FirstTokenListener;
import ai.core.llm.streaming.StreamingCallback;

import java.util.List;

/**
 * @author Lim Chen
 */
public final class GuardedStreamingCallback implements StreamingCallback, FirstTokenListener {
    private final StreamingCallback delegate;
    private volatile boolean received;

    public GuardedStreamingCallback(StreamingCallback delegate) {
        this.delegate = delegate;
    }

    public void beginAttempt() {
        received = false;
    }

    public boolean receivedOutput() {
        return received;
    }

    public void release(String normalizedOutput) {
        if (delegate.isCancelled()) return;
        if (!normalizedOutput.isEmpty()) delegate.onChunk(normalizedOutput);
        delegate.onComplete();
    }

    @Override
    public void onFirstToken(long ttftMs) {
        received = true;
        if (delegate instanceof FirstTokenListener listener) listener.onFirstToken(ttftMs);
    }

    @Override
    public void onChunk(String chunk) {
        received = true;
    }

    @Override
    public void onReasoningChunk(String chunk) {
        received = true;
        delegate.onReasoningChunk(chunk);
    }

    @Override
    public void onReasoningComplete(String reasoning) {
        delegate.onReasoningComplete(reasoning);
    }

    @Override
    public void onTool(List<FunctionCall> calls) {
        received = true;
        delegate.onTool(calls);
    }

    @Override
    public void onToolComplete(List<FunctionCall> calls) {
        received = true;
        delegate.onToolComplete(calls);
    }

    @Override
    public void onOutput(String source, String callId, String chunk) {
        delegate.onOutput(source, callId, chunk);
    }

    @Override
    public void onError(Throwable error) {
        delegate.onError(error);
    }

    @Override
    public void setActiveConnection(AutoCloseable connection) {
        delegate.setActiveConnection(connection);
    }

    @Override
    public void cancelConnection() {
        delegate.cancelConnection();
    }

    @Override
    public boolean isCancelled() {
        return delegate.isCancelled();
    }

    @Override
    public void reset() {
        received = false;
        delegate.reset();
    }
}
