package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.BudgetProfile;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameters;
import ai.core.tool.ToolCallResult;
import ai.core.tool.async.AsyncToolTaskExecutor;
import ai.core.utils.InputStreamUtil;
import core.framework.util.Strings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * @author stephen
 */
public class PythonScriptTool extends ToolCall {
    public static final String TOOL_NAME = "run_python_script";

    private static final long DEFAULT_TIMEOUT_SECONDS = 60;
    private static final long MAX_SYNC_TIMEOUT_SECONDS = 600;
    private static final long ASYNC_TIMEOUT_SECONDS = 600;
    private static final Logger LOGGER = LoggerFactory.getLogger(PythonScriptTool.class);
    private static final String TOOL_DESC = """
            Executes a Python script and returns its output.


            Usage:

            - Provide Python code via 'code' parameter OR a script file path via 'script_path' parameter.

            - If both 'code' and 'script_path' are provided, 'code' takes precedence.

            - Synchronous runs default to 60 seconds and are capped at 600000ms (10 minutes) via 'timeout_ms'.

            - Set 'async' to true for long-running scripts (negotiated up to the sandbox async job cap, typically 7200000ms / 2 hours). Use 'async_task_output' (poll/wait/cancel) or finish your turn for automatic completion notification.

            - The output of the script (stdout and stderr) will be returned as a string.

            - If the script times out or exits with a non-zero code, an error message will be returned.
            """;

    public static Builder builder() {
        return new Builder();
    }

    public static String exec(String code, long timeout) {
        return exec(code, null, timeout);
    }

    public static String exec(String code, Path scriptPath, long timeout) {
        return exec(code, scriptPath, timeout, Map.of());
    }

    public static String exec(String code, Path scriptPath, long timeout, Map<String, String> environment) {
        Path tmp = null;
        boolean shouldDeleteTmp = false;

        try {
            var scriptInfo = prepareScript(code, scriptPath);
            if (scriptInfo.error != null) {
                return scriptInfo.error;
            }
            tmp = scriptInfo.tempFile;
            shouldDeleteTmp = scriptInfo.shouldDeleteTemp;

            return runPythonProcess(scriptInfo.executeScript, timeout, environment);
        } catch (Exception e) {
            var error = "Python script execution failed: " + e.getClass().getSimpleName() + " - " + e.getMessage();
            LOGGER.error(error, e);
            return error;
        } finally {
            if (shouldDeleteTmp && tmp != null) {
                deleteTempFile(tmp);
            }
        }
    }

    private static ScriptInfo prepareScript(String code, Path scriptPath) throws IOException {
        if (code != null && !code.isBlank()) {
            var tmp = core.framework.util.Files.tempFile();
            Files.writeString(tmp, code);
            LOGGER.debug("Python script written to temp file: {}", tmp.toAbsolutePath());
            return new ScriptInfo(tmp, tmp, true, null);
        } else if (scriptPath != null) {
            if (!Files.exists(scriptPath)) {
                return new ScriptInfo(null, null, false, "Error: Script file does not exist: " + scriptPath);
            }
            if (!Files.isReadable(scriptPath)) {
                return new ScriptInfo(null, null, false, "Error: Script file is not readable: " + scriptPath);
            }
            LOGGER.debug("Executing Python script from path: {}", scriptPath.toAbsolutePath());
            return new ScriptInfo(null, scriptPath, false, null);
        } else {
            return new ScriptInfo(null, null, false, "Error: Either 'code' or 'script_path' parameter is required");
        }
    }

