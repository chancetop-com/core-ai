package ai.core.cli.hub.model;

import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubExitCodes;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Builds the OpenAI chat.completions body of an ad-hoc {@code model call}: an optional system prompt,
 * the client-defined message history, then one trailing user message that carries {@code --user}
 * plus every attachment. Images and PDFs are inlined as base64 data URLs (the upstream model never
 * has to fetch a private blob), text-like files are inlined as text parts, and a JSON schema becomes
 * a {@code json_schema} response format named after its {@code title}, non-strict by default — the
 * same convention as a server-side LLM_CALL.
 *
 * @author stephen
 */
final class ModelCallRequestBuilder {
    static final long MAX_ATTACHMENT_BYTES = 20L * 1024 * 1024;
    private static final String DEFAULT_SCHEMA_NAME = "response";
    private static final Set<String> ROLES = Set.of("system", "developer", "user", "assistant", "tool");
    private static final Map<String, String> IMAGE_TYPES = Map.of(
            ".png", "image/png",
            ".jpg", "image/jpeg",
            ".jpeg", "image/jpeg",
            ".gif", "image/gif",
            ".webp", "image/webp");
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            ".txt", ".md", ".markdown", ".csv", ".tsv", ".json", ".jsonl", ".xml", ".yaml", ".yml", ".html", ".htm",
            ".log", ".sql", ".java", ".kt", ".kts", ".py", ".js", ".ts", ".tsx", ".jsx", ".go", ".rs", ".sh", ".ps1",
            ".properties", ".toml", ".ini", ".gradle");

    String model;
    String system;
    String messagesJson;
    String user;
    List<Path> files = List.of();
    List<String> imageUrls = List.of();
    Double temperature;
    Integer maxTokens;
    String reasoningEffort;
    String responseSchemaJson;
    String schemaName;
    boolean strict;
    boolean jsonObject;

    Map<String, Object> build() {
        if (model == null || model.isBlank()) throw usage("model required: pass --model <id> (see 'model list')");
        if (responseSchemaJson != null && jsonObject) throw usage("--response-schema and --json-object cannot be used together");
        var messages = new ArrayList<Object>();
        if (hasText(system)) messages.add(message("system", system));
        if (messagesJson != null) messages.addAll(parseMessages(messagesJson));
        var userMessage = userMessage();
        if (userMessage != null) messages.add(userMessage);
        if (messages.isEmpty()) throw usage("nothing to send: pass --user, --user-file or --messages-file");

        var body = new LinkedHashMap<String, Object>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", Boolean.FALSE);
        if (temperature != null) body.put("temperature", temperature);
        if (maxTokens != null) body.put("max_completion_tokens", maxTokens);
        if (hasText(reasoningEffort)) body.put("reasoning_effort", reasoningEffort);
        var responseFormat = responseFormat();
        if (responseFormat != null) body.put("response_format", responseFormat);
        return body;
    }

    boolean structured() {
        return responseSchemaJson != null || jsonObject;
    }

    private Map<String, Object> userMessage() {
        boolean hasAttachments = !files.isEmpty() || !imageUrls.isEmpty();
        if (!hasAttachments) return hasText(user) ? message("user", user) : null;
        var parts = new ArrayList<Object>();
        if (hasText(user)) parts.add(textPart(user));
        for (var url : imageUrls) {
            if (hasText(url)) parts.add(imagePart(url));
        }
        for (var file : files) {
            parts.add(filePart(file));
        }
        return message("user", parts);
    }

    private List<Object> parseMessages(String json) {
        Object parsed = parseJson(json, "--messages-file");
        if (parsed instanceof Map<?, ?> wrapper && wrapper.get("messages") != null) parsed = wrapper.get("messages");
        if (!(parsed instanceof List<?> list)) throw usage("--messages-file must be a JSON array of messages or {\"messages\": [...]}");
        var result = new ArrayList<Object>();
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof Map<?, ?> entry)) throw usage("message #" + i + " is not a JSON object");
            if (!(entry.get("role") instanceof String role) || !ROLES.contains(role)) {
                throw usage("message #" + i + " has an invalid role; expected one of " + ROLES);
            }
            result.add(entry);
        }
        return result;
    }

    private Map<String, Object> responseFormat() {
        if (jsonObject) return Map.of("type", "json_object");
        if (responseSchemaJson == null) return null;
        Object parsed = parseJson(responseSchemaJson, "--response-schema");
        if (!(parsed instanceof Map<?, ?> schema)) throw usage("--response-schema must be a JSON object schema");
        var definition = new LinkedHashMap<String, Object>();
        definition.put("name", schemaName(schema));
        definition.put("strict", strict);
        definition.put("schema", schema);
        var format = new LinkedHashMap<String, Object>();
        format.put("type", "json_schema");
        format.put("json_schema", definition);
        return format;
    }

    private Object parseJson(String json, String option) {
        try {
            Object parsed = JsonUtil.OBJECT_MAPPER.readValue(json, Object.class);
            if (parsed == null) throw usage(option + " must not be JSON null");
            return parsed;
        } catch (JsonProcessingException e) {
            throw new HubCliError(HubExitCodes.USAGE, option + " is not valid JSON: " + e.getOriginalMessage(), e);
        }
    }

    private String schemaName(Map<?, ?> schema) {
        String name = hasText(schemaName) ? schemaName
                : schema.get("title") instanceof String title && !title.isBlank() ? title : DEFAULT_SCHEMA_NAME;
        String sanitized = name.replaceAll("[^A-Za-z0-9_-]", "_");
        return sanitized.length() > 64 ? sanitized.substring(0, 64) : sanitized;
    }

    private Map<String, Object> filePart(Path file) {
        if (file == null || !Files.isRegularFile(file)) throw usage("attachment file not found: " + file);
        Path fileName = file.getFileName();
        String name = fileName == null ? "attachment" : fileName.toString();
        byte[] bytes = read(file);
        String extension = extension(name);
        String imageType = IMAGE_TYPES.get(extension);
        if (imageType != null) return imagePart(dataUrl(imageType, bytes));
        if (".pdf".equals(extension)) {
            var content = new LinkedHashMap<String, Object>();
            content.put("filename", name);
            content.put("file_data", dataUrl("application/pdf", bytes));
            return Map.of("type", "file", "file", content);
        }
        String text = TEXT_EXTENSIONS.contains(extension) || extension.isEmpty() ? decodeUtf8(bytes) : null;
        if (text == null) {
            throw usage("unsupported attachment type: " + name + " (supported: images, PDF, UTF-8 text files)");
        }
        return textPart("<file name=\"" + name + "\">\n" + text + "\n</file>");
    }

    private byte[] read(Path file) {
        try {
            long size = Files.size(file);
            if (size > MAX_ATTACHMENT_BYTES) {
                throw usage("attachment too large: " + file.getFileName() + " (" + size + " bytes, limit " + MAX_ATTACHMENT_BYTES + ")");
            }
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new HubCliError(HubExitCodes.USAGE, "cannot read attachment " + file + ": " + e.getMessage(), e);
        }
    }

    private String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private String extension(String name) {
        var lower = name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        return dot < 0 ? "" : lower.substring(dot);
    }

    private String dataUrl(String mediaType, byte[] bytes) {
        return "data:" + mediaType + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    private Map<String, Object> imagePart(String url) {
        return Map.of("type", "image_url", "image_url", Map.of("url", url));
    }

    private Map<String, Object> textPart(String text) {
        return Map.of("type", "text", "text", text);
    }

    private Map<String, Object> message(String role, Object content) {
        var message = new LinkedHashMap<String, Object>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private HubCliError usage(String message) {
        return new HubCliError(HubExitCodes.USAGE, message);
    }
}
