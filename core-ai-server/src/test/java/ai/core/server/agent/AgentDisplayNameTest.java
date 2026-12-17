package ai.core.server.agent;

import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AgentDisplayNameTest {
    @Test
    void trimsAndKeepsBlankAsNull() {
        assertNull(AgentDisplayName.normalizeAndValidate(null));
        assertNull(AgentDisplayName.normalizeAndValidate(""));
        assertNull(AgentDisplayName.normalizeAndValidate("   "));
        assertEquals("智能顾问", AgentDisplayName.normalizeAndValidate("  智能顾问  "));
        assertEquals("SEO Expert 🚀", AgentDisplayName.normalizeAndValidate(" SEO Expert 🚀 "));
    }

    @Test
    void rejectsControlCharacters() {
        for (var raw : List.of("line\nbreak", "tab\tname", "null\u0000char", "del\u007Fchar")) {
            var error = assertThrows(BadRequestException.class, () -> AgentDisplayName.normalizeAndValidate(raw));
            assertEquals("INVALID_DISPLAY_NAME", error.errorCode());
        }
    }

    @Test
    void acceptsUpTo128CodePointsAndRejectsLonger() {
        assertEquals(128, AgentDisplayName.normalizeAndValidate("a".repeat(128)).length());
        assertEquals(128, AgentDisplayName.normalizeAndValidate("😀".repeat(128)).codePointCount(0, 256));
        var error = assertThrows(BadRequestException.class,
            () -> AgentDisplayName.normalizeAndValidate("a".repeat(129)));
        assertEquals("INVALID_DISPLAY_NAME", error.errorCode());
    }
}
