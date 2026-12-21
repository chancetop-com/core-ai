package ai.core.server.replay.service;

import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.server.gateway.AnthropicMessagesProtocol;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Decodes replay request JSON into {@link CompletionRequest}.
 * <p>
 * A gateway span snapshots the raw client body, which speaks one of three protocols: ChatML
 * (chat completions), Anthropic Messages (top-level {@code system}, tools described by
 * {@code input_schema}, {@code tool_use} / {@code tool_result} content blocks) or the OpenAI
 * Responses format ({@code instructions} plus {@code input} items and flat function tools).
 * The latter two are translated to ChatML by {@link #toChatML} so the replay editor and the
 * executor only ever deal with one shape.
 * <p>
 * The project's JsonUtil mapper (core-ng {@code JSONAnnotationIntrospector}) does not
 * honor Jackson's {@code @JsonDeserialize}, so {@code Message.ContentListDeserializer}
 * never runs and plain string content ({@code "content": "hi"}) cannot deserialize into
 * {@code List<Content>} — the most common span input shape. Normalizing string content to
 * the array form {@code [{"type":"text","text":...}]} before deserialization is
 * semantically identical for upstream providers.
 *
 * @author stephen
 */
final class ReplayRequestCodec {
    static CompletionRequest parse(String requestJson) {
        return JsonUtil.fromJson(CompletionRequest.class, normalize(requestJson));
    }

    /**
     * Rewrites an Anthropic Messages or Responses request body as ChatML. Inputs that are
     * already ChatML, blank, or not a JSON object are returned unchanged.
     */
    static String toChatML(String requestJson) {
        if (requestJson == null || requestJson.isBlank()) return requestJson;
        Map<String, Object> root;
        try {
            root = JsonUtil.toMap(requestJson);
        } catch (RuntimeException e) {
            return requestJson;
        }
        if (isAnthropicMessages(root)) return JsonUtil.toJson(anthropicToChat(root));
        if (isResponsesRequest(root)) return JsonUtil.toJson(responsesToChat(root));
        return requestJson;
    }

    private static boolean isAnthropicMessages(Map<String, Object> root) {
        if (!(root.get("messages") instanceof List<?> messages)) return false;
        if (root.get("system") != null) return true;
        if (root.get("tools") instanceof List<?> tools && hasAnthropicTool(tools)) return true;
        for (var message : messages) {
            if (message instanceof Map<?, ?> map && hasAnthropicBlocks(map.get("content"))) return true;
        }
        return false;
    }

    private static boolean isResponsesRequest(Map<String, Object> root) {
        if (root.get("messages") instanceof List<?>) return false;
        return root.get("input") instanceof List<?> || root.get("input") instanceof String || root.get("instructions") != null;
    }

    static String normalize(String requestJson) {
        var root = toChatRoot(JsonUtil.toMap(requestJson));
        wrapStringContent(root);
        return JsonUtil.toJson(root);
    }

    private static boolean hasAnthropicTool(List<?> tools) {
        for (var tool : tools) {
            if (tool instanceof Map<?, ?> toolMap && toolMap.containsKey("input_schema")) return true;
        }
        return false;
    }

    private static boolean hasAnthropicBlocks(Object content) {
        if (!(content instanceof List<?> blocks)) return false;
        for (var block : blocks) {
            if (!(block instanceof Map<?, ?> blockMap)) continue;
            var type = blockMap.get("type");
            if ("tool_use".equals(type) || "tool_result".equals(type) || "thinking".equals(type)) return true;
        }
        return false;
    }

    private static Map<String, Object> toChatRoot(Map<String, Object> root) {
        if (isAnthropicMessages(root)) return toMutable(anthropicToChat(root));
        if (isResponsesRequest(root)) return toMutable(responsesToChat(root));
        return root;
    }

    // round-trip through JSON so converted bodies (which mix immutable Map.of entries) come back mutable
    private static Map<String, Object> toMutable(Map<String, Object> body) {
        return JsonUtil.toMap(JsonUtil.toJson(body));
    }

    private static Map<String, Object> anthropicToChat(Map<String, Object> root) {
        var model = root.get("model") instanceof String value ? value : null;
        var chat = AnthropicMessagesProtocol.toChatRequest(root, model);
        // CompletionRequest carries tool_choice as a plain string; Anthropic's forced-tool object cannot be represented
        if (chat.get("tool_choice") != null && !(chat.get("tool_choice") instanceof String)) chat.remove("tool_choice");
        if (chat.get("max_tokens") != null && chat.get("max_completion_tokens") == null) {
            chat.put("max_completion_tokens", chat.remove("max_tokens"));
        }
        return chat;
    }

    private static Map<String, Object> responsesToChat(Map<String, Object> root) {
        var chat = new LinkedHashMap<String, Object>();
        putIfPresent(chat, "model", root.get("model"));
        var messages = new ArrayList<Object>();
        addSystemMessage(messages, root.get("instructions"));
        addInputItems(messages, root.get("input"));
        chat.put("messages", messages);
        putIfPresent(chat, "temperature", root.get("temperature"));
        putIfPresent(chat, "top_p", root.get("top_p"));
        putIfPresent(chat, "max_completion_tokens", root.get("max_output_tokens"));
        putIfPresent(chat, "parallel_tool_calls", root.get("parallel_tool_calls"));
        if (root.get("stream") instanceof Boolean stream) chat.put("stream", stream);
        var tools = toChatTools(root.get("tools"));
        if (tools != null) chat.put("tools", tools);
        if (root.get("tool_choice") instanceof String choice) chat.put("tool_choice", choice);
        if (root.get("reasoning") instanceof Map<?, ?> reasoning) addReasoningEffort(chat, reasoning.get("effort"));
        return chat;
    }

    // Responses accepts effort levels (e.g. "medium") that CompletionRequest's enum does not know
    private static void addReasoningEffort(Map<String, Object> chat, Object effort) {
        if (!(effort instanceof String value)) return;
        var resolved = ReasoningEffort.fromString(value);
        if (resolved != null) chat.put("reasoning_effort", resolved.name().toLowerCase(Locale.ROOT));
    }

    private static void addSystemMessage(List<Object> messages, Object instructions) {
        var text = textOf(instructions);
        if (!text.isBlank()) messages.add(message("system", text));
    }

    private static void addInputItems(List<Object> messages, Object input) {
        if (input instanceof String text) {
            messages.add(message("user", text));
            return;
        }
        if (!(input instanceof List<?> items)) return;
        for (var item : items) addInputItem(messages, item);
    }

    private static void addInputItem(List<Object> messages, Object value) {
        if (!(value instanceof Map<?, ?> item)) return;
        var type = string(item.get("type"));
        if ("function_call".equals(type)) {
            addToolCall(messages, item);
            return;
        }
        if ("function_call_output".equals(type)) {
            addToolResult(messages, item);
            return;
        }
        if ("message".equals(type) || item.get("role") != null) addMessageItem(messages, item);
    }

    private static void addMessageItem(List<Object> messages, Map<?, ?> item) {
        messages.add(message(chatRole(item), contentValue(item.get("content"))));
    }

    // responses marks developer instructions with a dedicated role that renders as system
    private static String chatRole(Map<?, ?> item) {
        var role = string(item.get("role"));
        if (role.isEmpty()) return "user";
        return "developer".equals(role) ? "system" : role;
    }

    private static Object contentValue(Object content) {
        if (content instanceof String text) return text;
        if (!(content instanceof List<?> parts)) return "";
        var texts = new ArrayList<String>();
        var chatParts = new ArrayList<Object>();
        var hasNonText = false;
        for (var part : parts) {
            if (!(part instanceof Map<?, ?> block)) continue;
            var type = string(block.get("type"));
            if ("input_text".equals(type) || "output_text".equals(type) || "text".equals(type)) {
                var text = string(block.get("text"));
                texts.add(text);
                chatParts.add(textPart(text));
                continue;
            }
            if ("input_image".equals(type)) {
                chatParts.add(imagePart(block.get("image_url")));
                hasNonText = true;
                continue;
            }
            if ("refusal".equals(type)) texts.add(string(block.get("refusal")));
        }
        return hasNonText ? chatParts : String.join("\n", texts);
    }

    private static String textOf(Object value) {
        if (value instanceof String text) return text;
        if (!(value instanceof List<?> parts)) return "";
        var texts = new ArrayList<String>();
        for (var part : parts) {
            if (!(part instanceof Map<?, ?> block)) continue;
            var text = string(block.get("text"));
            if (!text.isEmpty()) texts.add(text);
        }
        return String.join("\n", texts);
    }

    private static void addToolCall(List<Object> messages, Map<?, ?> item) {
        var call = new LinkedHashMap<String, Object>();
        call.put("id", string(item.get("call_id")));
        call.put("type", "function");
        var function = new LinkedHashMap<String, Object>();
        function.put("name", string(item.get("name")));
        function.put("arguments", argumentsJson(item.get("arguments")));
        call.put("function", function);
        assistantWithToolCalls(messages).add(call);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> assistantWithToolCalls(List<Object> messages) {
        if (!messages.isEmpty() && messages.getLast() instanceof Map<?, ?> last && "assistant".equals(last.get("role"))) {
            var calls = (List<Object>) last.get("tool_calls");
            if (calls != null) return calls;
            var created = new ArrayList<Object>();
            ((Map<String, Object>) last).put("tool_calls", created);
            return created;
        }
        var assistant = message("assistant", "");
        var calls = new ArrayList<Object>();
        assistant.put("tool_calls", calls);
        messages.add(assistant);
        return calls;
    }

    private static void addToolResult(List<Object> messages, Map<?, ?> item) {
        var toolMessage = message("tool", textOf(item.get("output")));
        toolMessage.put("tool_call_id", string(item.get("call_id")));
        messages.add(toolMessage);
    }

    private static String argumentsJson(Object arguments) {
        if (arguments instanceof String text) return text;
        return arguments == null ? "{}" : JsonUtil.toJson(arguments);
    }

    private static List<Object> toChatTools(Object value) {
        if (!(value instanceof List<?> tools)) return null;
        var result = new ArrayList<Object>();
        for (var tool : tools) addChatTool(result, tool);
        return result.isEmpty() ? null : result;
    }

    private static void addChatTool(List<Object> result, Object value) {
        if (!(value instanceof Map<?, ?> tool)) return;
        var function = tool.get("function") instanceof Map<?, ?> nested ? nested : tool;
        var name = string(function.get("name"));
        if (name.isEmpty()) return;
        var chatFunction = new LinkedHashMap<String, Object>();
        chatFunction.put("name", name);
        chatFunction.put("description", string(function.get("description")));
        chatFunction.put("parameters", function.get("parameters") instanceof Map<?, ?> parameters ? parameters
                : Map.of("type", "object", "properties", Map.of()));
        if (function.get("strict") instanceof Boolean strict) chatFunction.put("strict", strict);
        var chatTool = new LinkedHashMap<String, Object>();
        chatTool.put("type", "function");
        chatTool.put("function", chatFunction);
        result.add(chatTool);
    }

    private static Map<String, Object> message(String role, Object content) {
        var message = new LinkedHashMap<String, Object>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }

    private static Map<String, Object> textPart(String text) {
        var part = new LinkedHashMap<String, Object>();
        part.put("type", "text");
        part.put("text", text);
        return part;
    }

    private static Map<String, Object> imagePart(Object value) {
        var url = value instanceof Map<?, ?> map ? string(map.get("url")) : string(value);
        var imageUrl = new LinkedHashMap<String, Object>();
        imageUrl.put("url", url);
        var part = new LinkedHashMap<String, Object>();
        part.put("type", "image_url");
        part.put("image_url", imageUrl);
        return part;
    }

    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) target.put(key, value);
    }

    private static String string(Object value) {
        return value instanceof String text ? text : "";
    }

    private static void wrapStringContent(Map<String, Object> root) {
        if (!(root.get("messages") instanceof List<?> messages)) return;
        for (var item : messages) {
            if (!(item instanceof Map<?, ?> message)) continue;
            if (!(message.get("content") instanceof String text)) continue;
            @SuppressWarnings("unchecked")
            var mutable = (Map<String, Object>) message;
            mutable.put("content", List.of(textPart(text)));
        }
    }

    private ReplayRequestCodec() {
    }
}
