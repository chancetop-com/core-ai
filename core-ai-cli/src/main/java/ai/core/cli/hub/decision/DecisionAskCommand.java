package ai.core.cli.hub.decision;

import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.decision.CoreAiGatewayDecisionProvider;
import ai.core.decision.DecisionException;
import ai.core.decision.DecisionOptions;
import ai.core.decision.DecisionQuestion;
import ai.core.decision.DecisionQuestionParser;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.utils.JsonUtil;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * {@code core-ai-cli decision ask} — one decision call: sends the shared state plus typed questions and prints
 * the structured verdicts as human lines or as one JSON line that matches the builtin {@code decide} tool.
 *
 * @author Stephen
 */
@Command(name = "ask", description = "Ask a decision model once and print the answer")
class DecisionAskCommand extends HubCommandBase {
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;
    private static final int MAX_TIMEOUT_SECONDS = 600;

    @Option(names = "--state", description = "Shared state (plain text or JSON) the decision model judges")
    String state;

    @Option(names = "--state-file", paramLabel = "<path>", description = "Read the state from a file ('-' for stdin)")
    String stateFile;

    @Option(names = "--questions", description = "Questions as inline JSON: an object keyed by name, or an array of {name, type, instructions, criteria}")
    String questions;

    @Option(names = "--questions-file", paramLabel = "<path>", description = "Read the questions JSON from a file ('-' for stdin)")
    String questionsFile;

    @Option(names = "--args-file", paramLabel = "<path>",
            description = "Read one JSON object with state, questions and optional model from a file ('-' for stdin)")
    String argsFile;

    @Option(names = "--model", description = "Decision model id (omit to let the gateway pick its default)")
    String model;

    @Option(names = "--timeout", description = "Request timeout in seconds (default: 60, max: 600)")
    Integer timeout;

    @Override
    protected Integer execute() {
        checkStdinUsage();
        var request = request();
        var credentials = credentials();
        var provider = new CoreAiGatewayDecisionProvider(credentials.serverUrl() + "/api/gateway/v1", credentials.apiKey());
        var started = System.nanoTime();
        var response = decide(provider, request);
        var elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        render(response, elapsedMs);
        return HubExitCodes.SUCCESS;
    }

    private DecisionResponse decide(CoreAiGatewayDecisionProvider provider, DecisionRequest request) {
        try {
            return provider.decide(request, DecisionOptions.withTimeout(Duration.ofSeconds(timeout())));
        } catch (DecisionException e) {
            throw new HubCliError(exitCodeFor(e), describe(e), e);
        }
    }

    private void render(DecisionResponse response, long elapsedMs) {
        if (json() || raw()) {
            println(JsonUtil.toJson(DecisionCommand.decisionBody(response, elapsedMs)));
            return;
        }
        println("model: " + response.model());
        for (var entry : response.answers().entrySet()) {
            println(DecisionCommand.answerLine(entry.getKey(), entry.getValue()));
        }
        println("duration_ms: " + elapsedMs);
    }

    private DecisionRequest request() {
        if (argsFile != null) return argsRequest();
        if (state == null && stateFile == null && questions == null && questionsFile == null) {
            throw new HubCliError(HubExitCodes.USAGE,
                    "decision state is required (--state, --state-file or --args-file)");
        }
        return new DecisionRequest(DecisionCommand.blankToNull(model), state(), questions(oneOf(questions, questionsFile, "--questions", "--questions-file")));
    }

    private DecisionRequest argsRequest() {
        if (state != null || stateFile != null || questions != null || questionsFile != null) {
            throw new HubCliError(HubExitCodes.USAGE,
                    "--args-file cannot be combined with --state/--state-file/--questions/--questions-file");
        }
        Object parsed;
        try {
            parsed = JsonUtil.fromJson(Object.class, read(argsFile));
        } catch (RuntimeException e) {
            throw new HubCliError(HubExitCodes.USAGE, "args file must be valid JSON: " + e.getMessage(), e);
        }
        if (!(parsed instanceof Map<?, ?> object)) {
            throw new HubCliError(HubExitCodes.USAGE, "args file must contain a JSON object");
        }
        var stateValue = string(object.get("state"));
        if (stateValue == null || stateValue.isBlank()) {
            throw new HubCliError(HubExitCodes.USAGE, "args file must contain a non-blank state");
        }
        var questionsValue = object.get("questions");
        if (questionsValue == null) {
            throw new HubCliError(HubExitCodes.USAGE, "args file must contain questions");
        }
        var modelValue = DecisionCommand.blankToNull(model);
        if (modelValue == null) modelValue = DecisionCommand.blankToNull(string(object.get("model")));
        return new DecisionRequest(modelValue, stateValue, questions(questionsValue));
    }

    private String state() {
        var value = oneOf(state, stateFile, "--state", "--state-file");
        if (value == null || value.isBlank()) {
            throw new HubCliError(HubExitCodes.USAGE, "decision state is required (--state or --state-file)");
        }
        return value;
    }

    private List<DecisionQuestion> questions(Object raw) {
        var json = raw instanceof String text ? text : JsonUtil.toJson(raw);
        try {
            return DecisionQuestionParser.parse(json);
        } catch (IllegalArgumentException e) {
            throw new HubCliError(HubExitCodes.USAGE, e.getMessage(), e);
        }
    }

    private String string(Object value) {
        return value instanceof String text ? text : null;
    }

    private String oneOf(String inline, String file, String inlineFlag, String fileFlag) {
        if ((inline == null) == (file == null)) {
            throw new HubCliError(HubExitCodes.USAGE, "pass exactly one of " + inlineFlag + " or " + fileFlag);
        }
        return file == null ? inline : read(file);
    }

    private String read(String path) {
        if ("-".equals(path)) {
            try {
                return new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new HubCliError(HubExitCodes.USAGE, "cannot read stdin: " + e.getMessage(), e);
            }
        }
        try {
            return Files.readString(Path.of(path), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            throw new HubCliError(HubExitCodes.USAGE, "cannot read " + path + ": " + e.getMessage(), e);
        }
    }

    private void checkStdinUsage() {
        int stdinCount = 0;
        for (var value : new String[]{state, stateFile, questions, questionsFile, argsFile}) {
            if ("-".equals(value)) stdinCount++;
        }
        if (stdinCount > 1) {
            throw new HubCliError(HubExitCodes.USAGE,
                    "at most one of --state / --state-file / --questions / --questions-file / --args-file may read stdin ('-')");
        }
    }

    private int timeout() {
        int seconds = timeout == null ? DEFAULT_TIMEOUT_SECONDS : timeout;
        if (seconds < 1 || seconds > MAX_TIMEOUT_SECONDS) {
            throw new HubCliError(HubExitCodes.USAGE, "--timeout must be between 1 and " + MAX_TIMEOUT_SECONDS + " seconds");
        }
        return seconds;
    }

    private int exitCodeFor(DecisionException error) {
        return switch (error.statusCode()) {
            case 401 -> HubExitCodes.UNAUTHENTICATED;
            case 403 -> HubExitCodes.FORBIDDEN;
            case 404 -> HubExitCodes.NOT_FOUND;
            case 504 -> HubExitCodes.TIMEOUT;
            default -> HubExitCodes.TOOL_ERROR;
        };
    }

    private String describe(DecisionException error) {
        var detail = error.getMessage() == null ? "decision request failed" : error.getMessage();
        return error.code() == null ? detail : detail + " (" + error.code() + ")";
    }
}
