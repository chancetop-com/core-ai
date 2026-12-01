package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.FunctionCall;
import ai.core.persistence.PersistenceProvider;
import ai.core.tool.tools.AsyncTaskOutputTool;
import ai.core.tool.tools.ShellCommandTool;
import ai.core.tool.wait.WaitCapability;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for agent-visible {@code BUDGET_EXHAUSTED} resume contract formatting
 * across polling, waiting, persistence restoration, confirmation state transitions,
 * idempotency, and non-budget-exhausted terminal paths.
 *
 * @author stephen
 */
class BudgetExhaustedResultFormatterTest {
    private static final String RAW_BUDGET_MSG =
            "JOB_BUDGET_EXHAUSTED: async sandbox job reached its time budget and was stopped.";
    private static final String BLOCK_MARKER = "[job-state] BUDGET_EXHAUSTED";

    private static FunctionCall bashCall() {
        return FunctionCall.of("call-1", "function", ShellCommandTool.TOOL_NAME,
                "{\"command\":\"python3 run.py\",\"run_in_background\":true}");
    }

    private static ToolCallAsyncTaskManager newManager(PersistenceProvider persistence) {
        var manager = new ToolCallAsyncTaskManager(persistence);
        manager.waitPollIntervalMs = 20L;
        manager.registerTool(ShellCommandTool.builder().build());
        return manager;
    }

    private static void storeSandboxJob(ToolCallAsyncTaskManager manager, String taskId,
                                        String sessionId, String checkpointPath) {
        var bashTool = ShellCommandTool.builder().build();
        var initial = ToolCallResult.pending(taskId, "started")
                .withStats("sandboxTask", "true")
                .withStats("sandboxTaskId", taskId);
        if (checkpointPath != null) {
            initial.withStats("checkpointPath", checkpointPath);
        }
        manager.storeTask(new ToolCallAsyncTask(taskId, bashTool, bashCall(), initial), sessionId);
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        int idx = text.indexOf(token);
        while (idx >= 0) {
            count++;
            idx = text.indexOf(token, idx + token.length());
        }
        return count;
    }

    @Test
    void budgetExhaustedPollAndWaitIncludeFullContractRequiringUserConfirmation() {
        var persistence = new InMemoryPersistence();
        var manager = newManager(persistence);
        storeSandboxJob(manager, "st-budget-1", "sess-1", "/workspace/.core-ai/jobs/st-budget-1/checkpoint.json");

        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.failed(RAW_BUDGET_MSG)
                .withStats("jobState", "BUDGET_EXHAUSTED")
                .withStats("errorCode", "JOB_BUDGET_EXHAUSTED")
                .withStats("progressJson", "{\"done\":10,\"total\":100}")
                .withStats("checkpointExists", Boolean.TRUE);

        var ctx = ExecutionContext.builder()
                .sessionId("sess-1")
                .asyncTaskManager(manager)
                .waitCapability(WaitCapability.ENABLED)
                .build();
        var outputTool = AsyncTaskOutputTool.builder().build();

        var polled = outputTool.execute("{\"action\":\"poll\",\"task_id\":\"st-budget-1\"}", ctx);
        assertEquals(ToolCallResult.Status.FAILED, polled.getStatus());
        var llmText = polled.toResultForLLM();
        assertTrue(llmText.startsWith("Error: " + RAW_BUDGET_MSG), llmText);
        assertTrue(llmText.contains("[job-state] BUDGET_EXHAUSTED"), llmText);
        assertTrue(llmText.contains("[error-code] JOB_BUDGET_EXHAUSTED"), llmText);
        assertTrue(llmText.contains("[progress] {\"done\":10,\"total\":100}"), llmText);
        assertTrue(llmText.contains("[checkpoint] /workspace/.core-ai/jobs/st-budget-1/checkpoint.json (exists=true)"), llmText);
        assertTrue(llmText.contains("[resumable] true"), llmText);
        assertTrue(llmText.contains("[resume-confirmation] required (expires-at="), llmText);
        assertTrue(llmText.contains("[next-action] Report the progress above and the checkpoint path to the user, "
                + "then WAIT for explicit user confirmation before resuming. Do not start a new job automatically."), llmText);

        var restartedManager = newManager(persistence);
        var restartedCtx = ExecutionContext.builder()
                .sessionId("sess-1")
                .asyncTaskManager(restartedManager)
                .waitCapability(WaitCapability.ENABLED)
                .build();
        var waited = outputTool.execute("{\"action\":\"wait\",\"task_id\":\"st-budget-1\",\"timeout_ms\":5000}", restartedCtx);
        assertEquals(ToolCallResult.Status.FAILED, waited.getStatus());
        assertEquals(polled.getResult(), waited.getResult());
    }

