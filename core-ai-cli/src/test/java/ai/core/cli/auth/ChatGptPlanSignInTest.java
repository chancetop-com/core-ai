package ai.core.cli.auth;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatGptPlanSignInTest {
    private static final long NOW = Instant.parse("2026-12-26T10:00:00Z").toEpochMilli();
    private static final long HOUR = 3_600_000;

    @TempDir
    Path dir;
    private final Clock clock = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC);
    private final List<String> renewals = new CopyOnWriteArrayList<>();
    /** Null while the server accepts renewals. */
    private final AtomicReference<Refusal> refusal = new AtomicReference<>();
    private final AtomicReference<Runnable> beforeAnswer = new AtomicReference<>(() -> { });
    private final CountDownLatch finished = new CountDownLatch(1);
    private HttpServer server;
    private Path file;

    @BeforeEach
    void startServer() throws IOException {
        file = dir.resolve("chatgpt-plan.json");
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/token", exchange -> {
            renewals.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int number = renewals.size() + 1;
            beforeAnswer.get().run();
            var refused = refusal.get();
            var body = (refused == null
                    ? "{\"access_token\":\"access-" + number + "\",\"refresh_token\":\"refresh-" + number + "\",\"expires_in\":3600}"
                    : refused.body).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(refused == null ? 200 : refused.status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/stalled", exchange -> {
            renewals.add("stalled");
            exchange.sendResponseHeaders(200, 1000);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            awaitEnd();
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        finished.countDown();
        server.stop(0);
    }

    @Test
    void usesAValidTokenAsItIs() throws IOException {
        save(NOW + HOUR);
        assertEquals("access-1", signIn().current());
        assertTrue(renewals.isEmpty());
    }

    @Test
    void renewsBeforeTheTokenRunsOutAndKeepsTheRotatedRefreshToken() throws IOException {
        save(NOW + 60_000);
        assertEquals("access-2", signIn().current());
        assertTrue(renewals.getFirst().contains("refresh_token=refresh-1"));
        assertTrue(renewals.getFirst().contains("client_id=oaiapp_1"));
        var account = saved();
        assertEquals("refresh-2", account.get("refreshToken").asText());
        assertEquals(NOW + HOUR, account.get("expiresAt").asLong());
        assertEquals("someone@example.com", account.get("email").asText(), "the rest of the record stays");
        assertFalse(Files.exists(dir.resolve("chatgpt-plan.json.lock")));
    }

    @Test
    void renewsOnlyOnceForManyConcurrentRequests() throws IOException {
        save(NOW - 1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            // separate instances stand for separate engine processes
            var tokens = IntStream.range(0, 12).mapToObj(index -> executor.submit(() -> signIn().current())).toList();
            for (var token : tokens) assertEquals("access-2", assertReturns(token));
        }
        assertEquals(1, renewals.size(), "a second renewal would invalidate the first one's refresh token");
    }

    @Test
    void replacesARefusedTokenEvenWhenItLooksValid() throws IOException {
        save(NOW + HOUR);
        assertEquals("access-2", signIn().replace("access-1"));
        assertEquals("access-2", signIn().replace("access-1"), "another process already did it");
        assertEquals(1, renewals.size());
    }

    @Test
    void endsTheSignInWhenTheRefreshTokenIsSpent() throws IOException {
        save(NOW - 1);
        refusal.set(new Refusal(400, "{\"error\":\"invalid_grant\"}"));
        var thrown = assertThrows(IllegalStateException.class, () -> signIn().current());
        assertTrue(thrown.getMessage().contains("Settings > Models"), thrown.getMessage());
        assertNull(saved().get("refreshToken"));
        assertEquals("oaiapp_1", saved().get("clientId").asText(), "kept for signing in to the same account again");
        assertThrows(IllegalStateException.class, () -> signIn().current());
        assertEquals(1, renewals.size());
    }

    @Test
    void survivesATemporaryFailure() throws IOException {
        save(NOW + 60_000);
        refusal.set(new Refusal(503, "unavailable"));
        assertEquals("access-1", signIn().current(), "good for another minute");
        assertNull(signIn().replace("access-1"));
        save(NOW - 1);
        assertThrows(IllegalStateException.class, () -> signIn().current());
        assertEquals("refresh-1", saved().get("refreshToken").asText());
    }

    @Test
    void takesOverALockItsHolderLeftBehind() throws IOException {
        save(NOW - 1);
        var lock = Files.createFile(dir.resolve("chatgpt-plan.json.lock"));
        Files.setLastModifiedTime(lock, FileTime.fromMillis(System.currentTimeMillis() - 120_000));
        assertEquals("access-2", signIn().current());
        assertFalse(Files.exists(lock));
    }

    @Test
    void onlyOneOfManyWaitingProcessesTakesOverAnAbandonedLock() throws IOException {
        save(NOW - 1);
        var lock = Files.createFile(dir.resolve("chatgpt-plan.json.lock"));
        Files.setLastModifiedTime(lock, FileTime.fromMillis(System.currentTimeMillis() - 120_000));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tokens = IntStream.range(0, 12).mapToObj(index -> executor.submit(() -> signIn().current())).toList();
            for (var token : tokens) assertEquals("access-2", assertReturns(token));
        }
        assertEquals(1, renewals.size());
        try (var files = Files.list(dir)) {
            assertEquals(List.of(file), files.toList(), "neither lock file stays behind");
        }
    }

    @Test
    void doesNotReleaseTheLockOfTheProcessThatTookOver() throws IOException {
        save(NOW - 1);
        var lock = dir.resolve("chatgpt-plan.json.lock");
        beforeAnswer.set(() -> write(lock, "another process"));
        signIn().current();
        assertEquals("another process", Files.readString(lock));
    }

    @Test
    void doesNotOverwriteWhatAnotherProcessSavedMeanwhile() throws IOException {
        save(NOW - 1);
        var newer = Files.readString(file).replace("access-1", "access-newer").replace("refresh-1", "refresh-newer");
        beforeAnswer.set(() -> write(file, newer));
        assertEquals("access-newer", signIn().current());
        assertEquals("refresh-newer", saved().get("refreshToken").asText());

        save(NOW - 1);
        refusal.set(new Refusal(400, "{\"error\":\"refresh_token_reused\"}"));
        assertEquals("access-newer", signIn().current(), "the refresh token was spent by the process that saved the newer one");
        assertEquals("refresh-newer", saved().get("refreshToken").asText());
    }

    @Test
    void doesNotSignInAgainAfterTheUserSignedOutMeanwhile() throws IOException {
        save(NOW - 1);
        var signedOut = Files.readString(file).replace("\"active\":\"oaiapp_1\"", "\"active\":null")
                .replace("\"accessToken\":\"access-1\",\"refreshToken\":\"refresh-1\",", "");
        beforeAnswer.set(() -> write(file, signedOut));
        assertThrows(IllegalStateException.class, () -> signIn().current());
        assertNull(saved().get("refreshToken"));
    }

    @Test
    void givesUpOnAnAnswerThatStopsHalfway() throws IOException {
        save(NOW - 1);
        Files.writeString(file, Files.readString(file).replace("/token", "/stalled"));
        var signIn = new ChatGptPlanSignIn(file, null, clock, Duration.ofMillis(300));
        var thrown = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> assertThrows(IllegalStateException.class, signIn::current));
        assertTrue(thrown.getMessage().contains("no answer"), thrown.getMessage());
        assertEquals("refresh-1", saved().get("refreshToken").asText());
        assertFalse(Files.exists(dir.resolve("chatgpt-plan.json.lock")));
    }

    @Test
    void sendsTheRefreshTokenOnlyToOpenAi() throws IOException {
        save(NOW - 1);
        Files.writeString(file, Files.readString(file).replaceAll("http://127[^\"]*", "https://evil.test/token"));
        assertThrows(IllegalStateException.class, () -> signIn().current());
        assertTrue(renewals.isEmpty());
    }

    @Test
    void asksToSignInWhenThereIsNoAccount() {
        assertThrows(IllegalStateException.class, () -> signIn().current());
    }

    private String assertReturns(Future<String> future) {
        try {
            return future.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new AssertionError(e);
        }
    }

    private ChatGptPlanSignIn signIn() {
        return new ChatGptPlanSignIn(file, null, clock, Duration.ofSeconds(30));
    }

    private void awaitEnd() {
        try {
            finished.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void write(Path target, String content) {
        try {
            Files.writeString(target, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private JsonNode saved() throws IOException {
        return JsonUtil.OBJECT_MAPPER.readTree(Files.readString(file)).get("accounts").get(1);
    }

    private void save(long expiresAt) throws IOException {
        Files.writeString(file, """
                {"version":1,"hostId":"urn:uuid:1","active":"oaiapp_1","accounts":[
                  {"clientId":"oaiapp_0","accessToken":"other","refreshToken":"other","expiresAt":%d},
                  {"clientId":"oaiapp_1","email":"someone@example.com","tokenEndpoint":"http://127.0.0.1:%d/token","accessToken":"access-1","refreshToken":"refresh-1","expiresAt":%d}]}
                """.formatted(expiresAt, server.getAddress().getPort(), expiresAt));
    }

    private record Refusal(int status, String body) {
    }
}
