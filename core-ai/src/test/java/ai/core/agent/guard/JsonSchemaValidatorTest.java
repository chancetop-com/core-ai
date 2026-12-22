package ai.core.agent.guard;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class JsonSchemaValidatorTest {
    private static final String SCHEMA = """
        {
          "type":"object","required":["rows"],"additionalProperties":false,
          "properties":{"rows":{"type":"array","minItems":1,"maxItems":4,
            "items":{"$ref":"#/$defs/row"},"uniqueItems":true}},
          "$defs":{"row":{"type":"object","required":["tag","weight"],"additionalProperties":false,
            "properties":{
              "tag":{"type":["string","null"],"enum":["x","y",null]},
              "weight":{"type":"number","minimum":0,"maximum":1},
              "active":{"type":"boolean"},
              "labels":{"type":"array","items":{"$ref":"#/definitions/label"}}
            }}},
          "definitions":{"label":{"type":"string","minLength":2,"maxLength":4,"pattern":"^[a-z]"}}
        }
        """;
    private static final String VALID = """
        {"rows":[{"tag":"x","weight":0.125,"active":true,"labels":["one","two"]},
                 {"tag":null,"weight":1},{"tag":"y","weight":0}]}
        """;
    private final JsonSchemaValidator validator = new JsonSchemaValidator(SCHEMA);

    @Test
    void nestedArraysAndUnionTypesWithLocalReferences() {
        var valid = validator.validate(VALID);
        assertTrue(valid.valid());
        assertEquals(valid.normalizedOutput(), validator.validate(valid.normalizedOutput()).normalizedOutput());
        var invalid = validator.validate("""
            {"rows":[{"tag":42,"active":0,"extra":1},{"tag":"z","weight":1.1,"labels":["1","abcde"]}]}
            """);
        assertFalse(invalid.valid());
        assertTrue(invalid.errors().contains("$.rows[0].weight: required"));
        assertTrue(invalid.errors().stream().anyMatch(error -> error.startsWith("$.rows[0].tag: expected")));
        assertTrue(invalid.errors().stream().anyMatch(error -> error.startsWith("$.rows[0].active: expected")));
        assertTrue(invalid.errors().contains("$.rows[0].extra: not permitted by schema"));
        assertTrue(invalid.errors().contains("$.rows[1].tag: value outside enum"));
        assertTrue(invalid.errors().contains("$.rows[1].weight: above maximum"));
        assertTrue(invalid.errors().contains("$.rows[1].labels[0]: below minLength"));
        assertTrue(invalid.errors().contains("$.rows[1].labels[0]: does not match pattern"));
        assertTrue(invalid.errors().contains("$.rows[1].labels[1]: above maxLength"));
    }

    @Test
    void enforcesExactNumbersIntegerSemanticsAndBothExclusiveBounds() {
        var schema = new JsonSchemaValidator("""
            {"type":"number","exclusiveMinimum":0.1,"exclusiveMaximum":0.3}
            """);
        assertTrue(schema.validate("0.10000000000000000001").valid());
        assertFalse(schema.validate("0.1").valid());
        assertFalse(schema.validate("0.3").valid());
        assertFalse(validator.validate("{\"rows\":[{\"tag\":null,\"weight\":-1}]}").valid());
        var integers = new JsonSchemaValidator("{\"type\":\"integer\",\"enum\":[1]}");
        assertTrue(integers.validate("1.00").valid());
        assertFalse(integers.validate("1.01").valid());
        assertFalse(integers.validate("\"1\"").valid());
    }

    @Test
    void arrayBoundsAndNumericStructuralUniqueness() {
        var schema = new JsonSchemaValidator("""
            {"type":"array","minItems":1,"maxItems":2,"uniqueItems":true}
            """);
        assertFalse(schema.validate("[]").valid());
        assertFalse(schema.validate("[1,2,3]").valid());
        assertTrue(schema.validate("[1,2]").valid());
        assertFalse(schema.validate("[1,1.0]").valid());
        assertFalse(schema.validate("[{\"a\":1,\"b\":[2]},{\"b\":[2.0],\"a\":1}]").valid());
    }

    @Test
    void handlesUnicodeAndDynamicPropertySchemas() {
        var schema = new JsonSchemaValidator("""
            {"type":"object","patternProperties":{"^item":{"type":"integer"}},
             "additionalProperties":{"type":"string","minLength":1,"maxLength":1}}
            """);
        assertTrue(schema.validate("{\"item_0\":7,\"symbol\":\"🌐\"}").valid());
        assertFalse(schema.validate("{\"item_0\":null}").valid());
        assertEquals("$[\"a.b\"]: above maxLength", schema.validate("{\"a.b\":\"xx\"}").errors().getFirst());
    }

    @Test
    void recursiveSchemasAllowFiniteDataAndCannotLoopOrLoadExternalResources() {
        var tree = new JsonSchemaValidator("""
            {"$ref":"#/$defs/a~1b","$defs":{"a/b":{"type":"object","properties":{"child":{"$ref":"#/$defs/a~1b"}}}}}
            """);
        assertTrue(tree.validate("{\"child\":{\"child\":{}}}").valid());
        assertFalse(tree.validate("{\"child\":42}").valid());
        var cyclic = new JsonSchemaValidator("""
            {"$ref":"#/$defs/a","$defs":{"a":{"$ref":"#/$defs/b"},"b":{"$ref":"#/$defs/a"}}}
            """);
        assertTrue(cyclic.validate("{}").errors().getFirst().contains("depth limit"));
        assertFalse(new JsonSchemaValidator("{\"$ref\":\"#\"}").validate("0").valid());
        assertFalse(new JsonSchemaValidator("{\"$ref\":\"#/definitions/missing\"}").validate("0").valid());
        assertFalse(new JsonSchemaValidator("{\"$ref\":\"https://example.invalid/schema\"}").validate("0").valid());
    }

    @Test
    void rejectsInvalidInputsAndMultipleJsonValuesWithoutEchoingData() {
        assertThrows(IllegalArgumentException.class, () -> new JsonSchemaValidator("{"));
        assertThrows(IllegalArgumentException.class, () -> new JsonSchemaValidator("[]"));
        assertFalse(validator.validate(null).valid());
        assertFalse(validator.validate("   ").valid());
        assertFalse(validator.validate(VALID + "{}").valid());
        assertFalse(new JsonSchemaValidator("{}").validate("{\"a\":0,\"a\":1}").valid());
        assertEquals("$: invalid JSON", validator.validate("private text").errors().getFirst());
        assertFalse(new JsonSchemaValidator("{\"pattern\":\"[\"}").validate("\"x\"").valid());
    }

    @Test
    void typicalSchemaWithinP95Budget() {
        for (int i = 0; i < 50; i++) assertTrue(validator.validate(VALID).valid());
        long[] elapsed = new long[200];
        for (int i = 0; i < elapsed.length; i++) {
            long start = System.nanoTime();
            var result = validator.validate(VALID);
            elapsed[i] = System.nanoTime() - start;
            assertTrue(result.valid());
        }
        Arrays.sort(elapsed);
        assertTrue(elapsed[189] <= TimeUnit.MILLISECONDS.toNanos(10), () -> "P95 ns = " + elapsed[189]);
    }
}
