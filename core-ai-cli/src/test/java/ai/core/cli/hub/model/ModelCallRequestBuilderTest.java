package ai.core.cli.hub.model;

import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubExitCodes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class ModelCallRequestBuilderTest {
    @TempDir
    Path dir;

    @Test
    void buildsSystemHistoryAndUserInOrder() {
        var builder = builder();
        builder.system = "be brief";
        builder.messagesJson = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"},{\"role\":\"assistant\",\"content\":\"hello\"}]}";
        builder.user = "next";
        builder.temperature = 0.2;
        builder.maxTokens = 100;
        builder.reasoningEffort = "low";

        var body = builder.build();

        assertEquals("gpt-test", body.get("model"));
        assertEquals(Boolean.FALSE, body.get("stream"));
        assertEquals(0.2, body.get("temperature"));
        assertEquals(100, body.get("max_completion_tokens"));
        assertEquals("low", body.get("reasoning_effort"));
        var messages = (List<?>) body.get("messages");
        assertEquals(4, messages.size());
        assertEquals("system", role(messages.get(0)));
        assertEquals("user", role(messages.get(1)));
        assertEquals("assistant", role(messages.get(2)));
        assertEquals("next", ((Map<?, ?>) messages.get(3)).get("content"));
        assertFalse(body.containsKey("response_format"));
    }

    @Test
    void inlinesAttachmentsIntoTrailingUserMessage() throws IOException {
        var image = Files.write(dir.resolve("a.png"), new byte[]{1, 2, 3});
        var pdf = Files.write(dir.resolve("doc.pdf"), new byte[]{4, 5});
        var text = Files.writeString(dir.resolve("notes.md"), "# notes", StandardCharsets.UTF_8);
        var builder = builder();
        builder.user = "look";
        builder.files = List.of(image, pdf, text);
        builder.imageUrls = List.of("https://example.com/x.jpg");

        var messages = (List<?>) builder.build().get("messages");
        var parts = (List<?>) ((Map<?, ?>) messages.getFirst()).get("content");

        assertEquals(5, parts.size());
        assertEquals("look", ((Map<?, ?>) parts.get(0)).get("text"));
        assertEquals("https://example.com/x.jpg", imageUrl(parts.get(1)));
        assertEquals("data:image/png;base64,AQID", imageUrl(parts.get(2)));
        var file = (Map<?, ?>) ((Map<?, ?>) parts.get(3)).get("file");
        assertEquals("doc.pdf", file.get("filename"));
        assertEquals("data:application/pdf;base64,BAU=", file.get("file_data"));
        assertTrue(((String) ((Map<?, ?>) parts.get(4)).get("text")).contains("# notes"));
    }

    @Test
    void responseSchemaUsesTitleAndIsNonStrictByDefault() {
        var builder = builder();
        builder.user = "extract";
        builder.responseSchemaJson = "{\"title\":\"invoice data\",\"type\":\"object\",\"properties\":{\"total\":{\"type\":\"number\"}}}";

        var format = (Map<?, ?>) builder.build().get("response_format");

        assertEquals("json_schema", format.get("type"));
        var definition = (Map<?, ?>) format.get("json_schema");
        assertEquals("invoice_data", definition.get("name"));
        assertEquals(Boolean.FALSE, definition.get("strict"));
        assertEquals("object", ((Map<?, ?>) definition.get("schema")).get("type"));
        assertTrue(builder.structured());
    }

    @Test
    void jsonObjectFormat() {
        var builder = builder();
        builder.user = "give json";
        builder.jsonObject = true;

        assertEquals(Map.of("type", "json_object"), builder.build().get("response_format"));
    }

    @Test
    void rejectsInvalidInput() {
        assertUsage(builder());

        var badRole = builder();
        badRole.messagesJson = "[{\"role\":\"robot\",\"content\":\"x\"}]";
        assertUsage(badRole);

        var badSchema = builder();
        badSchema.user = "x";
        badSchema.responseSchemaJson = "[1]";
        assertUsage(badSchema);

        var both = builder();
        both.user = "x";
        both.responseSchemaJson = "{}";
        both.jsonObject = true;
        assertUsage(both);
    }

    @Test
    void rejectsBinaryAttachment() throws IOException {
        var binary = Files.write(dir.resolve("a.docx"), new byte[]{1, 2});
        var builder = builder();
        builder.user = "x";
        builder.files = List.of(binary);
        assertUsage(builder);
    }

    @Test
    void parsesStructuredResult() {
        var response = Map.<String, Object>of(
                "model", "gpt-test-2025",
                "choices", List.of(Map.of("message", Map.of("role", "assistant", "content", "```json\n{\"total\": 3}\n```"),
                        "finish_reason", "stop")),
                "usage", Map.of("prompt_tokens", 10, "completion_tokens", 5));

        var result = ModelCallResult.from(response, "gpt-test", true);

        assertEquals("gpt-test-2025", result.model());
        assertEquals(Map.of("total", 3), result.output());
        assertEquals(10L, result.inputTokens());
        assertEquals(5L, result.outputTokens());
        assertFalse(result.failed());
    }

    @Test
    void flagsInvalidStructuredResult() {
        var response = Map.<String, Object>of("choices", List.of(Map.of("message", Map.of("content", "not json"))));

        var result = ModelCallResult.from(response, "gpt-test", true);

        assertTrue(result.failed());
        assertNull(result.output());
        assertEquals("gpt-test", result.model());
    }

    private ModelCallRequestBuilder builder() {
        var builder = new ModelCallRequestBuilder();
        builder.model = "gpt-test";
        return builder;
    }

    private void assertUsage(ModelCallRequestBuilder builder) {
        var error = assertThrows(HubCliError.class, builder::build);
        assertEquals(HubExitCodes.USAGE, error.exitCode);
    }

    private String role(Object message) {
        return (String) ((Map<?, ?>) message).get("role");
    }

    private String imageUrl(Object part) {
        return (String) ((Map<?, ?>) ((Map<?, ?>) part).get("image_url")).get("url");
    }
}
