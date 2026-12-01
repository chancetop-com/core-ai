package ai.core.server.asynctask;

import ai.core.llm.domain.FunctionCall;
import ai.core.persistence.PersistenceProvider;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxBinding;
import ai.core.sandbox.SandboxConfig;
import ai.core.sandbox.SandboxFile;
import ai.core.sandbox.SandboxProvider;
import ai.core.sandbox.SandboxStatus;
import ai.core.server.messaging.OwnershipStore;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.sandbox.SandboxBindingStore;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.sandbox.SandboxServiceDependencies;
import ai.core.tool.ToolCallAsyncTask;
import ai.core.tool.ToolCallResult;
import ai.core.tool.tools.ShellCommandTool;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies M-2 (O(1) active index without N+1 DB reads), B-2 (post-restart claim + reattach existing
 * sandbox only + throttled renewal), C1-A (checkpoint archive on BUDGET_EXHAUSTED), and D2 rich notification XML.
 *
 * @author stephen
 */
class AsyncToolTaskLongJobTest {
    private static FunctionCall call() {
        return FunctionCall.of("c-1", "function", ShellCommandTool.TOOL_NAME,
                "{\"command\":\"python3 run.py\",\"run_in_background\":true}");
    }

    @Test
    void openSandboxTaskIndexIsO1AndBoundedByDeadline() {
        var persistence = new CountingPersistence();
        var service = new AsyncToolTaskService();
        service.persistence = persistence;
        var bash = ShellCommandTool.builder().build();
        service.manager().registerTool(bash);

        var initial = ToolCallResult.pending("st-idx-1", "running")
                .withStats("sandboxTask", "true")
                .withStats("sandboxTaskId", "st-idx-1")
                .withStats("deadlineAtMs", System.currentTimeMillis() + 600_000L);
        service.manager().storeTask(new ToolCallAsyncTask("st-idx-1", bash, call(), initial), "sess-1");

        // Reconcile once via pollOpenTasks, then verify subsequent hasOpenSandboxTask/isActiveSandboxJob do 0 loads!
        service.pollOpenTasks();
        int loadsAfterReconcile = persistence.loadAllCalls.get();
        for (int i = 0; i < 50; i++) {
            assertTrue(service.hasOpenSandboxTask("sess-1"));
            assertTrue(service.isActiveSandboxJob("sess-1", "st-idx-1"));
            assertFalse(service.isActiveSandboxJob("sess-1", "st-forged"));
            assertFalse(service.isActiveSandboxJob("sess-other", "st-idx-1"));
        }
        assertEquals(loadsAfterReconcile, persistence.loadAllCalls.get(),
                "M-2: hasOpenSandboxTask and isActiveSandboxJob must be O(1) memory reads");

        // Expired deadline beyond grace must no longer report active keepalive
        var expired = ToolCallResult.pending("st-exp", "running")
                .withStats("sandboxTask", "true")
                .withStats("sandboxTaskId", "st-exp")
                .withStats("deadlineAtMs", System.currentTimeMillis() - 120_000L);
        service.manager().storeTask(new ToolCallAsyncTask("st-exp", bash, call(), expired), "sess-expired");
        assertFalse(service.hasOpenSandboxTask("sess-expired"),
                "expired job past deadline + grace must not hold keepalive forever");
    }

