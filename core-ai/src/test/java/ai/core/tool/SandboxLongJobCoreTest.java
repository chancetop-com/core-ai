package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.RunBudget;
import ai.core.agent.budget.TimeBudget;
import ai.core.llm.domain.FunctionCall;
import ai.core.persistence.PersistenceProvider;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxBinding;
import ai.core.sandbox.SandboxFile;
import ai.core.sandbox.SandboxStatus;
import ai.core.tool.tools.AsyncTaskOutputTool;
import ai.core.tool.tools.PythonScriptTool;
import ai.core.tool.tools.ShellCommandTool;
import ai.core.tool.wait.TaskAwaitCoordinator;
import ai.core.tool.wait.WaitCapability;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for Sandbox Long-Running Job MVP contracts in {@code core-ai}:
 * K1 pollCount vs consecutiveMisses, B-3 resume confirmation state machine,
 * D4/M-1 wait slicing, m-2 sleep soft hints, and B6 cheap async submission admission.
 *
 * @author stephen
 */
class SandboxLongJobCoreTest {
    private static FunctionCall bashCall(String command, boolean background) {
        return FunctionCall.of("call-1", "function", ShellCommandTool.TOOL_NAME,
                "{\"command\":\"" + command + "\",\"run_in_background\":" + background + "}");
    }

    @AfterEach
    void tearDown() {
        ToolExecutor.setSleepPollListener(null);
        TaskAwaitCoordinator.configure(
                TaskAwaitCoordinator.DEFAULT_MAX_MANAGED_WAIT_MS,
                TaskAwaitCoordinator.DEFAULT_MAX_SANDBOX_WAIT_MS
        );
    }

    @Test
    void consecutiveMissesSurvivesTransientOutagesAfterManySuccessfulPolls() {
        var persistence = new InMemoryPersistence();
        var manager = new ToolCallAsyncTaskManager(persistence);
        var bashTool = ShellCommandTool.builder().build();
        manager.registerTool(bashTool);

        var pollResponse = new AtomicReference<>(ToolCallResult.pending("st-1", "running"));
        manager.sandboxTaskPoller = (sessionId, sandboxTaskId) -> pollResponse.get();

        var initial = ToolCallResult.pending("st-1", "started")
                .withStats("sandboxTask", "true")
                .withStats("sandboxTaskId", "st-1")
                .withStats("jobState", "RUNNING");
        manager.storeTask(new ToolCallAsyncTask("st-1", bashTool, bashCall("echo hi", true), initial), "sess-1");

        // 100 successful polls — under the old pollCount bug, pollCount >= 3 would make any single miss fatal.
        for (int i = 0; i < 100; i++) {
            assertTrue(manager.pollTask("st-1").isPending());
        }
        assertEquals(100, manager.loadTaskData("st-1").orElseThrow().pollCount);
        assertEquals(0, manager.loadTaskData("st-1").orElseThrow().consecutiveMisses);

        // 5 consecutive unreachable polls (< default threshold 6) must NOT lose the task.
        pollResponse.set(null);
        for (int i = 0; i < 5; i++) {
            var res = manager.pollTask("st-1");
            assertTrue(res.isPending(), "miss #" + (i + 1) + " must keep task open");
        }
        assertEquals(5, manager.loadTaskData("st-1").orElseThrow().consecutiveMisses);

        // One successful poll resets consecutiveMisses back to 0.
        pollResponse.set(ToolCallResult.pending("st-1", "recovered").withStats("progressJson", "{\"completed\":50}"));
        assertTrue(manager.pollTask("st-1").isPending());
        assertEquals(0, manager.loadTaskData("st-1").orElseThrow().consecutiveMisses);
        assertEquals("{\"completed\":50}", manager.loadTaskData("st-1").orElseThrow().progressJson);

        // 6 consecutive misses trigger SANDBOX_TASK_LOST.
        pollResponse.set(null);
        for (int i = 0; i < 5; i++) {
            assertTrue(manager.pollTask("st-1").isPending());
        }
        var lost = manager.pollTask("st-1");
        assertTrue(lost.isFailed());
        assertTrue(lost.getResult().contains("SANDBOX_TASK_LOST"));
        assertEquals("LOST", manager.loadTaskData("st-1").orElseThrow().jobState);
    }