    @Test
    void waitParkedDuringTransitionReceivesBudgetExhaustedContract() {
        var persistence = new InMemoryPersistence();
        var manager = newManager(persistence);
        storeSandboxJob(manager, "st-wait-tr", "sess-wt", "/workspace/.core-ai/jobs/st-wait-tr/checkpoint.json");

        var response = new AtomicReference<>(ToolCallResult.pending("st-wait-tr", "running"));
        manager.sandboxTaskPoller = (sid, tid) -> {
            var current = response.get();
            response.set(ToolCallResult.failed(RAW_BUDGET_MSG)
                    .withStats("jobState", "BUDGET_EXHAUSTED")
                    .withStats("errorCode", "JOB_BUDGET_EXHAUSTED")
                    .withStats("progressJson", "{\"done\":5,\"total\":20}")
                    .withStats("checkpointExists", Boolean.TRUE));
            return current;
        };

        var ctx = ExecutionContext.builder()
                .sessionId("sess-wt")
                .asyncTaskManager(manager)
                .waitCapability(WaitCapability.ENABLED)
                .build();
        var waited = AsyncTaskOutputTool.builder().build()
                .execute("{\"action\":\"wait\",\"task_id\":\"st-wait-tr\",\"timeout_ms\":5000}", ctx);

        assertEquals(ToolCallResult.Status.FAILED, waited.getStatus());
        assertTrue(waited.toResultForLLM().contains("[job-state] BUDGET_EXHAUSTED"), waited.toResultForLLM());
        assertTrue(waited.toResultForLLM().contains("[resume-confirmation] required"), waited.toResultForLLM());
    }

    @Test
    void autoResumeEnabledReflectsNoConfirmationRequiredAcrossFirstPollAndRestart() {
        var persistence = new InMemoryPersistence();
        var manager = newManager(persistence);
        manager.autoResumeEnabled = true;
        storeSandboxJob(manager, "st-auto-1", "sess-auto", "/workspace/.core-ai/jobs/st-auto-1/checkpoint.json");

        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.failed(RAW_BUDGET_MSG)
                .withStats("jobState", "BUDGET_EXHAUSTED")
                .withStats("errorCode", "JOB_BUDGET_EXHAUSTED")
                .withStats("checkpointExists", Boolean.TRUE);

        var first = manager.pollTask("st-auto-1");
        assertEquals(ToolCallResult.Status.FAILED, first.getStatus());
        assertTrue(first.getResult().contains("[resume-confirmation] not-required (auto-resume enabled)"), first.getResult());
        assertTrue(first.getResult().contains("Auto-resume is enabled"), first.getResult());
        assertTrue(first.getResult().contains("/workspace/.core-ai/jobs/st-auto-1/checkpoint.json"), first.getResult());
        assertFalse(first.getResult().contains("WAIT for explicit user confirmation"), first.getResult());

        var restarted = newManager(persistence);
        restarted.autoResumeEnabled = true;
        var second = restarted.pollTask("st-auto-1");
        assertEquals(first.getResult(), second.getResult());
    }

