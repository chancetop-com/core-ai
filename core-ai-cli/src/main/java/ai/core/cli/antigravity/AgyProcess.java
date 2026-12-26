package ai.core.cli.antigravity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Starts the user's own, unmodified {@code agy}. It signs in to Google by itself; core-ai never sees the credentials.
 *
 * @author xander
 */
final class AgyProcess {
    /** The desktop app sets it to the executable it found. */
    static final String EXECUTABLE_ENV = "CORE_AI_AGY_BIN";
    private static final Logger LOGGER = LoggerFactory.getLogger(AgyProcess.class);
    private static final long EXIT_SECONDS = 3;

    /** @return null when it is not installed */
    static Path find() {
        var configured = System.getenv(EXECUTABLE_ENV);
        if (configured != null && !configured.isBlank()) return Path.of(configured);
        var windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        var name = windows ? "agy.exe" : "agy";
        return folders(windows).map(folder -> folder.resolve(name)).filter(Files::isExecutable).findFirst().orElse(null);
    }

    private static Stream<Path> folders(boolean windows) {
        var folders = new ArrayList<Path>();
        for (var entry : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            try {
                if (!entry.isBlank()) folders.add(Path.of(entry));
            } catch (InvalidPathException e) {
                LOGGER.debug("skipping PATH entry: {}", e.getMessage());
            }
        }
        var home = Path.of(System.getProperty("user.home"));
        folders.add(home.resolve(".local/bin"));
        folders.add(home.resolve(".gemini/bin"));
        var appData = System.getenv("LOCALAPPDATA");
        if (windows && appData != null) folders.add(Path.of(appData, "agy", "bin"));
        return folders.stream();
    }

    static AcpConnection connect(Path executable, Path workspace, AcpConnection.Client client) throws IOException {
        var builder = new ProcessBuilder(List.of(executable.toString(), "acp"))
                .directory(workspace.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        var environment = builder.environment();
        // tokens and endpoints of core-ai and its browser are none of its business
        environment.keySet().removeIf(name -> name.startsWith("CORE_AI_") || name.startsWith("BU_"));
        // it would replace itself in the middle of a conversation
        environment.put("AGY_CLI_DISABLE_AUTO_UPDATE", "true");
        var process = builder.start();
        return new AcpConnection(process.getInputStream(), process.getOutputStream(), client, () -> stop(process));
    }

    /** Its input is closed by now, which tells it to save the conversation and exit. */
    private static void stop(Process process) {
        Thread.ofVirtual().name("agy-stop").start(() -> {
            try {
                if (process.waitFor(EXIT_SECONDS, TimeUnit.SECONDS)) return;
                process.destroy();
                if (!process.waitFor(EXIT_SECONDS, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        });
    }

    private AgyProcess() {
    }
}