    @Test
    void pollOpenTasksReattachesExistingSandboxAfterPodRestartAndEmitsRichBudgetExhaustedXml() {
        var persistence = new CountingPersistence();
        var bindingStore = new InMemoryBindingStore();
        bindingStore.saveBinding("sess-restart", "sb-existing");
        var ownershipStore = new InMemoryOwnershipStore();
        var ownershipRegistry = new SessionOwnershipRegistry(ownershipStore);

        var attachCalls = new AtomicInteger();
        var renewCalls = new AtomicInteger();
        var pollResult = new AtomicReference<>(ToolCallResult.pending("st-restart", "running")
                .withStats("progressJson", "{\"completed\":10,\"total\":100}"));

        SandboxProvider provider = new ReattachOnlyProvider("sb-existing", pollResult, attachCalls, renewCalls);

        var sandboxService = new SandboxService(provider, SandboxService.createDefaultConfig(), null,
                new SandboxServiceDependencies(null, null, null, null, bindingStore));
        try {
            var service = new AsyncToolTaskService();
            service.persistence = persistence;
            service.ownershipRegistry = ownershipRegistry;
            service.sandboxService = sandboxService;
            service.setAutoResumeEnabled(false);

            var dispatchedXml = new AtomicReference<String>();
            service.setNotificationDispatcher((sid, tid, tool, status, xml) -> {
                dispatchedXml.set(xml);
                return TaskNotificationDispatcher.Outcome.DISPATCHED;
            });

            var bash = ShellCommandTool.builder().build();
            service.manager().registerTool(bash);
            var initial = ToolCallResult.pending("st-restart", "started")
                    .withStats("sandboxTask", "true")
                    .withStats("sandboxTaskId", "st-restart")
                    .withStats("deadlineAtMs", System.currentTimeMillis() + 3_600_000L)
                    .withStats("effectiveTimeoutMs", 3_600_000L)
                    .withStats("logPath", "/workspace/.core-ai/jobs/st-restart/output.log")
                    .withStats("checkpointPath", "/workspace/.core-ai/jobs/st-restart/checkpoint.json");
            service.manager().storeTask(new ToolCallAsyncTask("st-restart", bash, call(), initial), "sess-restart");

            // Local sandboxService has NO sandbox yet (simulating freshly started pod after restart).
            assertFalse(sandboxService.hasSandbox("sess-restart"));

            // Tick 1: claims ownership, reattaches existing sandbox, polls, and renews lease!
            service.pollOpenTasks();
            assertEquals(1, attachCalls.get(), "B-2: must reattach existing sandbox");
            assertTrue(sandboxService.hasSandbox("sess-restart"));
            assertEquals(1, renewCalls.get(), "active job tick must trigger renewForActiveJob");

            // Tick 2 immediately after: renewal is throttled (5m interval), so renewCalls stays 1
            service.pollOpenTasks();
            assertEquals(1, renewCalls.get(), "renewal must be throttled within 5m interval");

            // Tick 3: runtime reports BUDGET_EXHAUSTED -> rich notification XML with D2 require-user-confirmation=true
            pollResult.set(ToolCallResult.failed("JOB_BUDGET_EXHAUSTED: budget reached")
                    .withStats("jobState", "BUDGET_EXHAUSTED")
                    .withStats("errorCode", "JOB_BUDGET_EXHAUSTED")
                    .withStats("effectiveTimeoutMs", 3_600_000L)
                    .withStats("progressJson", "{\"completed\":88,\"total\":100}")
                    .withStats("checkpointPath", "/workspace/.core-ai/jobs/st-restart/checkpoint.json")
                    .withStats("checkpointExists", Boolean.TRUE)
                    .withStats("logPath", "/workspace/.core-ai/jobs/st-restart/output.log")
                    .withStats("tailExcerpt", "saved checkpoint"));
            service.pollOpenTasks();

            var xml = dispatchedXml.get();
            assertTrue(xml != null && xml.contains("<status>budget_exhausted</status>"), xml);
            assertTrue(xml.contains("<error-code>JOB_BUDGET_EXHAUSTED</error-code>"), xml);
            assertTrue(xml.contains("<require-user-confirmation>true</require-user-confirmation>"), xml);
            assertTrue(xml.contains("<resumable>true</resumable>"), xml);
            assertTrue(xml.contains("<checkpoint-exists>true</checkpoint-exists>"), xml);
            assertTrue(xml.contains("<progress>{\"completed\":88,\"total\":100}</progress>"), xml);
            assertTrue(xml.contains("<next-action-hint>"), xml);
        } finally {
            sandboxService.shutdown();
        }
    }

