package ai.core.agent.hook;

import ai.core.utils.SystemUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Cross-platform subprocess runner for declarative hook commands with stdin JSON delivery,
 * concurrent stdout/stderr draining, and per-hook timeout enforcement.
 *
 * @author Stephen
 */
public class HookRunner {
    public static final int DEFAULT_TIMEOUT_SECONDS = 10;

    private static final Logger LOGGER = LoggerFactory.getLogger(HookRunner.class);
    private static final int MAX_OUTPUT_BYTES = 1024 * 1024;
    private static final long STREAM_JOIN_MILLIS = 2_000L;

    private static ProcessBuilder createProcessBuilder(String command, Path workspace, Map<String, String> env) {
        var pb = SystemUtil.detectPlatform().isWindows()
                ? new ProcessBuilder("cmd.exe", "/c", command)
                : new ProcessBuilder("sh", "-c", command);
        if (workspace != null && Files.isDirectory(workspace)) {
            pb.directory(workspace.toFile());
        }
        pb.redirectErrorStream(false);
        if (env != null && !env.isEmpty()) {
            var processEnv = pb.environment();
            for (var entry : env.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    processEnv.put(entry.getKey(), entry.getValue());
                }
            }
        }
        return pb;
    }

    private static void writeStdin(Process process, String stdinJson) {
        try (var out = process.getOutputStream()) {
            if (stdinJson != null && !stdinJson.isEmpty()) {
                out.write(stdinJson.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException e) {
            LOGGER.debug("Hook stdin closed before write completed: {}", e.getMessage());
        }
    }

    private static Thread startReader(InputStream stream, AtomicReference<String> target, String name) {
        return Thread.ofVirtual().name(name).start(() -> target.set(readBounded(stream)));
    }

    private static String readBounded(InputStream stream) {
        try (var in = stream;
             var out = new ByteArrayOutputStream()) {
            var buffer = new byte[4096];
            int total = 0;
            int read = in.read(buffer);
            while (read != -1) {
                if (total < MAX_OUTPUT_BYTES) {
                    int allowed = Math.min(read, MAX_OUTPUT_BYTES - total);
                    out.write(buffer, 0, allowed);
                    total += allowed;
                }
                read = in.read(buffer);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.debug("Hook stream read ended: {}", e.getMessage());
            return "";
        }
    }

    private static void destroyProcessTree(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(STREAM_JOIN_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void joinQuietly(Thread thread) {
        try {
            thread.join(STREAM_JOIN_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private final Path workspace;
    private final int defaultTimeoutSeconds;

    public HookRunner(Path workspace) {
        this(workspace, DEFAULT_TIMEOUT_SECONDS);
    }

    public HookRunner(Path workspace, int defaultTimeoutSeconds) {
        this.workspace = workspace;
        this.defaultTimeoutSeconds = defaultTimeoutSeconds > 0 ? defaultTimeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
    }

    public HookDecision run(HookEntry entry, String stdinJson, Map<String, String> env) {
        if (entry == null || entry.command() == null || entry.command().isBlank()) {
            return HookDecision.allow(0);
        }
        int timeout = entry.timeoutSeconds() != null && entry.timeoutSeconds() > 0
                ? entry.timeoutSeconds() : defaultTimeoutSeconds;
        return run(entry.command(), stdinJson, env, timeout);
    }

    public HookDecision run(String command, String stdinJson, Map<String, String> env) {
        return run(command, stdinJson, env, defaultTimeoutSeconds);
    }

    public HookDecision run(String command, String stdinJson, Map<String, String> env, int timeoutSeconds) {
        if (command == null || command.isBlank()) {
            return HookDecision.allow(0);
        }
        int effectiveTimeout = timeoutSeconds > 0 ? timeoutSeconds : defaultTimeoutSeconds;
        try {
            var process = createProcessBuilder(command, workspace, env).start();
            var stdoutRef = new AtomicReference<>("");
            var stderrRef = new AtomicReference<>("");
            var stdoutThread = startReader(process.getInputStream(), stdoutRef, "hook-stdout");
            var stderrThread = startReader(process.getErrorStream(), stderrRef, "hook-stderr");
            writeStdin(process, stdinJson);

            boolean finished = process.waitFor(effectiveTimeout, TimeUnit.SECONDS);
            if (!finished) {
                destroyProcessTree(process);
                joinQuietly(stdoutThread);
                joinQuietly(stderrThread);
                LOGGER.warn("Hook command timed out after {}s: {}", effectiveTimeout, command);
                return HookDecision.timeout();
            }

            joinQuietly(stdoutThread);
            joinQuietly(stderrThread);
            int exitCode = process.exitValue();
            var decision = HookDecision.parse(exitCode, stdoutRef.get(), stderrRef.get(), false);
            if (exitCode != 0 && exitCode != 2) {
                LOGGER.warn("Hook command exited with code {} (fail-open): {} - {}", exitCode, command, stderrRef.get().strip());
            }
            return decision;
        } catch (IOException e) {
            LOGGER.warn("Hook command failed to start (fail-open): {} - {}", command, e.getMessage());
            return HookDecision.failOpen(-1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("Hook command interrupted (fail-open): {}", command);
            return HookDecision.failOpen(-1);
        }
    }
}
