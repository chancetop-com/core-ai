package ai.core.agent.guard;

import java.util.concurrent.atomic.AtomicLong;

/**
 * @author Lim Chen
 */
public final class RunStageTimings {
    private final AtomicLong llmMs = new AtomicLong();
    private final AtomicLong mcpMs = new AtomicLong();
    private final AtomicLong decisionMs = new AtomicLong();
    private final AtomicLong outcomeGradeMs = new AtomicLong();

    public void addLlmMs(long elapsed) {
        llmMs.addAndGet(elapsed);
    }

    public long llmMs() {
        return llmMs.get();
    }

    public void addMcpMs(long elapsed) {
        mcpMs.addAndGet(elapsed);
    }

    public long mcpMs() {
        return mcpMs.get();
    }

    public void addDecisionMs(long elapsed) {
        decisionMs.addAndGet(elapsed);
    }

    public long decisionMs() {
        return decisionMs.get();
    }

    public void addOutcomeGradeMs(long elapsed) {
        outcomeGradeMs.addAndGet(elapsed);
    }

    public long outcomeGradeMs() {
        return outcomeGradeMs.get();
    }

    public void restore(long llm, long mcp, long decision, long outcomeGrade) {
        llmMs.set(Math.max(0L, llm));
        mcpMs.set(Math.max(0L, mcp));
        decisionMs.set(Math.max(0L, decision));
        outcomeGradeMs.set(Math.max(0L, outcomeGrade));
    }
}
