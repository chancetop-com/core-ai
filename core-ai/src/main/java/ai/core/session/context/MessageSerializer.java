package ai.core.session.context;

import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JavaType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Serializes and deep-copies structured LLM messages while preserving provider extension fields
 * and multi-part content fidelity across blob externalization.
 *
 * @author xander
 */
public final class MessageSerializer {
    private static final String EXTERNALIZED_CONTENT_PREFIX = "{\"__core_ai_content_v1\":";
    private static final JavaType MESSAGE_LIST_TYPE = JsonUtil.OBJECT_MAPPER.getTypeFactory()
            .constructCollectionType(List.class, Message.class);
    private static final JavaType CONTENT_LIST_TYPE = JsonUtil.OBJECT_MAPPER.getTypeFactory()
            .constructCollectionType(List.class, Content.class);
    private static final JavaType STRING_LIST_TYPE = JsonUtil.OBJECT_MAPPER.getTypeFactory()
            .constructCollectionType(List.class, String.class);

    public static String toJson(Message message) {
        return sanitizeNul(JsonUtil.toJson(message));
    }

    public static Message fromJson(String json) {
        if (json == null || json.isBlank()) return null;
        return JsonUtil.fromJson(Message.class, json);
    }

    public static String toJsonList(List<Message> messages) {
        return sanitizeNul(JsonUtil.toJson(messages == null ? List.of() : messages));
    }

    public static List<Message> fromJsonList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<Message> list = JsonUtil.OBJECT_MAPPER.readValue(json, MESSAGE_LIST_TYPE);
            return list == null ? List.of() : list;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String toStringListJson(List<String> values) {
        return sanitizeNul(JsonUtil.toJson(values == null ? List.of() : values));
    }

    public static List<String> fromStringListJson(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<String> list = JsonUtil.OBJECT_MAPPER.readValue(json, STRING_LIST_TYPE);
            return list == null ? List.of() : list;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static boolean isTextOnly(Message message) {
        if (message == null || message.content == null || message.content.isEmpty()) return true;
        for (var part : message.content) {
            if (part == null || part.type != Content.ContentType.TEXT) return false;
        }
        return true;
    }

    public static int textUtf8ByteLength(Message message) {
        if (message == null || message.content == null || message.content.isEmpty()) return 0;
        int total = 0;
        for (var part : message.content) {
            if (part != null && part.type == Content.ContentType.TEXT && part.text != null) {
                total += part.text.getBytes(StandardCharsets.UTF_8).length;
            }
        }
        return total;
    }

    public static String encodeExternalizedContent(List<Content> content) {
        var json = sanitizeNul(JsonUtil.toJson(content == null ? List.of() : content));
        return EXTERNALIZED_CONTENT_PREFIX + json + "}";
    }

    public static List<Content> decodeExternalizedContent(String raw) {
        if (raw == null) return List.of();
        if (raw.startsWith(EXTERNALIZED_CONTENT_PREFIX) && raw.endsWith("}")) {
            var inner = raw.substring(EXTERNALIZED_CONTENT_PREFIX.length(), raw.length() - 1);
            try {
                List<Content> parsed = JsonUtil.OBJECT_MAPPER.readValue(inner, CONTENT_LIST_TYPE);
                if (parsed != null) return parsed;
            } catch (IOException | RuntimeException ignored) {
                return List.of(Content.of(raw));
            }
        }
        return List.of(Content.of(raw));
    }

    public static Message deepCopy(Message message) {
        if (message == null) return null;
        return fromJson(toJson(message));
    }

    public static String sanitizeNul(String text) {
        if (text == null || text.indexOf('\0') < 0) return text;
        return text.replace("\0", "\\u0000");
    }

    private MessageSerializer() {
    }
}
