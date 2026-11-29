package ai.core.server.github;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.concurrent.Flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class GitHubInstallationTokenServiceTest {
    private static String generateTestPkcs8Pem() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var encoded = Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + encoded + "\n-----END PRIVATE KEY-----";
    }

    private static String readBody(HttpRequest request) {
        var publisher = request.bodyPublisher().orElseThrow();
        var collector = new ByteCollector();
        publisher.subscribe(collector);
        return collector.asUtf8String();
    }

    @Test
    void extractRepoNameParsesOwnerAndRepo() {
        assertEquals("core-ai", GitHubInstallationTokenService.extractRepoName("chancetop-com/core-ai"));
        assertEquals("core-ai", GitHubInstallationTokenService.extractRepoName("  chancetop-com/core-ai.git  "));
    }

    @Test
    void extractRepoNameRejectsMalformedValues() {
        assertThrows(IllegalArgumentException.class, () -> GitHubInstallationTokenService.extractRepoName(null));
        assertThrows(IllegalArgumentException.class, () -> GitHubInstallationTokenService.extractRepoName(""));
        assertThrows(IllegalArgumentException.class, () -> GitHubInstallationTokenService.extractRepoName("core-ai"));
        assertThrows(IllegalArgumentException.class, () -> GitHubInstallationTokenService.extractRepoName("chancetop-com/"));
        assertThrows(IllegalArgumentException.class, () -> GitHubInstallationTokenService.extractRepoName("/core-ai"));
        assertThrows(IllegalArgumentException.class, () -> GitHubInstallationTokenService.extractRepoName("a/b/c"));
        assertThrows(IllegalArgumentException.class, () -> GitHubInstallationTokenService.extractRepoName("owner/.git"));
    }

    @Test
    void buildTokenRequestBodyScopesToSingleRepository() {
        assertEquals("{\"repositories\":[\"core-ai\"]}",
                GitHubInstallationTokenService.buildTokenRequestBody("chancetop-com/core-ai"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void getInstallationTokenSendsRepositoryScopedBodyWithConfiguredInstallationId() throws Exception {
        var httpClient = mock(HttpClient.class);
        HttpResponse<String> tokenResponse = mock(HttpResponse.class);
        when(tokenResponse.statusCode()).thenReturn(201);
        when(tokenResponse.body()).thenReturn("{\"token\":\"ghs_scoped_token_123\"}");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(tokenResponse);

        var service = new GitHubInstallationTokenService("123456", generateTestPkcs8Pem(), 777L, httpClient);

        String token = service.getInstallationToken("chancetop-com/core-ai");

        assertEquals("ghs_scoped_token_123", token);
        var captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        HttpRequest sent = captor.getValue();
        assertEquals("POST", sent.method());
        assertEquals("https://api.github.com/app/installations/777/access_tokens", sent.uri().toString());
        assertEquals("application/json", sent.headers().firstValue("Content-Type").orElse(null));
        assertTrue(sent.headers().firstValue("Authorization").orElse("").startsWith("Bearer "));
        assertEquals("{\"repositories\":[\"core-ai\"]}", readBody(sent));
    }

    @Test
    @SuppressWarnings("unchecked")
    void getInstallationTokenResolvesInstallationAndScopesRepository() throws Exception {
        var httpClient = mock(HttpClient.class);
        HttpResponse<String> installResponse = mock(HttpResponse.class);
        when(installResponse.statusCode()).thenReturn(200);
        when(installResponse.body()).thenReturn("{\"id\":9001,\"account\":{\"login\":\"chancetop-com\"}}");
        HttpResponse<String> tokenResponse = mock(HttpResponse.class);
        when(tokenResponse.statusCode()).thenReturn(201);
        when(tokenResponse.body()).thenReturn("{\"token\":\"ghs_auto_9001\"}");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(installResponse)
                .thenReturn(tokenResponse);

        var service = new GitHubInstallationTokenService("123456", generateTestPkcs8Pem(), null, httpClient);

        String token = service.getInstallationToken("chancetop-com/core-ai");

        assertEquals("ghs_auto_9001", token);
        var captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, times(2)).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        var requests = captor.getAllValues();
        assertEquals("GET", requests.get(0).method());
        assertEquals("https://api.github.com/repos/chancetop-com/core-ai/installation", requests.get(0).uri().toString());
        assertEquals("POST", requests.get(1).method());
        assertEquals("https://api.github.com/app/installations/9001/access_tokens", requests.get(1).uri().toString());
        assertEquals("{\"repositories\":[\"core-ai\"]}", readBody(requests.get(1)));
    }

    private static final class ByteCollector implements Flow.Subscriber<ByteBuffer> {
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(ByteBuffer item) {
            byte[] bytes = new byte[item.remaining()];
            item.get(bytes);
            output.write(bytes, 0, bytes.length);
        }

        @Override
        public void onError(Throwable throwable) {
            throw new RuntimeException(throwable);
        }

        @Override
        public void onComplete() {
        }

        String asUtf8String() {
            return output.toString(StandardCharsets.UTF_8);
        }
    }
}
