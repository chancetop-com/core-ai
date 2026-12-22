package ai.core.agent.guard;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class JsonPathEscalationMatcherTest {
    @Test
    void supportsNestedTypedConditionsAndAnyMatch() {
        var matcher = new JsonPathEscalationMatcher(List.of("$.action==review", "$.confidence >= 0.8", "$.details.flag==true"));
        assertTrue(matcher.matches("{\"action\":\"review\"}"));
        assertTrue(matcher.matches("{\"confidence\":0.8}"));
        assertTrue(matcher.matches("{\"details\":{\"flag\":true}}"));
        assertFalse(matcher.matches("{\"confidence\":0.79999999999999999,\"details\":{\"flag\":\"true\"}}"));
        assertFalse(matcher.matches("{\"confidence\":\"1\"}"));
        assertFalse(new JsonPathEscalationMatcher(List.of("$.a!=null")).matches("{}"));
        assertTrue(new JsonPathEscalationMatcher(List.of("$.a==null")).matches("{\"a\":null}"));
        assertTrue(new JsonPathEscalationMatcher(List.of("$.a==\"some value\"")).matches("{\"a\":\"some value\"}"));
    }

    @Test
    void invalidProgramsAreRejectedAndUnparseableCandidatesEscalate() {
        for (var invalid : List.of("$.x", "$.x=1", "$.*==abc", "$.x[0]==true", "$.a>abc", "$.b==1 || true", "$..a==true")) {
            assertThrows(IllegalArgumentException.class, () -> new JsonPathEscalationMatcher(List.of(invalid)));
        }
        assertTrue(new JsonPathEscalationMatcher(List.of("$.flag==true")).matches("non-json"));
        assertFalse(new JsonPathEscalationMatcher(List.of()).matches("non-json"));
    }
}