    @Test
    void nonBudgetExhaustedTerminalStatesRemainUnchanged() {
        var persistence = new InMemoryPersistence();
        var manager = newManager(persistence);

        storeSandboxJob(manager, "st-ok", "sess-2", null);
        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.completed("all 100 items done")
                .withStats("jobState", "COMPLETED");
        var completedFirst = manager.pollTask("st-ok");
        var completedSecond = manager.pollTask("st-ok");
        assertEquals(ToolCallResult.Status.COMPLETED, completedFirst.getStatus());
        assertEquals("all 100 items done", completedFirst.getResult());
        assertEquals("all 100 items done", completedSecond.getResult());

        storeSandboxJob(manager, "st-fail", "sess-2", null);
        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.failed("exit code 1: syntax error")
                .withStats("jobState", "FAILED")
                .withStats("errorCode", "JOB_EXECUTION_FAILED");
        var failedFirst = manager.pollTask("st-fail");
        var failedSecond = manager.pollTask("st-fail");
        assertEquals(ToolCallResult.Status.FAILED, failedFirst.getStatus());
        assertEquals("exit code 1: syntax error", failedFirst.getResult());
        assertEquals("exit code 1: syntax error", failedSecond.getResult());

        storeSandboxJob(manager, "st-cancel", "sess-2", null);
        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.failed("cancelled by user")
                .withStats("taskStatus", "cancelled")
                .withStats("jobState", "CANCELLED")
                .withStats("errorCode", "JOB_CANCELLED");
        var cancelledFirst = manager.pollTask("st-cancel");
        var cancelledSecond = manager.pollTask("st-cancel");
        assertEquals(ToolCallResult.Status.FAILED, cancelledFirst.getStatus());
        assertEquals("cancelled by user", cancelledFirst.getResult());
        assertEquals("cancelled by user", cancelledSecond.getResult());

        storeSandboxJob(manager, "st-lost", "sess-2", null);
        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.failed("task not found: st-lost");
        var lostFirst = manager.pollTask("st-lost");
        var lostSecond = manager.pollTask("st-lost");
        assertEquals("SANDBOX_TASK_LOST: task not found: st-lost", lostFirst.getResult());
        assertEquals("SANDBOX_TASK_LOST: task not found: st-lost", lostSecond.getResult());
    }

    @Test
    void restoredResultAndFormatterAreStrictlyIdempotent() {
        var data = new AsyncTaskData();
        data.taskId = "st-idem";
        data.status = ToolCallResult.Status.FAILED;
        data.lastMessage = RAW_BUDGET_MSG;
        data.jobState = ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED;
        data.errorCode = "JOB_BUDGET_EXHAUSTED";
        data.progressJson = "{\"done\":42,\"total\":100}";
        data.checkpointPath = "/workspace/.core-ai/jobs/st-idem/checkpoint.json";
        data.checkpointExists = Boolean.TRUE;
        data.resumeConfirmationState = ToolCallAsyncTaskManager.RESUME_STATE_PENDING;
        data.confirmationExpiresAtMs = Instant.parse("2026-12-02T06:26:25Z").toEpochMilli();

        var first = data.restoredResult();
        var second = data.restoredResult();
        assertEquals(first.getResult(), second.getResult());
        assertEquals(1, countOccurrences(first.getResult(), BLOCK_MARKER));
        assertTrue(first.getResult().contains("[resume-confirmation] required (expires-at=2026-12-02T06:26:25Z)"));

        // Even if an already-formatted text is fed back into lastMessage, the marker prevents duplicate blocks.
        data.lastMessage = first.getResult();
        var third = data.restoredResult();
        assertEquals(first.getResult(), third.getResult());
        assertEquals(1, countOccurrences(third.getResult(), BLOCK_MARKER));
    }

