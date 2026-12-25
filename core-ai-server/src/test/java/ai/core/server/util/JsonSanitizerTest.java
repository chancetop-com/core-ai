package ai.core.server.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * @author Stephen
 */
class JsonSanitizerTest {
    @Test
    void jsonKeepsNullAndCleanJsonUntouched() {
        assertNull(JsonSanitizer.json(null));
        assertEquals("{\"a\":\"b\"}", JsonSanitizer.json("{\"a\":\"b\"}"));
    }

    @Test
    void jsonStripsNulFromTreeWithoutCorruptingEscapes() {
        assertEquals("{\"a\":\"xy\"}", JsonSanitizer.json("{\"a\":\"x\\u0000y\"}"));
    }

    @Test
    void textStripsNulCharacters() {
        assertNull(JsonSanitizer.text(null));
        assertEquals("ab", JsonSanitizer.text("a\0b"));
    }
}
