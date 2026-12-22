package ai.core.agent.guard;

import ai.core.api.jsonschema.JsonSchema;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class JsonSchemaResponseFormatConverterTest {
    @Test
    void rawSchemaAndStrictnessReachProvider() {
        String schema = """
            {"title":"example","type":"object","$defs":{"tag":{"type":["string","null"]}},
             "patternProperties":{"^tag_":{"$ref":"#/$defs/tag"}},"additionalProperties":false}
            """;
        var format = JsonSchemaResponseFormatConverter.fromJsonSchema(schema, true);
        assertEquals("json_schema", format.type);
        assertEquals("example", format.jsonSchema.name);
        assertTrue(format.jsonSchema.strict);
        assertInstanceOf(Map.class, format.jsonSchema.schema);
        var payload = JsonUtil.fromJson(JsonNode.class, JsonUtil.toJson(format));
        assertEquals(JsonUtil.fromJson(JsonNode.class, schema), payload.at("/json_schema/schema"));
        assertFalse(JsonSchemaResponseFormatConverter.fromJsonSchema(schema, false).jsonSchema.strict);
    }

    @Test
    void recognizesObjectSchemasAndPreservesTypedInputs() {
        assertNull(JsonSchemaResponseFormatConverter.fromJsonSchema(null, false));
        assertNull(JsonSchemaResponseFormatConverter.fromJsonSchema("   ", true));
        assertNull(JsonSchemaResponseFormatConverter.fromJsonSchema("[]", true));
        assertTrue(JsonSchemaResponseFormatConverter.isObjectSchema("  {}"));
        var typed = new JsonSchema();
        typed.title = "typed";
        var format = JsonSchemaResponseFormatConverter.fromJsonSchema(typed, true);
        assertSame(typed, format.jsonSchema.schema);
        assertEquals("typed", format.jsonSchema.name);
        assertEquals("response", JsonSchemaResponseFormatConverter.fromJsonSchema("{}", false).jsonSchema.name);
    }
}
