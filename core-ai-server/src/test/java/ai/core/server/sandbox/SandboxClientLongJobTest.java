package ai.core.server.sandbox;

import ai.core.agent.ExecutionContext;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxBinding;
import ai.core.sandbox.SandboxConfig;
import ai.core.sandbox.SandboxFile;
import ai.core.sandbox.SandboxProvider;
import ai.core.sandbox.SandboxStatus;
import ai.core.server.sandboxhub.SessionTokenService;
import ai.core.tool.ToolCallResult;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies B-1 (short-timeout poll client + non-terminal null on transport/5xx),
 * M-4 (LazySandbox.pollTask never triggers acquire), M-5 (v2 protocol & health capabilities),
 * K4 (eviction policy respects sessionBusy), and B-2 (SessionTokenService restart recovery).
 *
 * @author stephen
 */
class SandboxClientLongJobTest {
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
        SandboxClient.configureLongJobPolicy(true, 7_200_000L);
    }

    @Test
    void pollTaskReturnsNullOn5xxAndTransportErrorsNeverTerminalFailed() throws IOException {
        var statusCode = new AtomicInteger(503);
        var seenProtocol = new AtomicReference<String>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tasks/", exchange -> {
            seenProtocol.set(exchange.getRequestHeaders().getFirst(SandboxClient.JOB_PROTOCOL_HEADER));
            int code = statusCode.get();
            byte[] body = (code == 200
                    ? "{\"status\":\"timeout\",\"job_state\":\"budget_exhausted\",\"task_id\":\"st-1\",\"result\":\"done\",\"checkpoint_exists\":true,\"graceful_exit\":true,\"progress\":{\"completed\":100,\"total\":200}}"
                    : "bad gateway").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var client = new SandboxClient("127.0.0.1", server.getAddress().getPort(), 1800);
        try {
            for (int code : List.of(502, 503, 504)) {
                statusCode.set(code);
                assertNull(client.pollTask("st-1"), "HTTP " + code + " must return null (unreachable), not terminal FAILED");
            }
            assertEquals("2", seenProtocol.get());

            statusCode.set(200);
            var term = client.pollTask("st-1");
            assertNotNull(term);
            assertTrue(term.isFailed());
            assertEquals("BUDGET_EXHAUSTED", term.getStats().get("jobState"));
            assertEquals("JOB_BUDGET_EXHAUSTED", term.getStats().get("errorCode"));
            assertEquals(Boolean.TRUE, term.getStats().get("checkpointExists"));
            assertEquals(Boolean.TRUE, term.getStats().get("gracefulExit"));
            assertEquals("{\"completed\":100,\"total\":200}", term.getStats().get("progressJson"));

            statusCode.set(404);
            var notFound = client.pollTask("st-missing");
            assertNotNull(notFound);
            assertTrue(notFound.isFailed());
            assertTrue(notFound.getResult().startsWith("task not found"));
        } finally {
            client.close();
        }

        // Transport error (closed port) must also return null, never hardFailed!
        server.stop(0);
        server = null;
        var deadClient = new SandboxClient("127.0.0.1", 1, 1800);
        try {
            assertNull(deadClient.pollTask("st-1"), "transport error must return null, never terminal FAILED");
        } finally {
            deadClient.close();
        }
    }

    @Test
    void executeSendsClientJobIdAndParsesClampedBudgetAndHealthCapabilities() throws IOException {
        var seenBody = new AtomicReference<String>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/execute", exchange -> {
            seenBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"status\":\"pending\",\"task_id\":\"st-echo\",\"result\":\"submitted\","
                    + "\"job_state\":\"running\",\"effective_timeout_ms\":7200000,\"policy_cap_ms\":7200000,"
                    + "\"budget_clamped\":true,\"log_path\":\"/workspace/.core-ai/jobs/st-echo/output.log\","
                    + "\"checkpoint_path\":\"/workspace/.core-ai/jobs/st-echo/checkpoint.json\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/health", exchange -> {
            byte[] body = ("{\"status\":\"ok\",\"bound\":true,\"sync_max_timeout_ms\":600000,"
                    + "\"async_max_timeout_ms\":7200000,\"async_default_timeout_ms\":600000,"
                    + "\"async_retention_ms\":7200000,\"max_async_tasks\":5,\"running_async_tasks\":2,"
                    + "\"token_expires_at\":1800000000}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var client = new SandboxClient("127.0.0.1", server.getAddress().getPort(), 30);
        try {
            var res = client.execute("run_bash_command",
                    "{\"command\":\"python3 run.py\",\"run_in_background\":true,\"timeout\":10800000}",
                    ExecutionContext.empty());
            assertTrue(seenBody.get().contains("\"client_job_id\":\"st-"), seenBody.get());
            assertTrue(res.isPending());
            assertEquals("st-echo", res.getTaskId());
            assertTrue(res.getResult().contains("WARNING [BUDGET_CLAMPED]"), res.getResult());
            assertTrue(res.getResult().contains("Do NOT use `sleep`"), res.getResult());
            assertEquals(7_200_000L, res.getStats().get("effectiveTimeoutMs"));

            var health = client.health();
            assertNotNull(health);
            assertEquals(Boolean.TRUE, health.bound());
            assertEquals(7_200_000L, health.asyncMaxTimeoutMs());
            assertEquals(5, health.maxAsyncTasks());
            assertEquals(2, health.runningAsyncTasks());
            assertEquals(1_800_000_000L, health.tokenExpiresAtEpochSeconds());
        } finally {
            client.close();
        }
    }

    @Test
    void lazySandboxPollTaskNeverAcquiresReplacementSandboxOnTermination() {
        var acquires = new AtomicInteger();
        SandboxProvider provider = new FailOnAcquireProvider(acquires);
        var manager = new SandboxManager(provider);
        var config = SandboxService.createDefaultConfig();

        // Unmaterialized LazySandbox -> pollTask returns null without acquiring
        var unmaterialized = new LazySandbox(config, manager, null, new LazySandbox.SessionIdentity("s-1", "u-1"));
        assertNull(unmaterialized.pollTask("st-1"));
        assertEquals(0, acquires.get());

        // Terminated delegate -> pollTask returns terminal "task not found" without acquiring
        var deadDelegate = new FakeSandbox("sb-dead", SandboxStatus.TERMINATED);
        var lazyDead = new LazySandbox(deadDelegate, config, manager,
                new LazySandbox.SandboxContext(null, new LazySandbox.SessionIdentity("s-2", "u-1"), null, null, 0));
        var deadResult = lazyDead.pollTask("st-1");
        assertNotNull(deadResult);
        assertTrue(deadResult.isFailed());
        assertTrue(deadResult.getResult().startsWith("task not found"));
        assertEquals(0, acquires.get());
    }

    @Test
    void evictionPolicySkipsSandboxWhenSessionBusyForActiveJob() {
        var service = new SandboxService();
        service.evictionMinIdleSeconds = 0;
        service.sessionBusy = sid -> "sess-busy".equals(sid);
        var policy = new SandboxEvictionPolicy(service);

        var entry = new SandboxManager.SandboxEntry(
                new FakeSandbox("sb-1", SandboxStatus.READY), "sess-busy", "u-1",
                SandboxService.createDefaultConfig(), Instant.now().minusSeconds(1200));
        assertFalse(policy.isEvictable(entry, Instant.now()),
                "K4: sandbox with active background job must not be evictable");
    }

    @Test
    void sessionTokenServiceEnsureFreshTokenRecoversAfterPodRestart() {
        var tokens = new SessionTokenService();
        tokens.secret = "test-secret-bytes-for-hmac-32bytes!".getBytes(StandardCharsets.UTF_8);

        // Simulate fresh pod after restart (minted map is empty):
        // 1) Runtime has unknown expiry (0) -> proactively re-mints
        var minted1 = tokens.ensureFreshToken("s-restart", "u-1", "sb-1", 3600, 0L);
        assertNotNull(minted1, "B-2: empty local memory with unknown expiry must proactively re-mint");
        assertNotNull(tokens.verify(minted1.token()));

        // 2) Immediately afterwards, local memory is populated & fresh -> returns null (no-op)
        assertNull(tokens.ensureFreshToken("s-restart", "u-1", "sb-1", 3600, minted1.expiresAt()));

        // 3) Another restarted session whose runtime reports expiry near deadline (past half-life) -> re-mints
        long soonExpiry = (System.currentTimeMillis() / 1000L) + 300L;
        var minted2 = tokens.ensureFreshToken("s-expiring", "u-2", "sb-2", 3600, soonExpiry);
        assertNotNull(minted2, "B-2: runtime token past half-life must be re-minted");
    }

    private static final class FailOnAcquireProvider implements SandboxProvider {
        private final AtomicInteger acquires;

        FailOnAcquireProvider(AtomicInteger acquires) {
            this.acquires = acquires;
        }

        @Override
        public Sandbox acquire(SandboxConfig config, String sessionId, String userId) {
            acquires.incrementAndGet();
            throw new AssertionError("M-4 violation: pollTask must never trigger provider.acquire()");
        }

        @Override
        public void release(Sandbox sandbox) {
        }

        @Override
        public SandboxStatus getStatus(Sandbox sandbox) {
            return SandboxStatus.TERMINATED;
        }
    }

    private static final class FakeSandbox implements Sandbox {
        private final String id;
        private final SandboxStatus status;

        FakeSandbox(String id, SandboxStatus status) {
            this.id = id;
            this.status = status;
        }

        @Override
        public boolean shouldIntercept(String toolName) {
            return true;
        }

        @Override
        public ToolCallResult execute(String toolName, String arguments, ExecutionContext context) {
            return ToolCallResult.completed("ok");
        }

        @Override
        public SandboxStatus getStatus() {
            return status;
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
