package ai.core.session.transcript;

import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.CompletionRequest;

/**
 * Checkpoints the running turn before every model call: every finished step is in the working messages at
 * that point and nothing is in flight, so a killed process loses at most the step it was in.
 *
 * @author xander
 */
final class ContextCheckpointLifecycle extends AbstractLifecycle {
    private final LlmContextLogRecorder recorder;

    ContextCheckpointLifecycle(LlmContextLogRecorder recorder) {
        this.recorder = recorder;
    }

    /** Subagents have working messages of their own, and may call the model while this agent mutates its list. */
    @Override
    public boolean inheritInSubagent() {
        return false;
    }

    @Override
    public void beforeModel(CompletionRequest completionRequest, ExecutionContext executionContext) {
        recorder.checkpoint();
    }
}
