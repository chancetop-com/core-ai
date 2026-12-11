package ai.core.jsonschema;

import ai.core.api.jsonschema.JsonSchema;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A JSON-Schema union type ("type": ["string","null"]) is not representable by the single-valued
 * {@link JsonSchema.PropertyType}. Parsing it must still consume the array: the enum deserializer
 * used to return without advancing the parser, which desynchronized the enclosing bean and silently
 * dropped or moved every following field of the document.
 *
 * @author stephen
 */
class JsonSchemaUnionTypeTest {
    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "creator_id": {"type": "string"},
                "local_market_fit": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "item_id": {"type": "string", "enum": ["L1", "L2", "L3", "L4"]},
                      "evidence_type": {"type": ["string", "null"], "enum": ["Measured", "Calculated", "Estimated", "Proxy", null]},
                      "confidence": {"type": "number", "minimum": 0, "maximum": 1}
                    },
                    "required": ["item_id", "evidence_type", "confidence"]
                  }
                },
                "campaign_content_fit": {"type": "array", "items": {"type": "object"}},
                "activation_fit": {"type": "array", "items": {"type": "object"}},
                "recommendation_reason": {"type": "string"}
              },
              "required": ["creator_id", "local_market_fit", "campaign_content_fit", "activation_fit", "recommendation_reason"]
            }
            """;

    @Test
    void unionTypeDoesNotCorruptTheRestOfTheDocument() {
        var schema = JsonUtil.fromJson(JsonSchema.class, SCHEMA);

        assertNotNull(schema.properties);
        assertEquals(Set.of("creator_id", "local_market_fit", "campaign_content_fit", "activation_fit", "recommendation_reason"),
                schema.properties.keySet());
        assertEquals(List.of("creator_id", "local_market_fit", "campaign_content_fit", "activation_fit", "recommendation_reason"),
                schema.required);

        var item = schema.properties.get("local_market_fit").items;
        assertNotNull(item);
        assertEquals(Set.of("item_id", "evidence_type", "confidence"), item.properties.keySet());
        assertEquals(JsonSchema.PropertyType.ARRAY, schema.properties.get("local_market_fit").type);
        // the POJO cannot express a union, so the type is dropped; the enum values survive
        assertNull(item.properties.get("evidence_type").type);
        assertEquals(Arrays.asList("Measured", "Calculated", "Estimated", "Proxy", null), item.properties.get("evidence_type").enums);
    }
}
