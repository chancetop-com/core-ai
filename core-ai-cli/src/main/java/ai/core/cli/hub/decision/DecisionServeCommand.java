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
import ai.core.utils.JsonUtil;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * {@code core-ai-cli decision serve} — a long-lived process that answers many decisions over one stdin/stdout
 * pipe. It builds one {@link CoreAiGatewayDecisionProvider} before the loop and reuses it for every request, so
 * the pooled HTTP connection and its TLS session stay warm across calls.
 * <p>
 * Protocol: stdin is read line by line until EOF; blank lines are ignored and every other line is one request:
 * {@code {"id": "<opaque string, optional>", "model": "<optional>", "state": "...", "questions": <object or array>}}.
 * Each request produces exactly one stdout line and then stdout is flushed:
 * {@code {"id": ..., "model": "...", "answers": {...}, "usage": {...}, "duration_ms": N}} on success, or
 * {@code {"id": ..., "error": {"code": "...", "message": "...", "status": N}}} on failure. {@code id} is echoed
 * only when the request carried one. A per-request failure never terminates the loop; only EOF ends it (exit 0).
 * <p>
 * stdout is the protocol channel: nothing except those response lines may be written to it. Progress or
 * diagnostics belong on stderr, so this command deliberately writes to stderr only through
 * {@link HubCommandBase#metadata(String)} and never calls {@code println}.
 *
 * @author Stephen
 */
@Command(name = "serve", description = "Serve decision requests as newline-delimited JSON over stdin/stdout")
class DecisionServeCommand extends HubCommandBase {
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;
    private static final int MAX_TIMEOUT_SECONDS = 600;

    @Option(names = "--timeout", description = "Per-request timeout in seconds (default: 60, max: 600)")
    Integer timeout;

    @Override
    protected Integer execute() {
        int seconds = timeout();
        var credentials = credentials();
        var provider = new CoreAiGatewayDecisionProvider(credentials.serverUrl() + "/api/gateway/v1", credentials.apiKey());
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        var output = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        metadata("decision serve: reading NDJSON requests from stdin");
        try {
            String line = input.readLine();
            while (line != null) {
                if (!line.isBlank()) {
                    output.print(handle(line, provider, seconds));
                    output.print('\n');
                    output.flush();
                }
                line = input.readLine();
            }
        } catch (IOException e) {
            throw new HubCliError(HubExitCodes.TOOL_ERROR, "reading stdin failed: " + e.getMessage(), e);
        }
        return HubExitCodes.SUCCESS;
    }

    private String handle(String line, CoreAiGatewayDecisionProvider provider, int seconds) {
        Object id = null;
        try {
            var parsed = JsonUtil.fromJson(Object.class, line);
            if (!(parsed instanceof Map<?, ?> request)) {
                return DecisionCommand.errorJson(null, "bad_request", "each request line must be a JSON object", 400);
            }
            id = request.get("id");
            var state = string(request.get("state"));
            if (state == null || state.isBlank()) {
                return DecisionCommand.errorJson(id, "bad_request", "state is required", 400);
            }
            var decision = new DecisionRequest(DecisionCommand.blankToNull(string(request.get("model"))), state,
                    questions(request.get("questions")));
            var started = System.nanoTime();
            var response = provider.decide(decision, DecisionOptions.withTimeout(Duration.ofSeconds(seconds)));
            var elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            return DecisionCommand.responseJson(id, response, elapsedMs);
        } catch (DecisionException e) {
            return DecisionCommand.errorJson(id, codeFor(e), messageOf(e), e.statusCode());
        } catch (IllegalArgumentException e) {
            return DecisionCommand.errorJson(id, "bad_request", messageOf(e), 400);
        } catch (RuntimeException e) {
            return DecisionCommand.errorJson(id, "internal_error", messageOf(e), 0);
        }
    }

    private List<DecisionQuestion> questions(Object raw) {
        if (raw == null) throw new IllegalArgumentException("questions is required");
        var json = raw instanceof String text ? text : JsonUtil.toJson(raw);
        return DecisionQuestionParser.parse(json);
    }

    private String codeFor(DecisionException error) {
        if (error.code() != null && !error.code().isBlank()) return error.code();
        return switch (error.statusCode()) {
            case 401 -> "unauthorized";
            case 403 -> "permission_denied";
            case 404 -> "not_found";
            case 504 -> "timeout";
            default -> "request_failed";
        };
    }

    private String messageOf(RuntimeException error) {
        var message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private String string(Object value) {
        return value instanceof String text ? text : null;
    }

    private int timeout() {
        int seconds = timeout == null ? DEFAULT_TIMEOUT_SECONDS : timeout;
        if (seconds < 1 || seconds > MAX_TIMEOUT_SECONDS) {
            throw new HubCliError(HubExitCodes.USAGE, "--timeout must be between 1 and " + MAX_TIMEOUT_SECONDS + " seconds");
        }
        return seconds;
    }
}
