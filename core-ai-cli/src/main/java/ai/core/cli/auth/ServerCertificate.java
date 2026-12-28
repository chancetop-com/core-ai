package ai.core.cli.auth;

import ai.core.cli.http.TlsTrust;
import ai.core.cli.ui.AnsiTheme;
import ai.core.cli.ui.TerminalUI;
import ai.core.internal.http.InsecureTlsHosts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * Settles before a sign-in whether the CLI can reach the server at all. A server that people run themselves has a
 * self-signed certificate. Their browser lets them accept it, so the sign-in went through, and every request of the
 * CLI after it failed.
 *
 * @author xander
 */
final class ServerCertificate {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerCertificate.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    static Trust check(TerminalUI ui, String serverUrl, boolean insecure) {
        return check(ui, serverUrl, insecure, AuthConfig.insecureHosts());
    }

    /** A new sign-in replaces the saved one, so what was accepted before has to be passed on. */
    static Trust check(TerminalUI ui, String serverUrl, boolean insecure, Set<String> accepted) {
        var host = InsecureTlsHosts.hostOf(serverUrl);
        if (insecure || host != null && accepted.contains(host)) return Trust.ACCEPTED;
        if (!isUntrusted(serverUrl)) return Trust.VERIFIED;
        ui.printStreamingChunk("\n" + AnsiTheme.WARNING + "  The certificate of " + serverUrl + " is not trusted." + AnsiTheme.RESET + "\n"
                + AnsiTheme.MUTED + "  That is normal for a server you run yourself, e.g. in Docker. For any other server, answer no:\n"
                + "  somebody could be reading the connection." + AnsiTheme.RESET + "\n");
        var answer = ui.readRawLine("  Accept it for this server from now on? (y/N): ");
        if (answer != null && "y".equalsIgnoreCase(answer.trim())) return Trust.ACCEPTED;
        ui.printStreamingChunk(AnsiTheme.MUTED + "  Not signed in. To accept it without this question, add --insecure." + AnsiTheme.RESET + "\n");
        return Trust.REFUSED;
    }

    /** Any other failure is left to the sign-in, which reports it. */
    static boolean isUntrusted(String serverUrl) {
        if (!serverUrl.toLowerCase(Locale.ROOT).startsWith("https://")) return false;
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(TIMEOUT)
                .sslContext(TlsTrust.context(false)).build()) {
            var request = HttpRequest.newBuilder(URI.create(serverUrl)).timeout(TIMEOUT).method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
            client.send(request, HttpResponse.BodyHandlers.discarding());
            return false;
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.debug("failed to reach {}: {}", serverUrl, e.getMessage());
            return TlsTrust.isUntrustedCertificate(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private ServerCertificate() {
    }

    enum Trust {
        VERIFIED, ACCEPTED, REFUSED
    }
}
