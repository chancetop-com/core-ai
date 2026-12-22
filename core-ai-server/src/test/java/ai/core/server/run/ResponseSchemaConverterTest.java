package ai.core.server.run;

import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The response schema is the user's contract with the model: it must reach the provider exactly as
 * defined. Parsing it into the {@code JsonSchema} POJO used to drop JSON-Schema keywords the POJO
 * does not model (union "type", $defs, ...) and even corrupted the document when an enum field met
 * a "type": ["string","null"] array.
 *
 * @author stephen
 */
class ResponseSchemaConverterTest {
    private static final String CREATOR_SCORER_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "creator_id": {"type": "string"},
                "evidence_fingerprint": {"type": "string"},
                "local_market_fit": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "item_id": {"type": "string", "enum": ["L1", "L2", "L3", "L4"]},
                      "state": {"type": "string", "enum": ["Pass", "Partial", "Fail", "Unknown"]},
                      "evidence_type": {"type": ["string", "null"], "enum": ["Measured", "Calculated", "Estimated", "Proxy", null]},
                      "confidence": {"type": "number", "minimum": 0, "maximum": 1},
                      "support_refs": {"type": "array", "items": {"type": "string"}},
                      "rationale": {"type": "string", "minLength": 1, "maxLength": 240}
                    },
                    "required": ["item_id", "state", "evidence_type", "confidence", "support_refs", "rationale"],
                    "additionalProperties": false
                  },
                  "minItems": 4,
                  "maxItems": 4
                },
                "campaign_content_fit": {"type": "array", "items": {"type": "object"}},
                "activation_fit": {"type": "array", "items": {"type": "object"}},
                "recommendation_reason": {"type": "string"}
              },
              "required": ["creator_id", "evidence_fingerprint", "local_market_fit", "campaign_content_fit", "activation_fit", "recommendation_reason"],
              "additionalProperties": false
            }
            """;

    @Test
    void delegatesBothStrictOverloadsAndRetainsLegacyDefaults() {
        assertEquals(Boolean.FALSE, ResponseSchemaConverter.fromJsonSchema("{}").jsonSchema.strict);
        assertTrue(ResponseSchemaConverter.fromJsonSchema("{}", true).jsonSchema.strict);
        var object = Map.of("title", "example");
        assertEquals(Boolean.FALSE, ResponseSchemaConverter.fromJsonSchema(object).jsonSchema.strict);
        var strict = ResponseSchemaConverter.fromJsonSchema(object, true);
        assertEquals("example", strict.jsonSchema.name);
        assertTrue(strict.jsonSchema.strict);
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsEveryTopLevelPropertyAndUnionType() {
        var format = ResponseSchemaConverter.fromJsonSchema(CREATOR_SCORER_SCHEMA);
        var schema = assertInstanceOf(Map.class, format.jsonSchema.schema);
        var properties = (Map<String, Object>) schema.get("properties");

        assertEquals(Set.of("creator_id", "evidence_fingerprint", "local_market_fit",
                "campaign_content_fit", "activation_fit", "recommendation_reason"), properties.keySet());
        assertEquals(List.of("creator_id", "evidence_fingerprint", "local_market_fit",
                "campaign_content_fit", "activation_fit", "recommendation_reason"), schema.get("required"));

        var evidenceType = (Map<String, Object>) nested(properties, "local_market_fit", "items", "properties", "evidence_type");
        assertEquals(List.of("string", "null"), evidenceType.get("type"));
        assertEquals(Arrays.asList("Measured", "Calculated", "Estimated", "Proxy", null), evidenceType.get("enum"));
    }

    @Test
    void serializedRequestCarriesTheSchemaUnchanged() {
        var format = ResponseSchemaConverter.fromJsonSchema(CREATOR_SCORER_SCHEMA);
        var serialized = JsonUtil.toJson(format);

        assertTrue(serialized.contains("\"campaign_content_fit\""), serialized);
        assertTrue(serialized.contains("\"activation_fit\""), serialized);
        assertTrue(serialized.contains("\"recommendation_reason\""), serialized);
        assertTrue(serialized.contains("\"type\":[\"string\",\"null\"]"), serialized);
    }

    @Test
    void schemaNameFallsBackToResponseWithoutTitle() {
        var format = ResponseSchemaConverter.fromJsonSchema(CREATOR_SCORER_SCHEMA);

        assertEquals("response", format.jsonSchema.name);
    }

    @Test
    void nonObjectSchemaMeansNoStructuredOutput() {
        assertNull(ResponseSchemaConverter.fromJsonSchema("[]"));
        assertNull(ResponseSchemaConverter.fromJsonSchema(""));
        assertNull(ResponseSchemaConverter.fromJsonSchema(null));
    }

    private Object nested(Map<String, Object> root, String... path) {
        Object current = root;
        for (var key : path) {
            current = ((Map<?, ?>) current).get(key);
        }
        return current;
    }
}
