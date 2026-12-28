package ai.core.cli.hub;

import ai.core.cli.http.SelfSignedServer;
import ai.core.media.reference.HttpRemoteMediaLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * @author stephen
 */
class HubCommandInsecureTest {
    private static final byte[] BODY = "media".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path dir;
    private SelfSignedServer server;

    @BeforeEach
    void startSelfSignedServer() throws Exception {
        server = new SelfSignedServer(dir, BODY);
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    @Test
    void insecureOptionCoversClientsBuiltByCoreAi() {
        var url = server.url;
        assertThrows(RuntimeException.class, () -> new HttpRemoteMediaLoader().load(url));

        int bytes = new CommandLine(new DownloadCommand()).execute("--server", url, "--api-key", "test-key", "--insecure");

        assertEquals(BODY.length, bytes);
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
