package ai.core.cli.auth;

import ai.core.cli.http.RemoteApiClient;
import ai.core.cli.http.SelfSignedServer;
import ai.core.cli.ui.TerminalUI;
import ai.core.internal.http.InsecureTlsHosts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Signs in to a server with the self-signed certificate that every core-ng service starts with.
 *
 * @author xander
 */
class ServerCertificateTest {
    private final TerminalUI ui = mock(TerminalUI.class);
    @TempDir
    Path dir;
    private SelfSignedServer server;

    @BeforeEach
    void startServer() throws Exception {
        server = new SelfSignedServer(dir, "ok".getBytes(StandardCharsets.UTF_8));
    }

    @AfterEach
    void stopServer() {
        server.close();
        InsecureTlsHosts.environment(null);
    }

    @Test
    void asksBeforeItAcceptsTheCertificate() {
        when(ui.readRawLine(anyString())).thenReturn(" Y ", "", "no", null);

        assertEquals(ServerCertificate.Trust.ACCEPTED, ServerCertificate.check(ui, server.url, false, Set.of()));
        for (int i = 0; i < 3; i++) assertEquals(ServerCertificate.Trust.REFUSED, ServerCertificate.check(ui, server.url, false, Set.of()));
        verify(ui, times(3)).printStreamingChunk(contains("--insecure"));
    }

    @Test
    void asksNothingWhenTheAnswerIsKnown() {
        assertEquals(ServerCertificate.Trust.ACCEPTED, ServerCertificate.check(ui, server.url, true, Set.of()));
        assertEquals(ServerCertificate.Trust.VERIFIED, ServerCertificate.check(ui, "http://127.0.0.1:1", false, Set.of()));
        assertEquals(ServerCertificate.Trust.ACCEPTED, ServerCertificate.check(ui, server.url, false, Set.of("127.0.0.1")), "a second sign-in");
        // nothing listens there: the sign-in reports that
        assertEquals(ServerCertificate.Trust.VERIFIED, ServerCertificate.check(ui, "https://127.0.0.1:1", false, Set.of()));
        InsecureTlsHosts.environment("127.0.0.1");
        assertEquals(ServerCertificate.Trust.VERIFIED, ServerCertificate.check(ui, server.url, false, Set.of()));

        verify(ui, never()).readRawLine(anyString());
    }

    @Test
    void aListedHostNeedsNoFlagOnServerRequests() {
        var error = assertThrows(IllegalStateException.class, () -> new RemoteApiClient(server.url, "key").getRequired("/"));
        assertTrue(error.getMessage().contains("add it to tls.insecure.hosts"), error.getMessage());

        InsecureTlsHosts.environment("127.0.0.1");
        assertEquals("ok", new RemoteApiClient(server.url, "key").getRequired("/"));
    }
}
