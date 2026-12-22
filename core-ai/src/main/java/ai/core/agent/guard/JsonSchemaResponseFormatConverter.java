package ai.core.agent.guard;

import ai.core.api.jsonschema.JsonSchema;
import ai.core.llm.domain.ResponseFormat;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.util.RawValue;

import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public final class JsonSchemaResponseFormatConverter {
    private static final ObjectReader SCHEMA_READER = JsonUtil.OBJECT_MAPPER.readerFor(Map.class)
        .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final RawValue EXPLICIT_NULL = new RawValue("null");

    public static boolean isObjectSchema(String jsonSchema) {
        return jsonSchema != null && jsonSchema.stripLeading().startsWith("{");
    }

    public static ResponseFormat fromJsonSchema(String schema, boolean strict) {
        if (!isObjectSchema(schema)) return null;
        try {
            Map<String, ?> tree = SCHEMA_READER.readValue(schema);
            return fromJsonSchema(preserveNullProperties(tree), strict);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static ResponseFormat fromJsonSchema(Object schema, boolean strict) {
        var format = new ResponseFormat();
        var definition = new ResponseFormat.JsonSchemaDefinition();
        definition.name = schemaName(schema);
        definition.strict = strict;
        definition.schema = schema;
        format.jsonSchema = definition;
        return format;
    }

    private static Object preserveNullProperties(Object value) {
        if (value instanceof List<?> list) return list.stream().map(JsonSchemaResponseFormatConverter::preserveNullProperties).toList();
        if (!(value instanceof Map<?, ?> map)) return value;
        var fields = new LinkedHashMap<String, Object>();
        map.forEach((key, child) -> fields.put((String) key, child == null ? EXPLICIT_NULL : preserveNullProperties(child)));
        return fields;
    }

    private static String schemaName(Object schema) {
        String title = null;
        if (schema instanceof JsonSchema typed) title = typed.title;
        if (schema instanceof Map<?, ?> map && map.get("title") instanceof String name) title = name;
        if (schema instanceof JsonNode node) title = node.path("title").textValue();
        return title == null || title.isBlank() ? "response" : title;
    }

    private JsonSchemaResponseFormatConverter() {
    }
}