    private static final class ReattachOnlyProvider implements SandboxProvider {
        private final String expectedSandboxId;
        private final AtomicReference<ToolCallResult> pollResult;
        private final AtomicInteger attachCalls;
        private final AtomicInteger renewCalls;

        ReattachOnlyProvider(String expectedSandboxId, AtomicReference<ToolCallResult> pollResult,
                             AtomicInteger attachCalls, AtomicInteger renewCalls) {
            this.expectedSandboxId = expectedSandboxId;
            this.pollResult = pollResult;
            this.attachCalls = attachCalls;
            this.renewCalls = renewCalls;
        }

        @Override
        public Sandbox acquire(SandboxConfig config, String sessionId, String userId) {
            throw new AssertionError("B-2 violation: restart reattach must NEVER acquire a new blank sandbox");
        }

        @Override
        public Optional<Sandbox> attach(String sandboxId, SandboxConfig config, String sessionId, String userId) {
            if (!expectedSandboxId.equals(sandboxId)) return Optional.empty();
            attachCalls.incrementAndGet();
            return Optional.of(new StubPollingSandbox(sandboxId, pollResult));
        }

        @Override
        public void renew(Sandbox sandbox, SandboxConfig config) {
            renewCalls.incrementAndGet();
        }

        @Override
        public void release(Sandbox sandbox) {
        }

        @Override
        public SandboxStatus getStatus(Sandbox sandbox) {
            return SandboxStatus.READY;
        }
    }

    private static final class CountingPersistence implements PersistenceProvider {
        final AtomicInteger loadAllCalls = new AtomicInteger();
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

        @Override
        public Map<String, String> loadAll(String prefix) {
            loadAllCalls.incrementAndGet();
            var out = new TreeMap<String, String>();
            map.forEach((k, v) -> {
                if (k.startsWith(prefix)) out.put(k, v);
            });
            return out;
        }
    }

    private static final class InMemoryBindingStore implements SandboxBindingStore {
        private final Map<String, String> bindings = new ConcurrentHashMap<>();

        @Override
        public void saveBinding(String sessionId, String sandboxId) {
            bindings.put(sessionId, sandboxId);
        }

        @Override
        public String getBinding(String sessionId) {
            return bindings.get(sessionId);
        }

        @Override
        public void deleteBinding(String sessionId) {
            bindings.remove(sessionId);
        }

        @Override
        public void deleteBindingStrict(String sessionId) {
            bindings.remove(sessionId);
        }
    }

    private static final class InMemoryOwnershipStore implements OwnershipStore {
        private final Map<String, String> owners = new ConcurrentHashMap<>();

        @Override
        public boolean claim(String sessionId, String hostname) {
            return owners.putIfAbsent(sessionId, hostname) == null || hostname.equals(owners.get(sessionId));
        }

        @Override
        public boolean renew(String sessionId, String hostname) {
            return hostname.equals(owners.get(sessionId));
        }

        @Override
        public String owner(String sessionId) {
            return owners.get(sessionId);
        }

        @Override
        public void release(String sessionId, String hostname) {
            owners.remove(sessionId, hostname);
        }
    }

    private static final class StubPollingSandbox implements Sandbox {
        private final String id;
        private final AtomicReference<ToolCallResult> pollResult;

        StubPollingSandbox(String id, AtomicReference<ToolCallResult> pollResult) {
            this.id = id;
            this.pollResult = pollResult;
        }

        @Override
        public boolean shouldIntercept(String toolName) {
            return true;
        }

        @Override
        public ToolCallResult execute(String toolName, String arguments, ai.core.agent.ExecutionContext context) {
            return ToolCallResult.completed("ok");
        }

        @Override
        public ToolCallResult pollTask(String taskId) {
            return pollResult.get().snapshotCopy();
        }

        @Override
        public SandboxStatus getStatus() {
            return SandboxStatus.READY;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public String hostname() {
            return id;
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
