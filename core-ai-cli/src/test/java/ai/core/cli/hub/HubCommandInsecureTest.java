package ai.core.cli.hub;

import ai.core.media.reference.HttpRemoteMediaLoader;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * @author stephen
 */
class HubCommandInsecureTest {
    private static final char[] PASSWORD = "changeit".toCharArray();
    private static final byte[] BODY = "media".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path dir;
    private HttpsServer server;

    @BeforeEach
    void startSelfSignedServer() throws Exception {
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(selfSignedKeyStore(), PASSWORD);
        var context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), null, null);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, BODY.length);
            exchange.getResponseBody().write(BODY);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void insecureOptionCoversClientsBuiltByCoreAi() {
        var url = "https://127.0.0.1:" + server.getAddress().getPort();
        assertThrows(RuntimeException.class, () -> new HttpRemoteMediaLoader().load(url));

        int bytes = new CommandLine(new DownloadCommand()).execute("--server", url, "--api-key", "test-key", "--insecure");

        assertEquals(BODY.length, bytes);
    }

    private KeyStore selfSignedKeyStore() throws Exception {
        var file = dir.resolve("server.p12");
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "key", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2", "-dname", "CN=unknown",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", new String(PASSWORD))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, process.waitFor());
        var keyStore = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(file)) {
            keyStore.load(input, PASSWORD);
        }
        return keyStore;
    }

    /** Reaches the server the way model and media providers do; the exit code is the number of bytes received. */
    @CommandLine.Command(name = "download")
    static class DownloadCommand extends HubCommandBase {
        @Override
        protected Integer execute() {
            return new HttpRemoteMediaLoader().load(credentials().serverUrl()).data().length;
        }
    }
}