    @Test
    void resumeConfirmationStateMachineBlocksAutoResumeAndEnforcesCasAndExpiry() {
        var persistence = new InMemoryPersistence();
        var manager = new ToolCallAsyncTaskManager(persistence);
        var bashTool = ShellCommandTool.builder().build();
        manager.registerTool(bashTool);

        var budgetExhaustedNotified = new AtomicInteger();
        manager.addBudgetExhaustedListener(data -> budgetExhaustedNotified.incrementAndGet());

        // Store and transition job-1 to BUDGET_EXHAUSTED
        var initial = ToolCallResult.pending("st-job-1", "started")
                .withStats("sandboxTask", "true")
                .withStats("sandboxTaskId", "st-job-1")
                .withStats("checkpointPath", "/workspace/.core-ai/jobs/st-job-1/checkpoint.json");
        manager.storeTask(new ToolCallAsyncTask("st-job-1", bashTool, bashCall("python3 run.py", true), initial), "sess-d2");

        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.failed("budget exhausted")
                .withStats("jobState", "BUDGET_EXHAUSTED")
                .withStats("errorCode", "JOB_BUDGET_EXHAUSTED")
                .withStats("checkpointExists", Boolean.TRUE);
        var term = manager.pollTask("st-job-1");
        assertTrue(term.isFailed());
        assertEquals(1, budgetExhaustedNotified.get());
        var data = manager.loadTaskData("st-job-1").orElseThrow();
        assertEquals(ToolCallAsyncTaskManager.RESUME_STATE_PENDING, data.resumeConfirmationState);

        // In the notification turn, ToolExecutor must hard-block auto-resume!
        var sandbox = new StubSandbox(ToolCallResult.pending("st-job-2", "started")
                .withStats("sandboxTask", "true").withStats("sandboxTaskId", "st-job-2"));
        var executor = new ToolExecutor(List.of(), null, s -> { }, () -> null);
        var notifCtx = ExecutionContext.builder()
                .sessionId("sess-d2")
                .asyncTaskManager(manager)
                .sandbox(sandbox)
                .build();
        ToolCallAsyncTaskManager.setTaskNotificationTurn(notifCtx, true);

        var blocked = executor.execute(bashTool, bashCall("python3 run.py --resume", true), notifCtx);
        assertTrue(blocked.isFailed());
        assertTrue(blocked.getResult().contains("RESUME_CONFIRMATION_REQUIRED"), blocked.getResult());
        assertEquals(0, sandbox.executions.get(), "sandbox must not be invoked when blocked by D2 guard");

        // User sends a confirmation message -> PENDING becomes CONFIRMED
        manager.onUserMessage("sess-d2");
        assertEquals(ToolCallAsyncTaskManager.RESUME_STATE_CONFIRMED,
                manager.loadTaskData("st-job-1").orElseThrow().resumeConfirmationState);

        // Next user turn resumes -> allowed and atomically consumes confirmation (CAS)
        var userCtx = ExecutionContext.builder()
                .sessionId("sess-d2")
                .asyncTaskManager(manager)
                .sandbox(sandbox)
                .build();
        var resumed = executor.execute(bashTool, bashCall("python3 run.py --resume", true), userCtx);
        assertTrue(resumed.isPending());
        assertEquals(1, sandbox.executions.get());
        var consumed = manager.loadTaskData("st-job-1").orElseThrow();
        assertEquals(ToolCallAsyncTaskManager.RESUME_STATE_CONSUMED, consumed.resumeConfirmationState);
        assertEquals("st-job-2", consumed.resumedByJobId);

        // Second CAS consume attempt on same job must fail
        assertFalse(manager.consumeResumeConfirmation("sess-d2", "st-job-1", "st-job-3"));
        var dupGuard = manager.checkBackgroundSubmissionGuard("sess-d2", false, "st-job-1", "python3 run.py");
        assertTrue(dupGuard.isPresent() && dupGuard.get().contains("RESUME_ALREADY_CONSUMED"));

        // Expired confirmation returns RESUME_CHECKPOINT_EXPIRED
        var expInit = ToolCallResult.pending("st-job-exp", "started")
                .withStats("sandboxTask", "true")
                .withStats("sandboxTaskId", "st-job-exp")
                .withStats("checkpointPath", "/workspace/.core-ai/jobs/st-job-exp/checkpoint.json");
        manager.resumeConfirmationTtlMs = -1000L;
        manager.storeTask(new ToolCallAsyncTask("st-job-exp", bashTool, bashCall("python3 exp.py", true), expInit), "sess-exp");
        manager.pollTask("st-job-exp");
        var expGuard = manager.checkBackgroundSubmissionGuard("sess-exp", false, "st-job-exp", "python3 exp.py");
        assertTrue(expGuard.isPresent() && expGuard.get().contains("RESUME_CHECKPOINT_EXPIRED"), String.valueOf(expGuard));
    }

