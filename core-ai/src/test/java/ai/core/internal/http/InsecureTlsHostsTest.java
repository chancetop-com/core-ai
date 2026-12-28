package ai.core.internal.http;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import core.framework.internal.web.SSLContextBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs real handshakes against the self-signed certificate every core-ng service ships with.
 *
 * @author stephen
 */
class InsecureTlsHostsTest {
    private HttpsServer server;

    @BeforeEach
    void startServer() throws IOException {
        InsecureTlsHosts.reset();
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(new SSLContextBuilder().build()));
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        InsecureTlsHosts.reset();
    }

    @Test
    void rejectSelfSignedCertificateByDefault() {
        assertThatThrownBy(() -> get("127.0.0.1"))
                .isInstanceOf(HTTPClientException.class)
                .hasMessageContaining("certificate of 127.0.0.1 is not trusted")
                .hasMessageContaining(InsecureTlsHosts.PROPERTY);
    }

    @Test
    void acceptOnlyConfiguredHost() {
        InsecureTlsHosts.configure("127.0.0.1");

        assertThat(get("127.0.0.1")).isEqualTo(200);
        assertThatThrownBy(() -> get("localhost")).isInstanceOf(HTTPClientException.class);
    }

    @Test
    void honorHostsConfiguredAfterClientWasBuilt() {
        var client = new PatchedHTTPClientBuilder().build();
        var request = new HTTPRequest(HTTPMethod.GET, url("127.0.0.1"));
        assertThatThrownBy(() -> client.execute(request)).isInstanceOf(HTTPClientException.class);

        InsecureTlsHosts.allow("127.0.0.1");

        assertThat(client.execute(request).statusCode).isEqualTo(200);
    }

    @Test
    void followSourceChanges() {
        var hosts = new HashSet<>(Set.of("127.0.0.1"));
        InsecureTlsHosts.source(() -> hosts);
        assertThat(get("127.0.0.1")).isEqualTo(200);

        hosts.clear();
        assertThatThrownBy(() -> get("127.0.0.1")).isInstanceOf(HTTPClientException.class);
    }

    @Test
    void trustAllStillAcceptsEveryHost() {
        var client = new PatchedHTTPClientBuilder().trustAll().build();

        assertThat(client.execute(new HTTPRequest(HTTPMethod.GET, url("localhost"))).statusCode).isEqualTo(200);
    }

    @Test
    void alwaysVerifyCertificateIgnoresConfiguredHosts() {
        InsecureTlsHosts.configure("*");
        var client = new PatchedHTTPClientBuilder().alwaysVerifyCertificate().build();
        var request = new HTTPRequest(HTTPMethod.GET, url("127.0.0.1"));

        assertThatThrownBy(() -> client.execute(request)).isInstanceOf(HTTPClientException.class);
    }

    @Test
    void keepHostsOfTheEnvironmentWhateverIsConfigured() {
        InsecureTlsHosts.environment("127.0.0.*");
        InsecureTlsHosts.configure("other-host");
        InsecureTlsHosts.configure(null);

        assertThat(get("127.0.0.1")).isEqualTo(200);
    }

    @Test
    void jdkClientFollowsTheSameList() throws Exception {
        try (var client = HttpClient.newBuilder().sslContext(InsecureTlsHosts.sslContext()).build()) {
            for (var host : List.of("127.0.0.1", "localhost")) {
                var request = HttpRequest.newBuilder(URI.create("https://" + host + ":" + server.getAddress().getPort())).build();
                assertThatThrownBy(() -> client.send(request, HttpResponse.BodyHandlers.discarding()))
                        .isInstanceOf(SSLHandshakeException.class)
                        .hasMessageContaining("certificate of " + host + " is not trusted");

                // the name on the certificate does not match either
                InsecureTlsHosts.configure(host);
                assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
            }
        }
    }

    @Test
    void matchHostPatterns() {
        InsecureTlsHosts.configure(" *.prod, My-Service ,,");

        assertThat(List.of("order-api.prod", "a.b.prod", "my-service")).allMatch(InsecureTlsHosts::matches);
        assertThat(List.of("prod", "order-api.prod.evil.com", "xprod", "my-service2", "api.openai.com")).noneMatch(InsecureTlsHosts::matches);
        assertThat(InsecureTlsHosts.matches(null)).isFalse();
    }

    @Test
    void matchEveryHostWithSingleWildcard() {
        InsecureTlsHosts.configure("*");
        assertThat(InsecureTlsHosts.matches("api.openai.com")).isTrue();

        InsecureTlsHosts.configure(null);
        assertThat(InsecureTlsHosts.matches("api.openai.com")).isFalse();
    }

    @Test
    void hostOfUrl() {
        assertThat(InsecureTlsHosts.hostOf("https://LocalHost:8443/api")).isEqualTo("localhost");
        assertThat(InsecureTlsHosts.hostOf("https://[::1]:8443")).isEqualTo("::1");
        assertThat(InsecureTlsHosts.hostOf("not a url")).isNull();
        assertThat(InsecureTlsHosts.hostOf(null)).isNull();
    }

    private int get(String host) {
        return new PatchedHTTPClientBuilder().build().execute(new HTTPRequest(HTTPMethod.GET, url(host))).statusCode;
    }

    private String url(String host) {
        return "https://" + host + ":" + server.getAddress().getPort() + "/";
    }
}
