package ai.core.server.workspace;

import ai.core.server.sandbox.agentsandbox.AgentSandboxClient;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceBootstrapRunnerTest {

    @Test
    void runsBootstrapOnceViaAsyncPollAndDoesNotAutoRerunWhenScriptHashChanges() {
        var workspace = WorkspaceRecord.create("user-1", "dev", "agent-1");
        workspace.bootstrapScript = "echo bootstrap-v1";
        workspace.startScript = "echo start-v1";

        var asyncCommands = new ArrayList<String>();
        var runner = new WorkspaceBootstrapRunner(host -> new FakeRuntimeClient(asyncCommands, false, false, true), 1800, 600, 10L);

        var first = runner.prepare(workspace, "10.0.0.1", false);
        assertNotNull(first.bootstrapCompletedAt());
        assertEquals(WorkspaceBootstrapRunner.sha256Hex("echo bootstrap-v1"), first.bootstrapScriptHash());
        assertEquals(WorkspaceBootstrapRunner.sha256Hex("echo start-v1"), first.startScriptHash());
        assertTrue(first.envFilePresent());
        assertTrue(first.lastBootstrapLog().contains("/workspace/.core-ai/logs/"));
        assertEquals(2, asyncCommands.size());

        workspace.bootstrapCompletedAt = first.bootstrapCompletedAt();
        workspace.bootstrapScriptHash = first.bootstrapScriptHash();
        workspace.bootstrapScript = "echo bootstrap-v2";
        assertTrue(WorkspaceBootstrapRunner.scriptChanged(workspace.bootstrapScript, workspace.bootstrapScriptHash));

        asyncCommands.clear();
        var second = runner.prepare(workspace, "10.0.0.1", false);
        assertEquals(1, asyncCommands.size());
        assertTrue(asyncCommands.getFirst().contains("start.sh"));
        assertEquals(first.bootstrapScriptHash(), second.bootstrapScriptHash());
    }

    @Test
    void failingBootstrapThrowsAndPreservesLogSnippet() {
        var workspace = WorkspaceRecord.create("user-1", "dev", "agent-1");
        workspace.bootstrapScript = "exit 2";
        var runner = new WorkspaceBootstrapRunner(host -> new FakeRuntimeClient(new ArrayList<>(), true, false, false), 1800, 600, 10L);

        var failure = assertThrows(WorkspaceBootstrapRunner.BootstrapFailure.class,
                () -> runner.prepare(workspace, "10.0.0.1", false));

        assertEquals(WorkspaceException.BOOTSTRAP_FAILED, failure.errorCode);
        assertNull(failure.state.bootstrapCompletedAt());
        assertTrue(failure.state.lastBootstrapLog().contains("bootstrap boom"));
        assertFalse(failure.state.envFilePresent());
    }

    @Test
    void retriesUntilRuntimeAcceptsConnections() {
        var workspace = WorkspaceRecord.create("user-1", "dev", "agent-1");
        var client = new FakeRuntimeClient(new ArrayList<>(), false, false, true);
        client.probeFailuresRemaining = 2;
        var runner = new WorkspaceBootstrapRunner(host -> client, 1800, 600, 10L, 5);

        var state = runner.prepare(workspace, "10.0.0.1", false);

        assertNotNull(state.bootstrapCompletedAt());
        assertEquals(3, client.probeAttempts);
        assertEquals(0, client.probeFailuresRemaining);
    }

    @Test
    void failsWhenRuntimeNeverAcceptsConnections() {
        var workspace = WorkspaceRecord.create("user-1", "dev", "agent-1");
        var client = new FakeRuntimeClient(new ArrayList<>(), false, false, true);
        client.probeFailuresRemaining = Integer.MAX_VALUE;
        var runner = new WorkspaceBootstrapRunner(host -> client, 1800, 600, 10L, 1);

        var failure = assertThrows(RuntimeException.class, () -> runner.prepare(workspace, "10.0.0.1", false));

        assertTrue(failure.getMessage().contains("did not accept connections"));
        assertTrue(client.probeFailuresRemaining > 0);
    }

    @Test
    void wrapperRedirectsStderrAndRotatesToLatestTwentyLogs() {
        var cmd = WorkspaceBootstrapRunner.buildScriptWrapper("bootstrap",
                "/workspace/.core-ai/bootstrap.sh", "/workspace/.core-ai/logs/bootstrap-20261128-000000.log");

        assertTrue(cmd.contains(">> '/workspace/.core-ai/logs/bootstrap-20261128-000000.log' 2>&1"));
        assertTrue(cmd.contains("tail -n +21 | xargs -r rm -f"));
        assertTrue(cmd.contains("CORE_AI_EXIT_CODE="));
    }

    @Test
    void templatesCommandGuardsAgainstOverwritingExistingFiles() {
        var cmd = WorkspaceTemplates.buildEnsureCommand();

        assertTrue(cmd.contains("[ ! -e /workspace/AGENTS.md ]"));
        assertTrue(cmd.contains("[ ! -e /workspace/.core-ai/NOTES.md ]"));
    }

    @Test
    void failingStartBlocksReadyRejectsToolCallsAndRecoversOnRetryWithoutRecreatingVolume() {
        var workspaces = new InMemoryWorkspaces();
        var volumes = new InMemoryVolumes();
        var bindings = new InMemoryBindings();
        var leases = new InMemoryLeases();
        var events = new InMemoryEvents();
        var usage = new InMemoryUsage();
        var provisioner = new InMemoryProvisioner();
        var runtimes = new FakeRuntimeManager();

        var failStart = new AtomicInteger(1);
        var runner = new WorkspaceBootstrapRunner(
                host -> new FakeRuntimeClient(new ArrayList<>(), false, failStart.get() > 0, true), 1800, 600, 10L);
        var config = new WorkspaceConfig();
        config.enabled = true;
        var service = new WorkspaceService(
                new WorkspaceStores(workspaces, volumes, bindings, events, leases, usage),
                new WorkspaceService.RuntimeDeps(provisioner, runtimes, null, runner), config, Runnable::run);

        var created = service.create("user-1", new WorkspaceCreateSpec("ws-err", "agent-1", 16, null, 15,
                "echo boot", "exit 1", null));
        var volGen = created.activeVolumeGeneration;

        var wakeErr = assertThrows(WorkspaceException.class, () -> service.wake("user-1", created.id));
        assertEquals(WorkspaceException.START_FAILED, wakeErr.errorCode);
        var failed = service.get("user-1", created.id);
        assertEquals(WorkspaceRuntimeStatus.ERROR, failed.runtimeStatus);
        assertEquals(WorkspaceException.START_FAILED, failed.errorCode);
        assertEquals(volGen, failed.activeVolumeGeneration);
        assertNotNull(failed.lastBootstrapLog);

        var toolErr = assertThrows(WorkspaceException.class,
                () -> service.beginTurn("user-1", created.id, "session-1", true));
        assertEquals(WorkspaceException.START_FAILED, toolErr.errorCode);

        failStart.set(0);
        service.update("user-1", created.id, null, null, null, "echo fixed");
        var recovered = service.retry("user-1", created.id, false);
        assertEquals(WorkspaceRuntimeStatus.READY, recovered.runtimeStatus);
        assertNull(recovered.errorCode);
        assertEquals(volGen, recovered.activeVolumeGeneration);
        assertNotNull(recovered.lastWokenAt);
    }

    @Test
    void queuedWakeIsSharedWithAnotherReplicaUntilInitializationCompletes() throws Exception {
        var test = new WakeTest();
        var owner = test.replica(test.queue::add);
        var other = test.replica(Runnable::run);
        var id = owner.create("user-1", "dev", null, 16, null).id;
        owner.update("user-1", id, null, null, "echo boot", "echo start");
        assertEquals(WorkspaceRuntimeStatus.PROVISIONING, owner.wakeAsync("user-1", id).runtimeStatus);
        other.wakeAsync("user-1", id);
        assertEquals(1, test.queue.size());

        var waiter = test.waitForRuntime(other, id);
        try {
            test.queue.getFirst().run();
            var binding = waiter.get(3, TimeUnit.SECONDS);
            assertEquals(1L, binding.runtimeGeneration);
            assertEquals(WorkspaceRuntimeStatus.READY, owner.get("user-1", id).runtimeStatus);
            assertEquals(1, test.runtimes.starts);
            assertEquals(2, test.scripts.size());
            assertEquals(0, test.runtimes.deletes);
        } finally {
            waiter.cancel(true);
        }
    }

    @Test
    void concurrentWakeReportsOriginalTimeoutAndOnlyOwnerCleansUp() throws Exception {
        var test = new WakeTest();
        var owner = test.replica(test.queue::add);
        var other = test.replica(Runnable::run);
        var id = owner.create("user-1", "dev", null, 16, null).id;
        test.runtimes.onWait = () -> {
            throw new IllegalStateException("disk attach timed out");
        };
        owner.wakeAsync("user-1", id);
        var waiter = test.waitForRuntime(other, id);
        try {
            test.queue.getFirst().run();
            var failure = assertThrows(ExecutionException.class, () -> waiter.get(3, TimeUnit.SECONDS));
            var cause = assertInstanceOf(WorkspaceException.class, failure.getCause());
            assertEquals(WorkspaceException.WAKE_FAILED, cause.errorCode);
            assertTrue(cause.getMessage().contains("disk attach timed out"));
            assertTrue(owner.get("user-1", id).errorMessage.contains("disk attach timed out"));
            assertEquals(1, test.runtimes.starts);
            assertEquals(1, test.runtimes.deletes);
        } finally {
            waiter.cancel(true);
        }
    }

    @Test
    void expiredWakeCannotReplaceNewerBindingOrBootstrapState() {
        var test = new WakeTest();
        var service = test.replica(test.queue::add);
        var id = service.create("user-1", "dev", null, 16, null).id;
        test.runtimes.onWait = () -> {
            test.workspaces.updateRuntimeState(id, WorkspaceRuntimeStatus.READY, 2L, null, null);
            test.bindings.upsert(WorkspaceBindingRecord.create(id, "new-sandbox", "fake", 2L));
            test.runtimes.hosts.put("new-sandbox", "10.0.0.100");
        };
        service.wakeAsync("user-1", id);
        test.queue.getFirst().run();

        assertEquals(2L, service.get("user-1", id).runtimeGeneration);
        assertEquals("new-sandbox", test.bindings.get(id).orElseThrow().sandboxId);
        assertNull(service.get("user-1", id).bootstrapCompletedAt);
        assertEquals(Map.of("new-sandbox", "10.0.0.100"), test.runtimes.hosts);
        assertEquals(1, test.runtimes.deletes);
    }

    @Test
    void lateFailureNeverCleansUpAnAlreadyPublishedRuntime() {
        var test = new WakeTest();
        var service = test.replica(test.queue::add);
        var id = service.create("user-1", "dev", null, 16, null).id;
        test.runtimes.onWait = () -> {
            var name = test.runtimes.hosts.keySet().iterator().next();
            test.bindings.upsert(WorkspaceBindingRecord.create(id, name, "fake", 1L));
            test.workspaces.updateRuntimeState(id, WorkspaceRuntimeStatus.READY, 1L, null, null);
            throw new IllegalStateException("delayed timeout");
        };
        service.wakeAsync("user-1", id);
        test.queue.getFirst().run();
        assertEquals(WorkspaceRuntimeStatus.READY, service.get("user-1", id).runtimeStatus);
        assertEquals(0, test.runtimes.deletes);
        assertEquals(1L, service.ensureRuntime("user-1", id).runtimeGeneration);
    }

    @Test
    void lateFailureCannotOverwriteFirstError() {
        var test = new WakeTest();
        var service = test.replica(test.queue::add);
        var id = service.create("user-1", "dev", null, 16, null).id;
        test.runtimes.onWait = () -> {
            test.workspaces.updateRuntimeState(id, WorkspaceRuntimeStatus.ERROR, 1L, WorkspaceException.WAKE_FAILED, "first failure");
            throw new IllegalStateException("sandbox not found");
        };
        service.wakeAsync("user-1", id);
        test.queue.getFirst().run();
        assertEquals("first failure", service.get("user-1", id).errorMessage);
    }

    @Test
    void rejectedWakeAndFailedPreflightDoNotLeaveProvisioningStuck() {
        var test = new WakeTest();
        var service = test.replica(command -> {
            throw new RejectedExecutionException("executor stopped");
        });
        var id = service.create("user-1", "dev", null, 16, null).id;
        assertThrows(RuntimeException.class, () -> service.wakeAsync("user-1", id));
        assertEquals(WorkspaceRuntimeStatus.ERROR, service.get("user-1", id).runtimeStatus);
        test.config.maxRunningPerUser = 0;
        var retry = test.replica(Runnable::run);
        retry.retryAsync("user-1", id, false);
        assertEquals(WorkspaceException.QUOTA_EXCEEDED, retry.get("user-1", id).errorCode);
        assertEquals(WorkspaceRuntimeStatus.ERROR, retry.get("user-1", id).runtimeStatus);
        assertEquals(0, test.runtimes.starts);
    }

    @Test
    void sweeperExpiresAbandonedWakeAndQueuedWorkerCannotRestartIt() {
        var test = new WakeTest();
        var service = test.replica(test.queue::add);
        var id = service.create("user-1", "dev", null, 16, null).id;
        service.wakeAsync("user-1", id);
        test.workspaces.get(id).orElseThrow().updatedAt = ZonedDateTime.now().minusHours(2);
        service.runLifecycleSweep();
        assertEquals(WorkspaceRuntimeStatus.ERROR, service.get("user-1", id).runtimeStatus);
        test.queue.getFirst().run();
        assertEquals(0, test.runtimes.starts);
        assertEquals(WorkspaceRuntimeStatus.READY, service.retry("user-1", id, false).runtimeStatus);
        assertEquals(2, service.get("user-1", id).runtimeGeneration);
    }

    private static final class WakeTest {
        private final InMemoryWorkspaces workspaces = new InMemoryWorkspaces();
        private final InMemoryBindings bindings = new InMemoryBindings();
        private final WorkspaceStores stores = new WorkspaceStores(workspaces, new InMemoryVolumes(), bindings,
                new InMemoryEvents(), new InMemoryLeases(), new InMemoryUsage());
        private final WorkspaceConfig config = new WorkspaceConfig();
        private final List<String> scripts = new ArrayList<>();
        private final List<Runnable> queue = new ArrayList<>();
        private final FakeRuntimeManager runtimes = new FakeRuntimeManager();

        private WorkspaceService replica(Executor executor) {
            config.enabled = true;
            var runner = new WorkspaceBootstrapRunner(
                    host -> new FakeRuntimeClient(scripts, false, false, true), 1800, 600, 10L);
            return new WorkspaceService(stores, new WorkspaceService.RuntimeDeps(new InMemoryProvisioner(), runtimes, null, runner),
                    config, executor);
        }

        private FutureTask<WorkspaceBindingRecord> waitForRuntime(WorkspaceService replica, String id) throws InterruptedException {
            var waiter = new FutureTask<>(() -> replica.ensureRuntime("user-1", id));
            var observed = workspaces.observeRead();
            Thread.startVirtualThread(waiter);
            try {
                assertTrue(observed.await(3, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> waiter.get(150, TimeUnit.MILLISECONDS));
                return waiter;
            } catch (Throwable failure) {
                waiter.cancel(true);
                throw failure;
            }
        }
    }

    private static final class FakeRuntimeClient implements WorkspaceBootstrapRunner.RuntimeClient {
        private final List<String> asyncCommands;
        private final boolean failBootstrap;
        private final boolean failStart;
        private final boolean envPresent;
        private final Map<String, ToolCallResult> tasks = new HashMap<>();
        private final Map<String, Integer> polls = new HashMap<>();
        private int seq;
        private int probeFailuresRemaining;
        private int probeAttempts;

        private FakeRuntimeClient(List<String> asyncCommands, boolean failBootstrap, boolean failStart, boolean envPresent) {
            this.asyncCommands = asyncCommands;
            this.failBootstrap = failBootstrap;
            this.failStart = failStart;
            this.envPresent = envPresent;
        }

        @Override
        public ToolCallResult execute(String toolName, String arguments) {
            if (arguments.contains("CORE_AI_RUNTIME_READY")) {
                probeAttempts++;
                if (probeFailuresRemaining > 0) {
                    probeFailuresRemaining--;
                    throw new IllegalStateException("Connect timed out");
                }
                return ToolCallResult.completed("CORE_AI_RUNTIME_READY\n");
            }
            if (arguments.contains("\"run_in_background\":true")) {
                asyncCommands.add(arguments);
                var rawId = "task-" + (++seq);
                var isBootstrap = arguments.contains("bootstrap.sh");
                var shouldFail = isBootstrap ? failBootstrap : failStart;
                var logLine = shouldFail ? (isBootstrap ? "bootstrap boom" : "start boom") : "ok";
                var logPath = "/workspace/.core-ai/logs/" + (isBootstrap ? "bootstrap" : "start") + "-test.log";
                var output = "CORE_AI_EXIT_CODE=" + (shouldFail ? 1 : 0) + "\n"
                        + "CORE_AI_LOG_FILE=" + logPath + "\n"
                        + "---CORE_AI_LOG_TAIL---\n" + logLine + "\n";
                tasks.put(rawId, ToolCallResult.completed(output));
                polls.put(rawId, 0);
                return ToolCallResult.pending("st-" + rawId, "submitted")
                        .withStats("sandboxTaskId", rawId);
            }
            if (arguments.contains("/workspace/.core-ai/env")) {
                return ToolCallResult.completed(envPresent ? "PRESENT\n" : "ABSENT\n");
            }
            return ToolCallResult.completed("");
        }

        @Override
        public ToolCallResult pollTask(String taskId) {
            var count = polls.merge(taskId, 1, Integer::sum);
            if (count == 1) return ToolCallResult.pending(taskId, "running");
            return tasks.getOrDefault(taskId, ToolCallResult.failed("not found"));
        }

        @Override
        public ToolCallResult cancelTask(String taskId) {
            return ToolCallResult.failed("CANCELLED");
        }

        @Override
        public void close() {
        }
    }

    private static final class FakeRuntimeManager extends WorkspaceRuntimeManager {
        private final Map<String, String> hosts = new HashMap<>();
        private int starts;
        private int deletes;
        private Runnable onWait;

        private FakeRuntimeManager() {
            super(null, null, null);
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String create(WorkspaceRuntimeSpec spec) {
            starts++;
            var name = name(spec);
            hosts.put(name, "10.0.0.99");
            return name;
        }

        @Override
        public void waitReady(String name, int timeoutSeconds) {
            if (onWait != null) onWait.run();
        }

        @Override
        public void delete(String name) {
            deletes++;
            hosts.remove(name);
        }

        @Override
        public Optional<AgentSandboxClient.SandboxCR> get(String name) {
            return hosts.containsKey(name) ? Optional.of(new AgentSandboxClient.SandboxCR()) : Optional.empty();
        }

        @Override
        public Optional<String> endpointHost(String name) {
            return Optional.ofNullable(hosts.get(name));
        }
    }

    private static final class InMemoryWorkspaces implements WorkspaceStore {
        private final Map<String, WorkspaceRecord> rows = new HashMap<>();
        private CountDownLatch observed;

        CountDownLatch observeRead() {
            synchronized (this) {
                observed = new CountDownLatch(1);
                return observed;
            }
        }

        @Override
        public Optional<WorkspaceRecord> get(String id) {
            synchronized (this) {
                if (observed != null) observed.countDown();
                return Optional.ofNullable(rows.get(id));
            }
        }

        @Override
        public Optional<WorkspaceRecord> findDefault(String ownerUserId, String agentId) {
            return Optional.empty();
        }

        @Override
        public Optional<WorkspaceRecord> findByName(String ownerUserId, String name) {
            return Optional.empty();
        }

        @Override
        public List<WorkspaceRecord> listByOwner(String ownerUserId) {
            return listByOwner(ownerUserId, false);
        }

        @Override
        public List<WorkspaceRecord> listByOwner(String ownerUserId, boolean includeDeleted) {
            return rows.values().stream()
                    .filter(w -> w.ownerUserId.equals(ownerUserId) && (includeDeleted || !w.deleted()))
                    .toList();
        }

        @Override
        public List<WorkspaceRecord> listActive() {
            return rows.values().stream().filter(w -> !w.deleted()).toList();
        }

        @Override
        public List<WorkspaceRecord> listDeletedBefore(ZonedDateTime cutoff) {
            return List.of();
        }

        @Override
        public boolean insertIfAbsent(WorkspaceRecord workspace) {
            return rows.putIfAbsent(workspace.id, workspace) == null;
        }

        @Override
        public void update(WorkspaceRecord workspace) {
            rows.put(workspace.id, workspace);
        }

        @Override
        public void updateVolumeState(String id, WorkspaceVolumeStatus status, Long activeVolumeGeneration,
                                      String errorCode, String errorMessage) {
            var w = rows.get(id);
            if (w == null) return;
            w.volumeStatus = status;
            w.activeVolumeGeneration = activeVolumeGeneration;
        }

        @Override
        public void updateRuntimeState(String id, WorkspaceRuntimeStatus status, long runtimeGeneration,
                                       String errorCode, String errorMessage) {
            var w = rows.get(id);
            if (w == null) return;
            w.runtimeStatus = status;
            w.runtimeGeneration = runtimeGeneration;
            w.errorCode = errorCode;
            w.errorMessage = errorMessage;
        }

        @Override
        public void updateBootstrapState(String id, WorkspaceBootstrapState state) {
            var w = rows.get(id);
            if (w == null) return;
            w.bootstrapCompletedAt = state.bootstrapCompletedAt();
            w.bootstrapScriptHash = state.bootstrapScriptHash();
            w.startScriptHash = state.startScriptHash();
            w.lastBootstrapLog = state.lastBootstrapLog();
            w.envFilePresent = state.envFilePresent();
        }

        @Override
        public void touchLastUsed(String id, ZonedDateTime at) {
            var w = rows.get(id);
            if (w != null) w.lastUsedAt = at;
        }

        @Override
        public void touchWoken(String id, ZonedDateTime at) {
            var w = rows.get(id);
            if (w != null) w.lastWokenAt = at;
        }

        @Override
        public void touchSlept(String id, ZonedDateTime at) {
            var w = rows.get(id);
            if (w != null) w.lastSleptAt = at;
        }

        @Override
        public boolean softDelete(String id, ZonedDateTime at) {
            return false;
        }

        @Override
        public boolean restore(String id) {
            return false;
        }

        @Override
        public boolean purge(String id) {
            return false;
        }

        @Override
        public void makeDefault(String ownerUserId, String agentId, String id) {
        }
    }

    private static final class InMemoryVolumes implements WorkspaceVolumeStore {
        private final Map<String, WorkspaceVolumeRecord> rows = new HashMap<>();

        @Override
        public Optional<WorkspaceVolumeRecord> get(String workspaceId, long volumeGeneration) {
            return Optional.ofNullable(rows.get(workspaceId + ":" + volumeGeneration));
        }

        @Override
        public Optional<WorkspaceVolumeRecord> active(String workspaceId) {
            return rows.values().stream().filter(v -> v.workspaceId.equals(workspaceId)).findFirst();
        }

        @Override
        public List<WorkspaceVolumeRecord> listByWorkspace(String workspaceId) {
            return rows.values().stream().filter(v -> v.workspaceId.equals(workspaceId)).toList();
        }

        @Override
        public List<WorkspaceVolumeRecord> listByStatus(WorkspaceVolumeStatus status) {
            return List.of();
        }

        @Override
        public boolean insertIfAbsent(WorkspaceVolumeRecord volume) {
            rows.put(volume.workspaceId + ":" + volume.volumeGeneration, volume);
            return true;
        }

        @Override
        public void update(WorkspaceVolumeRecord volume) {
            rows.put(volume.workspaceId + ":" + volume.volumeGeneration, volume);
        }

        @Override
        public void updateStatus(String workspaceId, long volumeGeneration, WorkspaceVolumeStatus status) {
            var v = rows.get(workspaceId + ":" + volumeGeneration);
            if (v != null) v.status = status;
        }

        @Override
        public void markDeleted(String workspaceId, long volumeGeneration, WorkspaceVolumeStatus status) {
        }
    }

    private static final class InMemoryBindings implements WorkspaceBindingStore {
        private final Map<String, WorkspaceBindingRecord> rows = new HashMap<>();

        @Override
        public Optional<WorkspaceBindingRecord> get(String workspaceId) {
            return Optional.ofNullable(rows.get(workspaceId));
        }

        @Override
        public void upsert(WorkspaceBindingRecord binding) {
            rows.put(binding.workspaceId, binding);
        }

        @Override
        public boolean clearSessionIfBound(String workspaceId, String sessionId, ZonedDateTime at) {
            return false;
        }

        @Override
        public boolean rebindSession(String workspaceId, String sandboxId, long runtimeGeneration, String sessionId, ZonedDateTime at) {
            return false;
        }

        @Override
        public void delete(String workspaceId) {
            rows.remove(workspaceId);
        }
    }

    private static final class InMemoryLeases implements WorkspaceLeaseStore {
        @Override
        public Optional<WorkspaceLeaseRecord> get(String workspaceId) {
            return Optional.empty();
        }

        @Override
        public boolean insert(WorkspaceLeaseRecord lease) {
            return true;
        }

        @Override
        public boolean replace(String workspaceId, String expectedToken, WorkspaceLeaseRecord lease) {
            return true;
        }

        @Override
        public boolean renew(String workspaceId, String leaseToken, ZonedDateTime expiresAt) {
            return true;
        }

        @Override
        public boolean release(String workspaceId, String leaseToken) {
            return true;
        }

        @Override
        public int releaseBySession(String sessionId) {
            return 0;
        }

        @Override
        public int releaseByWorkspace(String workspaceId) {
            return 0;
        }
    }

    private static final class InMemoryEvents implements WorkspaceEventStore {
        @Override
        public void append(WorkspaceEventRecord event) {
        }

        @Override
        public List<WorkspaceEventRecord> list(String workspaceId, int limit) {
            return List.of();
        }

        @Override
        public int deleteByWorkspace(String workspaceId) {
            return 0;
        }
    }

    private static final class InMemoryUsage implements WorkspaceUsageStore {
        @Override
        public Optional<WorkspaceUsageRecord> get(String workspaceId) {
            return Optional.empty();
        }

        @Override
        public Map<String, WorkspaceUsageRecord> listByWorkspaces(List<String> workspaceIds) {
            return Map.of();
        }

        @Override
        public void upsert(WorkspaceUsageRecord usage) {
        }

        @Override
        public void delete(String workspaceId) {
        }
    }

    private static final class InMemoryProvisioner implements WorkspaceProvisioner {
        @Override
        public String provider() {
            return "fake";
        }

        @Override
        public String volumeName(String workspaceId, long volumeGeneration) {
            return "ws-" + workspaceId + "-g" + volumeGeneration;
        }

        @Override
        public VolumeHandle ensureVolume(WorkspaceRecord workspace, long volumeGeneration) {
            return new VolumeHandle(volumeName(workspace.id, volumeGeneration), "Bound");
        }

        @Override
        public void deleteVolume(WorkspaceVolumeRecord volume) {
        }
    }
}
