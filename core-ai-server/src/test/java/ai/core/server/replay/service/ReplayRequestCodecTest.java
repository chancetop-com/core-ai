package ai.core.server.replay.service;

import ai.core.llm.domain.ReasoningEffort;
import ai.core.llm.domain.RoleType;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Replay request decoding: ChatML string content is normalized to the array form before
 * JsonUtil deserialization (the project mapper ignores @JsonDeserialize), and gateway span
 * bodies recorded in the Anthropic Messages or Responses protocol are converted to ChatML.
 *
 * @author stephen
 */
class ReplayRequestCodecTest {
    private static final String ANTHROPIC_JSON = "{\"model\":\"deepseek-flash\",\"max_tokens\":1024,"
            + "\"system\":[{\"type\":\"text\",\"text\":\"be nice\"}],"
            + "\"tools\":[{\"name\":\"read_file\",\"description\":\"read a file\","
            + "\"input_schema\":{\"type\":\"object\",\"properties\":{}}}],"
            + "\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"read a.txt\"}]},"
            + "{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"read_file\","
            + "\"input\":{\"path\":\"a.txt\"}}]},"
            + "{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"toolu_1\",\"content\":\"file body\"}]}]}";

    private static final String RESPONSES_JSON = "{\"model\":\"deepseek-flash\",\"instructions\":\"be brief\","
            + "\"max_output_tokens\":2048,\"tool_choice\":\"none\",\"reasoning\":{\"effort\":\"medium\"},"
            + "\"tools\":[{\"type\":\"function\",\"name\":\"read_file\",\"description\":\"read a file\",\"strict\":true,"
            + "\"parameters\":{\"type\":\"object\",\"properties\":{}}}],"
            + "\"input\":[{\"role\":\"user\",\"content\":[{\"type\":\"input_text\",\"text\":\"read a.txt\"}]},"
            + "{\"type\":\"function_call\",\"call_id\":\"call_1\",\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\\\"a.txt\\\"}\"},"
            + "{\"type\":\"function_call\",\"call_id\":\"call_2\",\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\\\"b.txt\\\"}\"},"
            + "{\"type\":\"function_call_output\",\"call_id\":\"call_1\",\"output\":\"file body\"}]}";

    @Test
    void parseHandlesStringContent() {
        var request = ReplayRequestCodec.parse("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");

        assertEquals(1, request.messages.size());
        assertEquals("hi", request.messages.getFirst().getTextContent());
    }

    @Test
    void parseHandlesArrayContentWithMixedParts() {
        var json = "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"look\"},"
                + "{\"type\":\"image_url\",\"image_url\":{\"url\":\"https://example.com/a.png\"}}]}]}";

        var request = ReplayRequestCodec.parse(json);

        assertEquals(1, request.messages.size());
        assertEquals("look", request.messages.getFirst().getTextContent());
    }

    @Test
    void parseHandlesToolsAndToolCalls() {
        var json = "{\"messages\":[{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call-1\","
                + "\"function\":{\"name\":\"search\",\"arguments\":\"{\\\"q\\\":\\\"x\\\"}\"}}]},"
                + "{\"role\":\"tool\",\"tool_call_id\":\"call-1\",\"content\":\"result\"}],"
                + "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"search\",\"description\":\"d\","
                + "\"parameters\":{\"type\":\"object\",\"properties\":{}}}}]}";

        var request = ReplayRequestCodec.parse(json);

        assertEquals(2, request.messages.size());
        assertEquals(1, request.messages.getFirst().toolCalls.size());
        assertEquals("search", request.tools.getFirst().function.name);
        assertEquals("result", request.messages.get(1).getTextContent());
    }

    @Test
    void parseRejectsMalformedJson() {
        assertThrows(RuntimeException.class, () -> ReplayRequestCodec.parse("not json"));
    }

    @Test
    void normalizeWrapsStringContent() {
        var normalized = ReplayRequestCodec.normalize("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");

        assertEquals("{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"hi\"}]}]}", normalized);
    }

    @Test
    @SuppressWarnings("unchecked")
    void convertsAnthropicMessagesRequestToChatML() {
        var chat = JsonUtil.toMap(ReplayRequestCodec.toChatML(ANTHROPIC_JSON));

        var messages = (List<Map<String, Object>>) chat.get("messages");
        assertEquals(4, messages.size());
        assertEquals("system", messages.get(0).get("role"));
        assertEquals("be nice", messages.get(0).get("content"));
        assertEquals("user", messages.get(1).get("role"));
        assertEquals("read a.txt", messages.get(1).get("content"));
        assertEquals("assistant", messages.get(2).get("role"));
        var toolCalls = (List<Map<String, Object>>) messages.get(2).get("tool_calls");
        assertEquals("toolu_1", toolCalls.getFirst().get("id"));
        assertEquals("read_file", ((Map<String, Object>) toolCalls.getFirst().get("function")).get("name"));
        assertEquals("tool", messages.get(3).get("role"));
        assertEquals("toolu_1", messages.get(3).get("tool_call_id"));
        assertEquals("file body", messages.get(3).get("content"));

        var tools = (List<Map<String, Object>>) chat.get("tools");
        var function = (Map<String, Object>) tools.getFirst().get("function");
        assertEquals("read_file", function.get("name"));
        assertEquals("read a file", function.get("description"));
        assertInstanceOf(Map.class, function.get("parameters"));
        assertEquals(1024, chat.get("max_completion_tokens"));
    }

