package ai.core.cli.hub.model;

import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * One-shot, stateless completion against a hub chat model: the client defines every message (system
 * prompt, history, user turn and attachments) and nothing is registered on the server. The call goes
 * through the gateway's OpenAI-compatible chat.completions endpoint, so routing, failover, quota and
 * audit apply exactly as for any other gateway caller. {@code --response-schema} asks for structured
 * output and validates that the answer is JSON.
 *
 * @author stephen
 */
@Command(name = "call", description = "Call a chat model once with client-defined messages (stateless)")
class ModelCallCommand extends HubCommandBase {
    private static final int DEFAULT_TIMEOUT_SECONDS = 300;
    private static final int MAX_TIMEOUT_SECONDS = 600;
    private static final String STDIN = "-";

    @Option(names = {"-m", "--model"}, required = true, description = "Model id (see 'core-ai-cli model list')")
    String model;

    @Option(names = "--system", description = "System prompt")
    String system;

    @Option(names = "--system-file", paramLabel = "path", description = "Read the system prompt from a file ('-' for stdin)")
    Path systemFile;

    @Option(names = {"-u", "--user"}, description = "User message; attachments are added to this message")
    String user;

    @Option(names = "--user-file", paramLabel = "path", description = "Read the user message from a file ('-' for stdin); joined after --user")
    Path userFile;

    @Option(names = "--messages-file", paramLabel = "path",
            description = "OpenAI-style messages JSON array, or {\"messages\": [...]} ('-' for stdin); sent after --system and before --user")
    Path messagesFile;

    @Option(names = "--attach-file", paramLabel = "path", description = "Local image, PDF or text file to attach (repeatable)")
    List<Path> attachFiles;

    @Option(names = "--image-url", paramLabel = "url", description = "Image URL (or data URL) to attach (repeatable)")
    List<String> imageUrls;

    @Option(names = "--temperature", description = "Sampling temperature")
    Double temperature;

    @Option(names = "--max-tokens", description = "Max completion tokens")
    Integer maxTokens;

    @Option(names = "--reasoning-effort", description = "Reasoning effort, e.g. low | medium | high (see 'model list')")
    String reasoningEffort;

    @Option(names = "--response-schema", paramLabel = "json|path",
            description = "JSON schema for structured output: inline JSON object or a file path")
    String responseSchema;

    @Option(names = "--schema-name", description = "Name of the response schema (default: its title, or 'response')")
    String schemaName;

    @Option(names = "--strict", description = "Ask the model to follow --response-schema strictly")
    boolean strict;

    @Option(names = "--json-object", description = "Ask for any valid JSON object (no schema)")
    boolean jsonObject;

    @Option(names = "--timeout", description = "Seconds to wait for the model (default 300, max 600)")
    Integer timeoutSeconds;

    @Override
    protected Integer execute() {
        checkStdinUsage();
        var builder = new ModelCallRequestBuilder();
        builder.model = model;
        builder.system = join(system, readFile(systemFile, "--system-file"));
        builder.messagesJson = readFile(messagesFile, "--messages-file");
        builder.user = join(user, readFile(userFile, "--user-file"));
        builder.files = attachFiles == null ? List.of() : attachFiles;
        builder.imageUrls = imageUrls == null ? List.of() : imageUrls;
        builder.temperature = temperature;
        builder.maxTokens = maxTokens;
        builder.reasoningEffort = reasoningEffort;
        builder.responseSchemaJson = schemaJson();
        builder.schemaName = schemaName;
        builder.strict = strict;
        builder.jsonObject = jsonObject;
        var body = builder.build();

        var credentials = credentials();
        var client = new ModelHubClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure());
        metadata("calling " + model + " ...");
        var response = client.chatCompletions(body, Duration.ofSeconds(timeout()));
        var result = ModelCallResult.from(response, model, builder.structured());
        return new ModelCallRenderer().render(result, json(), quiet());
    }

    private void checkStdinUsage() {
        int stdinReaders = 0;
        for (var path : new Path[]{systemFile, userFile, messagesFile}) {
            if (path != null && STDIN.equals(path.toString())) stdinReaders++;
        }
        if (stdinReaders > 1) throw new HubCliError(HubExitCodes.USAGE, "only one of --system-file, --user-file, --messages-file can read stdin");
    }

    private String schemaJson() {
        if (responseSchema == null || responseSchema.isBlank()) return null;
        String trimmed = responseSchema.strip();
        if (trimmed.startsWith("{")) return trimmed;
        return readFile(Path.of(trimmed), "--response-schema");
    }

    private String readFile(Path path, String option) {
        if (path == null) return null;
        try {
            if (STDIN.equals(path.toString())) return new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new HubCliError(HubExitCodes.USAGE, "cannot read " + option + ": " + e.getMessage(), e);
        }
    }

    private String join(String inline, String fromFile) {
        boolean hasInline = inline != null && !inline.isBlank();
        boolean hasFile = fromFile != null && !fromFile.isBlank();
        if (hasInline && hasFile) return inline + "\n\n" + fromFile;
        return hasInline ? inline : fromFile;
    }

    private int timeout() {
        if (timeoutSeconds == null || timeoutSeconds <= 0) return DEFAULT_TIMEOUT_SECONDS;
        return Math.min(timeoutSeconds, MAX_TIMEOUT_SECONDS);
    }
}
