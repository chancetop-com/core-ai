package ai.core.server.event;

import ai.core.server.util.JsonSanitizer;
import ai.core.utils.JsonUtil;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON and timestamp conversion helpers for PostgreSQL event stores.
 *
 * @author stephen
 */
final class EventJsonCodec {
    static String toJson(Object value) {
        if (value == null) return "{}";
        return JsonSanitizer.json(JsonUtil.toJson(value));
    }

    static String toJsonArray(List<String> values) {
        if (values == null) return "[]";
        return JsonSanitizer.json(JsonUtil.toJson(values));
    }

    static Map<String, Object> fromPayloadJson(String json) {
        if (json == null || json.isBlank()) return Map.of();
        return JsonUtil.toMap(json);
    }

    static Map<String, String> fromAttributesJson(String json) {
        if (json == null || json.isBlank()) return Map.of();
        var raw = JsonUtil.toMap(json);
        var result = new LinkedHashMap<String, String>();
        for (var entry : raw.entrySet()) {
            if (entry.getValue() != null) {
                result.put(entry.getKey(), String.valueOf(entry.getValue()));
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    static List<String> fromStringListJson(String json) {
        if (json == null || json.isBlank()) return List.of();
        var raw = JsonUtil.fromJson(List.class, json);
        var result = new ArrayList<String>(raw.size());
        for (var item : raw) {
            if (item != null) result.add(String.valueOf(item));
        }
        return result;
    }

    static Map<String, List<String>> fromFilterJson(String json) {
        if (json == null || json.isBlank()) return Map.of();
        var raw = JsonUtil.toMap(json);
        var result = new LinkedHashMap<String, List<String>>();
        for (var entry : raw.entrySet()) {
            result.put(entry.getKey(), toStringList(entry.getValue()));
        }
        return result;
    }

    private static List<String> toStringList(Object value) {
        if (value == null) return List.of();
        if (value instanceof List<?> list) {
            var items = new ArrayList<String>(list.size());
            for (var item : list) {
                if (item != null) items.add(String.valueOf(item));
            }
            return items;
        }
        return List.of(String.valueOf(value));
    }

    static ZonedDateTime toZdt(Instant instant) {
        return instant == null ? null : ZonedDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant toInstant(ZonedDateTime zdt) {
        return zdt == null ? null : zdt.toInstant();
    }

    private EventJsonCodec() {
    }
}
