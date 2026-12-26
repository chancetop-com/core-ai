package ai.core.cli.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class LocalCallbackServerTest {
    @TempDir
    Path tempDir;

    private final HttpClient client = HttpClient.newHttpClient();
    private LocalCallbackServer server;

    @BeforeEach
    void start() {
        server = new LocalCallbackServer(tempDir.resolve("cli.port"));
    }

    @AfterEach
    void stop() {
        server.close();
        client.close();
    }

    @Test
    void callbackIsALoopbackAddressWithAOneTimePath() {
        var callback = URI.create(server.callbackUrl());
        assertEquals("http", callback.getScheme());
        assertEquals("127.0.0.1", callback.getHost());
        assertTrue(callback.getPath().matches("/callback/[0-9a-f-]{36}"), callback.getPath());
        assertNull(callback.getQuery());

        try (var other = new LocalCallbackServer(tempDir.resolve("other.port"))) {
            assertNotEquals(callback.getPath(), URI.create(other.callbackUrl()).getPath());
        }
    }

    @Test
    void acceptsTheKeyOnTheOneTimePath() throws Exception {
        // the authorize page appends the query to the callback as it is
        var response = get(server.callbackUrl() + "?api_key=coreai_a%2Bb");

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("Login Complete"));
        assertEquals("coreai_a+b", server.waitForApiKey(5));
    }

    @Test
    void ignoresAKeyOrAnErrorOnAnyOtherPath() throws Exception {
        var callback = URI.create(server.callbackUrl());
        for (var path : List.of("/", "/callback", "/callback/", "/callback/guess", "/favicon.ico")) {
            assertNotFound(get(callback.resolve(path) + "?api_key=injected"));
            assertNotFound(get(callback.resolve(path) + "?error=denied"));
        }

        assertLoginStillWorks();
    }

    @Test
    void ignoresPathsThatOnlyResembleTheOneTimePath() throws Exception {
        assertNotFound(get(server.callbackUrl() + "x?api_key=injected"));
        assertNotFound(get(server.callbackUrl() + "/?api_key=injected"));
        var truncated = server.callbackUrl().substring(0, server.callbackUrl().length() - 1);
        assertNotFound(get(truncated + "?error=denied"));

        assertLoginStillWorks();
    }

    @Test
    void escapesTheErrorMessage() throws Exception {
        var response = get(server.callbackUrl() + "?error=%3Cimg%20src%3Dx%20onerror%3D%22alert(1)%22%3E%26'");

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("<p>&lt;img src=x onerror=&quot;alert(1)&quot;&gt;&amp;&#39;</p>"), response.body());
        assertFalse(response.body().contains("<img"), response.body());
    }

    @Test
    void reportsADenialOnTheOneTimePath() throws Exception {
        assertTrue(get(server.callbackUrl() + "?error=denied").body().contains("Login Failed"));

        var failure = assertThrows(ExecutionException.class, () -> server.waitForApiKey(5));
        assertEquals("authorization denied: denied", failure.getCause().getMessage());
    }

    private void assertLoginStillWorks() throws Exception {
        assertEquals(200, get(server.callbackUrl() + "?api_key=real").statusCode());
        assertEquals("real", server.waitForApiKey(5));
    }

    private void assertNotFound(HttpResponse<String> response) {
        assertEquals(404, response.statusCode());
        assertEquals("", response.body());
    }

    private HttpResponse<String> get(String url) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