    private static String runPythonProcess(Path executeScript, long timeout, Map<String, String> environment) throws IOException {
        var parent = executeScript.getParent();
        var dir = parent != null
                ? parent.toAbsolutePath().toString()
                : core.framework.util.Files.tempDir().toAbsolutePath().toString();

        var command = new ArrayList<>(Arrays.asList("python", executeScript.toAbsolutePath().toString()));
        var pb = new ProcessBuilder(command);
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        if (environment != null && !environment.isEmpty()) {
            pb.environment().putAll(environment);
        }
        pb.directory(new File(dir));
        pb.redirectErrorStream(true);

        LOGGER.debug("Executing Python script with timeout {} seconds", timeout);
        var process = pb.start();
        try {
            return handleProcessResult(process, timeout);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                waitFor(process);
            }
        }
    }

    private static String handleProcessResult(Process process, long timeout) {
        var timedOut = waitFor(process, timeout);

        if (timedOut) {
            process.destroyForcibly();
            waitFor(process);
            var errorLines = readProcessOutput(process);
            var error = "Python script timed out after " + timeout + " seconds\nPlease check your script\n" + String.join("\n", errorLines);
            LOGGER.warn(error);
            return error;
        }

        var outputLines = readProcessOutput(process);
        var exitCode = process.exitValue();

        if (exitCode != 0) {
            var error = "Python script exited with code " + exitCode + ":\n" + String.join("\n", outputLines);
            LOGGER.warn(error);
            return error;
        }

        LOGGER.debug("Python script executed successfully, output: {} lines", outputLines.size());
        return outputLines.isEmpty() ? "" : String.join("\n", outputLines);
    }

    private static java.util.List<String> readProcessOutput(Process process) {
        try {
            return InputStreamUtil.readStream(process.getInputStream());
        } catch (IOException e) {
            LOGGER.error("Failed to read process output: {}", e.getMessage());
            return java.util.List.of("Error reading output: " + e.getMessage());
        }
    }

    private static void deleteTempFile(Path tmp) {
        try {
            Files.deleteIfExists(tmp);
        } catch (IOException e) {
            LOGGER.warn("Failed to delete temp file: {}, {}", tmp, e.getMessage());
        }
    }

    private static void waitFor(Process process) {
        try {
            process.waitFor();
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    private static boolean waitFor(Process process, long timeout) {
        boolean timedOut;
        try {
            timedOut = !process.waitFor(timeout, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            timedOut = true;
        }
        return timedOut;
    }

    @Override
    public ToolCallResult execute(String text, ExecutionContext context) {
        return doExecute(text, context.getProcessEnvironment());
    }

    @Override
    public ToolCallResult execute(String text) {
        return doExecute(text, Map.of());
    }

    @Override
    public long getRequestedTimeoutMs(String arguments) {
        try {
            var argsMap = parseArguments(arguments);
            if (Boolean.TRUE.equals(argsMap.get("async"))) {
                return 10_000L;
            }
            long ms = resolveLocalSyncTimeoutSeconds(argsMap) * 1000L;
            return Math.min(MAX_SYNC_TIMEOUT_SECONDS * 1000L, Math.max(1000L, ms));
        } catch (RuntimeException ignored) {
            return DEFAULT_TIMEOUT_SECONDS * 1000L;
        }
    }

    @Override
    public BudgetProfile budgetProfile(String arguments, ExecutionContext context) {
        try {
            var argsMap = parseArguments(arguments);
            if (Boolean.TRUE.equals(argsMap.get("async"))) {
                return BudgetProfile.cheap(10_000L);
            }
        } catch (RuntimeException ignored) {
            // fall through to default expensive profile
        }
        return BudgetProfile.expensive(getRequestedTimeoutMs(arguments));
    }

    private long resolveLocalSyncTimeoutSeconds(Map<String, Object> argsMap) {
        var timeoutMsObj = argsMap.get("timeout_ms");
        if (timeoutMsObj instanceof Number n && n.longValue() > 0) {
            return Math.min(MAX_SYNC_TIMEOUT_SECONDS, Math.max(1L, (n.longValue() + 999L) / 1000L));
        }
        var timeoutSecObj = argsMap.get("timeout");
        if (timeoutSecObj instanceof Number n && n.longValue() > 0) {
            return Math.min(MAX_SYNC_TIMEOUT_SECONDS, Math.max(1L, n.longValue()));
        }
        return DEFAULT_TIMEOUT_SECONDS;
    }

    private ToolCallResult doExecute(String text, Map<String, String> environment) {
        long startTime = System.currentTimeMillis();
        try {
            var argsMap = parseArguments(text);
            var code = getStringValue(argsMap, "code");
            var scriptPathStr = getStringValue(argsMap, "script_path");
            var asyncMode = Boolean.TRUE.equals(argsMap.get("async"));

            if (Strings.isBlank(code) && Strings.isBlank(scriptPathStr)) {
                return ToolCallResult.failed("Error: Either 'code' or 'script_path' parameter is required")
                        .withDuration(System.currentTimeMillis() - startTime);
            }

            Path scriptPath = scriptPathStr != null ? Path.of(scriptPathStr) : null;

            if (asyncMode) {
                return executeAsync(code, scriptPath, startTime, environment);
            }

            var timeoutSeconds = resolveLocalSyncTimeoutSeconds(argsMap);
            var result = exec(code, scriptPath, timeoutSeconds, environment);
            return ToolCallResult.completed(result)
                    .withDuration(System.currentTimeMillis() - startTime)
                    .withStats("codeLength", code != null ? code.length() : 0)
                    .withStats("scriptPath", scriptPathStr);
        } catch (Exception e) {
            var error = "Failed to parse Python script arguments: " + e.getMessage();
            return ToolCallResult.failed(error, e)
                    .withDuration(System.currentTimeMillis() - startTime);
        }
    }

    private ToolCallResult executeAsync(String code, Path scriptPath, long startTime, Map<String, String> environment) {
        var asyncExecutor = AsyncToolTaskExecutor.getInstance();
        var taskId = asyncExecutor.submit("py", TOOL_NAME, () -> exec(code, scriptPath, ASYNC_TIMEOUT_SECONDS, environment));

        var message = scriptPath != null
                ? "Executing script: " + scriptPath
                : "Executing Python code (" + (code != null ? code.length() : 0) + " chars)";

        return ToolCallResult.pending(taskId, message)
                .withDuration(System.currentTimeMillis() - startTime)
                .withStats("async", Boolean.TRUE);
    }

    @Override
    public ToolCallResult poll(String taskId) {
        return AsyncToolTaskExecutor.getInstance().poll(taskId);
    }

    @Override
    public ToolCallResult cancel(String taskId) {
        return AsyncToolTaskExecutor.getInstance().cancel(taskId);
    }

    private record ScriptInfo(Path tempFile, Path executeScript, boolean shouldDeleteTemp, String error) {
    }

    public static class Builder extends ToolCall.Builder<Builder, PythonScriptTool> {
        @Override
        protected Builder self() {
            return this;
        }

        public PythonScriptTool build() {
            this.name(TOOL_NAME);
            this.description(TOOL_DESC);
            this.parameters(ToolCallParameters.of(
                    ToolCallParameters.ParamSpec.of(String.class, "code", "Python code to execute. Either 'code' or 'script_path' is required."),
                    ToolCallParameters.ParamSpec.of(String.class, "script_path", "Path to a Python script file to execute. Either 'code' or 'script_path' is required."),
                    ToolCallParameters.ParamSpec.of(Boolean.class, "async", "Set to true to run the script asynchronously as a sandbox job. Use 'async_task_output' or wait for automatic completion notification."),
                    ToolCallParameters.ParamSpec.of(Integer.class, "timeout_ms", "Optional timeout in milliseconds (sync: default 60000, max 600000; async=true: negotiated up to the sandbox async job cap, typically 7200000 / 2h)")
            ));
            var tool = new PythonScriptTool();
            build(tool);
            return tool;
        }
    }
}