    @Test
    void waitCoordinatorDifferentiatesSandboxCapFromNonSandboxCap() {
        var persistence = new InMemoryPersistence();
        var manager = new ToolCallAsyncTaskManager(persistence);
        manager.waitPollIntervalMs = 20L;
        var bashTool = ShellCommandTool.builder().build();
        manager.registerTool(bashTool);
        manager.sandboxTaskPoller = (sid, tid) -> ToolCallResult.pending(tid, "running");

        var sandboxInitial = ToolCallResult.pending("st-wait-1", "started")
                .withStats("sandboxTask", "true")
                .withStats("sandboxTaskId", "st-wait-1")
                .withStats("deadlineAtMs", System.currentTimeMillis() + 600_000L)
                .withStats("progressJson", "{\"completed\":10,\"total\":100}");
        manager.storeTask(new ToolCallAsyncTask("st-wait-1", bashTool, bashCall("sleep 99", true), sandboxInitial), "sess-wait");

        // Configure sandbox cap smaller than non-sandbox cap to test differentiation quickly
        TaskAwaitCoordinator.configure(500L, 120L);
        var context = ExecutionContext.builder()
                .sessionId("sess-wait")
                .asyncTaskManager(manager)
                .waitCapability(WaitCapability.ENABLED)
                .build();

        var start = System.currentTimeMillis();
        var waitRes = AsyncTaskOutputTool.builder().build().execute(
                "{\"action\":\"wait\",\"task_id\":\"st-wait-1\",\"timeout_ms\":600000}", context);
        var elapsed = System.currentTimeMillis() - start;

        assertTrue(waitRes.isFailed());
        assertEquals("WAIT_TIMEOUT", waitRes.getStats().get("errorCode"));
        assertTrue(elapsed < 450L, "sandbox wait should clamp to sandbox cap (120ms), took " + elapsed + "ms");
        assertTrue(waitRes.getResult().contains("progress={\"completed\":10,\"total\":100}"), waitRes.getResult());
        assertTrue(waitRes.getResult().contains("do NOT use bash sleep"), waitRes.getResult());
    }

    @Test
    void sleepSoftHintAndSyncTimeoutEnrichmentWorkOnSandboxPath() {
        var persistence = new InMemoryPersistence();
        var manager = new ToolCallAsyncTaskManager(persistence);
        var bashTool = ShellCommandTool.builder().build();
        manager.registerTool(bashTool);

        var openJob = ToolCallResult.pending("st-active-1", "started")
                .withStats("sandboxTask", "true")
                .withStats("sandboxTaskId", "st-active-1");
        manager.storeTask(new ToolCallAsyncTask("st-active-1", bashTool, bashCall("python3 work.py", true), openJob), "sess-sleep");

        var observed = new ArrayList<String>();
        ToolExecutor.setSleepPollListener((sid, jobs, secs, timedOut) ->
                observed.add(sid + ":" + jobs + ":" + secs + ":" + timedOut));

        var executor = new ToolExecutor(List.of(), null, s -> { }, () -> null);

        // 1) Normal completion with `sleep 45` -> NOT blocked, soft hint appended, listener fired
        var okSandbox = new StubSandbox(ToolCallResult.completed("tail output"));
        var ctx = ExecutionContext.builder().sessionId("sess-sleep").asyncTaskManager(manager).sandbox(okSandbox).build();
        var res = executor.execute(bashTool, bashCall("sleep 45; tail -5 out.log", false), ctx);
        assertTrue(res.isCompleted());
        assertTrue(res.getResult().contains("[Hint] Active background job(s) detected: [st-active-1]"), res.getResult());
        assertEquals(List.of("sess-sleep:[st-active-1]:45:false"), observed);

        // 2) Sync timeout on `sleep 300` -> enriched with SYNC_COMMAND_TIMEOUT & active job hint
        var timeoutSandbox = new StubSandbox(ToolCallResult.hardFailed("Sandbox execution timeout: timed out")
                .withStats("sandboxStatus", "timeout"));
        var ctx2 = ExecutionContext.builder().sessionId("sess-sleep").asyncTaskManager(manager).sandbox(timeoutSandbox).build();
        var tRes = executor.execute(bashTool, bashCall("sleep 300; tail -5 out.log", false), ctx2);
        assertTrue(tRes.isFailed());
        assertEquals("SYNC_COMMAND_TIMEOUT", tRes.getStats().get("errorCode"));
        assertTrue(tRes.getResult().contains("SYNC_COMMAND_TIMEOUT"), tRes.getResult());
        assertTrue(tRes.getResult().contains("st-active-1"), tRes.getResult());
        assertEquals(2, observed.size());
        assertEquals("sess-sleep:[st-active-1]:300:true", observed.get(1));
    }

