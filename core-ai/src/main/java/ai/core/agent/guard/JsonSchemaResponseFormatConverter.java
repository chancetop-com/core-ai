package ai.core.agent.guard;

import ai.core.api.jsonschema.JsonSchema;
import ai.core.llm.domain.ResponseFormat;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/**
 * @author Lim Chen
 */
public final class JsonSchemaResponseFormatConverter {
    public static boolean isObjectSchema(String jsonSchema) {
        return jsonSchema != null && jsonSchema.stripLeading().startsWith("{");
    }

    public static ResponseFormat fromJsonSchema(String schema, boolean strict) {
        if (!isObjectSchema(schema)) return null;
        Map<String, ?> tree = JsonUtil.fromJson(new TypeReference<>() { }, schema);
        return fromJsonSchema(tree, strict);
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