    @Test
    void parseAnthropicRequestDecodesChatML() {
        var request = ReplayRequestCodec.parse(ANTHROPIC_JSON);

        assertEquals(4, request.messages.size());
        assertEquals(RoleType.SYSTEM, request.messages.get(0).role);
        assertEquals("be nice", request.messages.get(0).getTextContent());
        assertEquals(RoleType.ASSISTANT, request.messages.get(2).role);
        assertEquals(1, request.messages.get(2).toolCalls.size());
        assertEquals("toolu_1", request.messages.get(2).toolCalls.getFirst().id);
        assertEquals("read_file", request.messages.get(2).toolCalls.getFirst().function.name);
        assertEquals(RoleType.TOOL, request.messages.get(3).role);
        assertEquals("read_file", request.tools.getFirst().function.name);
        assertEquals(1024, request.maxCompletionTokens);
    }

    @Test
    @SuppressWarnings("unchecked")
    void convertsResponsesRequestToChatML() {
        var chat = JsonUtil.toMap(ReplayRequestCodec.toChatML(RESPONSES_JSON));

        var messages = (List<Map<String, Object>>) chat.get("messages");
        assertEquals(4, messages.size());
        assertEquals("system", messages.get(0).get("role"));
        assertEquals("be brief", messages.get(0).get("content"));
        assertEquals("user", messages.get(1).get("role"));
        assertEquals("read a.txt", messages.get(1).get("content"));
        assertEquals("assistant", messages.get(2).get("role"));
        var toolCalls = (List<Map<String, Object>>) messages.get(2).get("tool_calls");
        assertEquals(2, toolCalls.size());
        assertEquals("call_1", toolCalls.get(0).get("id"));
        assertEquals("{\"path\":\"a.txt\"}", ((Map<String, Object>) toolCalls.get(0).get("function")).get("arguments"));
        assertEquals("call_2", toolCalls.get(1).get("id"));
        assertEquals("tool", messages.get(3).get("role"));
        assertEquals("call_1", messages.get(3).get("tool_call_id"));
        assertEquals("file body", messages.get(3).get("content"));

        var tools = (List<Map<String, Object>>) chat.get("tools");
        assertEquals("function", tools.getFirst().get("type"));
        var function = (Map<String, Object>) tools.getFirst().get("function");
        assertEquals("read_file", function.get("name"));
        assertEquals("read a file", function.get("description"));
        assertEquals(Boolean.TRUE, function.get("strict"));
        assertEquals("none", chat.get("tool_choice"));
        assertEquals(2048, chat.get("max_completion_tokens"));
        assertEquals("high", chat.get("reasoning_effort"));
    }

    @Test
    void parseResponsesRequestDecodesChatML() {
        var request = ReplayRequestCodec.parse(RESPONSES_JSON);

        assertEquals(4, request.messages.size());
        assertEquals(RoleType.SYSTEM, request.messages.get(0).role);
        assertEquals("be brief", request.messages.get(0).getTextContent());
        assertEquals(2, request.messages.get(2).toolCalls.size());
        assertEquals("call_2", request.messages.get(2).toolCalls.get(1).id);
        assertEquals(RoleType.TOOL, request.messages.get(3).role);
        assertEquals("read_file", request.tools.getFirst().function.name);
        assertEquals("none", request.toolChoice);
        assertEquals(2048, request.maxCompletionTokens);
        assertEquals(ReasoningEffort.HIGH, request.reasoningEffort);
    }

    @Test
    void responsesInputAcceptsStringAndSkipsNonFunctionTools() {
        var json = "{\"input\":\"hello\",\"tools\":[{\"type\":\"web_search\"},{\"type\":\"function\",\"name\":\"ping\"}]}";

        var request = ReplayRequestCodec.parse(json);

        assertEquals(1, request.messages.size());
        assertEquals("hello", request.messages.getFirst().getTextContent());
        assertEquals(1, request.tools.size());
        assertEquals("ping", request.tools.getFirst().function.name);
    }

    @Test
    void leavesChatMLUntouched() {
        var chatml = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}],"
                + "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"ping\",\"description\":\"d\","
                + "\"parameters\":{\"type\":\"object\",\"properties\":{}}}}]}";

        assertEquals(chatml, ReplayRequestCodec.toChatML(chatml));
        assertEquals("plain text", ReplayRequestCodec.toChatML("plain text"));
        assertNull(ReplayRequestCodec.toChatML(null));
    }
}