    @Test
    void resumeConfirmationStatesConfirmedConsumedAndExpiredAreReflectedTruthfully() {
        var persistence = new InMemoryPersistence();
        var manager = newManager(persistence);
        storeSandboxJob(manager, "st-state", "sess-st", "/workspace/.core-ai/jobs/st-state/checkpoint.json");
        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.failed(RAW_BUDGET_MSG)
                .withStats("jobState", "BUDGET_EXHAUSTED")
                .withStats("errorCode", "JOB_BUDGET_EXHAUSTED")
                .withStats("checkpointExists", Boolean.TRUE);

        var pending = manager.pollTask("st-state");
        assertTrue(pending.getResult().contains("[resume-confirmation] required"), pending.getResult());

        manager.onUserMessage("sess-st");
        var confirmed = manager.pollTask("st-state");
        assertTrue(confirmed.getResult().contains("[resume-confirmation] confirmed"), confirmed.getResult());
        assertFalse(confirmed.getResult().contains("[resume-confirmation] required"), confirmed.getResult());
        assertTrue(confirmed.getResult().contains("User confirmation has been recorded"), confirmed.getResult());

        assertTrue(manager.consumeResumeConfirmation("sess-st", "st-state", "st-state-2"));
        var consumed = manager.pollTask("st-state");
        assertTrue(consumed.getResult().contains("[resume-confirmation] consumed (resumed-by=st-state-2)"), consumed.getResult());
        assertFalse(consumed.getResult().contains("[resume-confirmation] required"), consumed.getResult());
        assertTrue(consumed.getResult().contains("st-state-2"), consumed.getResult());

        var expiredData = new AsyncTaskData();
        expiredData.taskId = "st-exp";
        expiredData.status = ToolCallResult.Status.FAILED;
        expiredData.lastMessage = RAW_BUDGET_MSG;
        expiredData.jobState = ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED;
        expiredData.errorCode = "JOB_BUDGET_EXHAUSTED";
        expiredData.resumeConfirmationState = ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED;
        expiredData.confirmationExpiresAtMs = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();
        var expired = expiredData.restoredResult();
        assertTrue(expired.getResult().contains("[resume-confirmation] expired (expired-at=2026-12-01T00:00:00Z)"), expired.getResult());
        assertFalse(expired.getResult().contains("[resume-confirmation] required"), expired.getResult());
        assertTrue(expired.getResult().contains("confirmation window has expired"), expired.getResult());
    }

    @Test
    void progressAndCheckpointEdgeCasesFollowFormattingRules() {
        var noProgressNoCheckpoint = new AsyncTaskData();
        noProgressNoCheckpoint.taskId = "st-edge-1";
        noProgressNoCheckpoint.status = ToolCallResult.Status.FAILED;
        noProgressNoCheckpoint.lastMessage = RAW_BUDGET_MSG;
        noProgressNoCheckpoint.jobState = ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED;
        noProgressNoCheckpoint.progressJson = "   ";
        noProgressNoCheckpoint.checkpointPath = null;
        var res1 = noProgressNoCheckpoint.restoredResult().getResult();
        assertFalse(res1.contains("[progress]"), res1);
        assertTrue(res1.contains("[checkpoint] not provided"), res1);

        var hugeProgressUnknownExists = new AsyncTaskData();
        hugeProgressUnknownExists.taskId = "st-edge-2";
        hugeProgressUnknownExists.status = ToolCallResult.Status.FAILED;
        hugeProgressUnknownExists.lastMessage = RAW_BUDGET_MSG;
        hugeProgressUnknownExists.jobState = ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED;
        hugeProgressUnknownExists.progressJson = "x".repeat(2500);
        hugeProgressUnknownExists.checkpointPath = "/workspace/ckpt.json";
        hugeProgressUnknownExists.checkpointExists = null;
        var res2 = hugeProgressUnknownExists.restoredResult().getResult();
        assertTrue(res2.contains("[progress] " + "x".repeat(2000) + "... (truncated)"), res2);
        assertFalse(res2.contains("x".repeat(2001)), res2);
        assertTrue(res2.contains("[checkpoint] /workspace/ckpt.json\n"), res2);
        assertFalse(res2.contains("exists="), res2);
    }

    private static final class InMemoryPersistence implements PersistenceProvider {
        private final Map<String, String> map = new TreeMap<>();

        @Override
        public void save(String id, String context) {
            map.put(id, context);
        }

        @Override
        public void clear() {
            map.clear();
        }

        @Override
        public void delete(List<String> ids) {
            ids.forEach(map::remove);
        }

        @Override
        public Optional<String> load(String id) {
            return Optional.ofNullable(map.get(id));
        }

        @Override
        public List<String> listIds(String prefix) {
            return map.keySet().stream().filter(k -> k.startsWith(prefix)).toList();
        }
    }
}
