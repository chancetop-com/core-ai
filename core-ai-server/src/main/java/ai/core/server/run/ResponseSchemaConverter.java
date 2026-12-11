package ai.core.server.run;

import ai.core.api.jsonschema.JsonSchema;
import ai.core.llm.domain.ResponseFormat;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;

import java.util.Map;

/**
 * @author stephen
 */
public class ResponseSchemaConverter {
    /** A response schema must be a JSON object; blank / array / scalar means "no structured output", not an error. */
    public static boolean isObjectSchema(String jsonSchemaString) {
        if (jsonSchemaString == null) return false;
        String trimmed = jsonSchemaString.strip();
        return !trimmed.isEmpty() && trimmed.startsWith("{");
    }

    public static ResponseFormat fromJsonSchema(String jsonSchemaString) {
        if (!isObjectSchema(jsonSchemaString)) {
            return null;   // tolerate an empty/array/garbage schema instead of failing the whole LLM run
        }
        // keep the user's schema as a raw JSON tree: the JsonSchema POJO does not model every keyword
        // (union "type", $defs, patternProperties, ...), and a lossy round trip must never decide what
        // the model is asked to produce
        Map<String, Object> schema = JsonUtil.fromJson(new TypeReference<>() { }, jsonSchemaString);
        return fromJsonSchema(schema);
    }

    public static ResponseFormat fromJsonSchema(Object schema) {
        var format = new ResponseFormat();
        var schemaDef = new ResponseFormat.JsonSchemaDefinition();
        schemaDef.name = schemaName(schema);
        schemaDef.strict = Boolean.FALSE;
        schemaDef.schema = schema;
        format.jsonSchema = schemaDef;
        return format;
    }

    private static String schemaName(Object schema) {
        if (schema instanceof JsonSchema jsonSchema) {
            return jsonSchema.title != null ? jsonSchema.title : "response";
        }
        if (schema instanceof Map<?, ?> map && map.get("title") instanceof String title && !title.isBlank()) {
            return title;
        }
        return "response";
    }
}