    @Test
    void backgroundSubmissionAdmitsCheaplyUnderShortRunBudgetAndPythonExposesTimeoutMs() {
        var bashTool = ShellCommandTool.builder().build();
        var pythonTool = PythonScriptTool.builder().build();
        assertTrue(pythonTool.getParameters().stream().anyMatch(p -> "timeout_ms".equals(p.getName())));
        assertEquals(10_000L, bashTool.getRequestedTimeoutMs("{\"command\":\"echo 1\",\"run_in_background\":true,\"timeout\":7200000}"));
        assertEquals(10_000L, pythonTool.getRequestedTimeoutMs("{\"code\":\"print(1)\",\"async\":true,\"timeout_ms\":7200000}"));
        assertEquals(600_000L, pythonTool.getRequestedTimeoutMs("{\"code\":\"print(1)\",\"timeout_ms\":9000000}"));

        // RunBudget with 60s remaining must admit a 2h background job submission (cheap 10s admission)
        var timeBudget = TimeBudget.ofMillis(60_000L, 5_000L, System.nanoTime(), Instant.now(), System::nanoTime);
        var budget = new RunBudget(timeBudget, null, null, null, 0);
        var sandbox = new StubSandbox(ToolCallResult.pending("st-2h", "started")
                .withStats("sandboxTask", "true").withStats("sandboxTaskId", "st-2h"));
        var executor = new ToolExecutor(List.of(), null, s -> { }, () -> null);
        var ctx = ExecutionContext.builder().runBudget(budget).sandbox(sandbox).build();

        var call = FunctionCall.of("c-1", "function", ShellCommandTool.TOOL_NAME,
                "{\"command\":\"python3 long.py\",\"run_in_background\":true,\"timeout\":7200000}");
        var result = executor.execute(bashTool, call, ctx);
        assertTrue(result.isPending(), result.getResult());
        assertEquals(1, sandbox.executions.get());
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

    private static final class StubSandbox implements Sandbox {
        final AtomicInteger executions = new AtomicInteger();
        private final ToolCallResult result;

        StubSandbox(ToolCallResult result) {
            this.result = result;
        }

        @Override
        public boolean shouldIntercept(String toolName) {
            return true;
        }

        @Override
        public ToolCallResult execute(String toolName, String arguments, ExecutionContext context) {
            executions.incrementAndGet();
            return result.snapshotCopy();
        }

        @Override
        public SandboxStatus getStatus() {
            return SandboxStatus.READY;
        }

        @Override
        public String getId() {
            return "sb-test";
        }

        @Override
        public String hostname() {
            return "sb-test";
        }

        @Override
        public void materializeSkill(String name, String version, byte[] tarBytes) {
        }

        @Override
        public SandboxFile downloadFile(String path) {
            return null;
        }

        @Override
        public void uploadFile(String path, byte[] content) {
        }

        @Override
        public String ip() {
            return "127.0.0.1";
        }

        @Override
        public int port() {
            return 8080;
        }

        @Override
        public String image() {
            return "test";
        }

        @Override
        public String startMcpServer(String id, String command, List<String> args, Map<String, String> env, int timeoutSeconds) {
            return id;
        }

        @Override
        public void stopMcpServer(String id) {
        }

        @Override
        public String getMcpEndpoint() {
            return "";
        }

        @Override
        public void bind(SandboxBinding binding) {
        }

        @Override
        public void unbind() {
        }

        @Override
        public void close() {
        }
    }
}
