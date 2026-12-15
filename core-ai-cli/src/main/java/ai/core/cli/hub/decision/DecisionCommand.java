package ai.core.cli.hub.decision;

import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubExitCodes;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionUsage;
import ai.core.utils.JsonUtil;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * {@code core-ai-cli decision} — ask the hub's decision model (System One) for structured verdicts, either
 * once ({@code ask}) or as a long-lived newline-delimited JSON pipe ({@code serve}) that reuses one HTTP
 * connection across requests.
 *
 * @author Stephen
 */
@Command(name = "decision", description = "Ask a decision model (System One) for structured verdicts",
        subcommands = {DecisionAskCommand.class, DecisionServeCommand.class})
public class DecisionCommand implements Callable<Integer> {
    /** The single response body {@code ask} prints and {@code serve} frames, matching the builtin {@code decide} tool. */
    static Map<String, Object> decisionBody(DecisionResponse response, long elapsedMs) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", response.model());
        var answers = new LinkedHashMap<String, Object>();
        for (var entry : response.answers().entrySet()) answers.put(entry.getKey(), answerBody(entry.getValue()));
        body.put("answers", answers);
        if (response.usage() != null) body.put("usage", usageBody(response.usage()));
        body.put("duration_ms", elapsedMs);
        return body;
    }

    static Map<String, Object> answerBody(DecisionAnswer answer) {
        var value = new LinkedHashMap<String, Object>();
        if (answer.type() == null) return value;
        value.put("type", answer.type().value());
        switch (answer.type()) {
            case NOUL -> value.put("noul", answer.probability());
            case CHOICE -> {
                value.put("choice", answer.choice());
                if (answer.probabilities() != null) value.put("probabilities", answer.probabilities());
                if (answer.confidence() != null) value.put("confidence", answer.confidence());
            }
            case SCORE -> {
                if (answer.score() != null) value.put("score", answer.score());
                if (answer.legend() != null) value.put("legend", answer.legend());
                if (answer.probabilities() != null) value.put("probabilities", answer.probabilities());
                if (answer.confidence() != null) value.put("confidence", answer.confidence());
            }
            default -> throw new IllegalStateException("unsupported decision type: " + answer.type());
        }
        return value;
    }

    static Map<String, Object> usageBody(DecisionUsage usage) {
        var value = new LinkedHashMap<String, Object>();
        value.put("input_tokens", usage.inputTokens());
        value.put("output_tokens", usage.outputTokens());
        if (!usage.inputTokensByModality().isEmpty()) {
            value.put("input_tokens_by_modality", usage.inputTokensByModality());
        }
        return value;
    }

    static String answerLine(String name, DecisionAnswer answer) {
        if (answer.type() == null) return name + ": unknown";
        return switch (answer.type()) {
            case NOUL -> name + ": noul " + answer.probability();
            case CHOICE -> name + ": choice " + answer.choice()
                    + (answer.confidence() == null ? "" : " (confidence " + answer.confidence() + ")");
            case SCORE -> name + ": score " + answer.score();
        };
    }

    static String responseJson(Object id, DecisionResponse response, long elapsedMs) {
        var body = new LinkedHashMap<String, Object>();
        if (id != null) body.put("id", id);
        body.putAll(decisionBody(response, elapsedMs));
        return json(body);
    }

    static String errorJson(Object id, String code, String message, int status) {
        var body = new LinkedHashMap<String, Object>();
        if (id != null) body.put("id", id);
        var error = new LinkedHashMap<String, Object>();
        error.put("code", code);
        error.put("message", message);
        error.put("status", status);
        body.put("error", error);
        return json(body);
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String json(Object body) {
        return JsonUtil.toJson(body);
    }

    @Option(names = {"-h", "--help"}, usageHelp = true, description = "Show help")
    boolean helpRequested;

    @Override
    public Integer call() {
        ConsoleWriter.println("Usage: core-ai-cli decision <ask|serve> [options]");
        ConsoleWriter.println("Run 'core-ai-cli decision <subcommand> --help' for details.");
        return HubExitCodes.USAGE;
    }
}
