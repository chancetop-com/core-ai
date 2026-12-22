package ai.core.agent.guard;

import ai.core.api.jsonschema.JsonSchema;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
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
    void numericBoundsAndExplicitNullsSurviveDirectAndMappedRequests() throws IOException {
        var schema = """
            {"title":"precise","type":"object","properties":{"n":{"type":"number","minimum":0.10000000000000000001,
             "maximum":12.34567890123456789,"enum":[0.10000000000000000001,12.34567890123456789,9007199254740993]}},
             "enum":[{"n":null}],"default":null}
            """;
        var reader = JsonUtil.OBJECT_MAPPER.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        var expected = reader.readTree(schema);
        for (var strict : List.of(Boolean.TRUE, Boolean.FALSE)) {
            var format = JsonSchemaResponseFormatConverter.fromJsonSchema(schema, strict);
            assertEquals(strict, format.jsonSchema.strict);
            assertEquals(expected, reader.readTree(JsonUtil.toJson(format.jsonSchema.schema)));
            var body = reader.readTree(JsonUtil.toJson(JsonUtil.toMap(format)));
            assertEquals(expected, body.at("/json_schema/schema"));
        }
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
