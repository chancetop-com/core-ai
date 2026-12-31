package ai.core.agent.profile;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class AgentProfileTest {
    @Test
    void effectiveToolsRemovesDisallowedNamesCaseInsensitively() {
        var profile = new AgentProfile()
                .tools(List.of("find_sessions", "inspect_session", "start_session"))
                .disallowedTools(List.of("INSPECT_SESSION"));

        assertEquals(List.of("find_sessions", "start_session"), profile.effectiveTools());
    }

    @Test
    void aMissingAllowlistStaysNullSoSubagentsStillInheritAllTools() {
        var profile = new AgentProfile().disallowedTools(List.of("shell"));

        assertNull(profile.effectiveTools());
    }

    @Test
    void kindDefaultsToSubagentAndParsesSession() {
        assertEquals(AgentProfileKind.SUBAGENT, new AgentProfile().kind());
        assertEquals(AgentProfileKind.SUBAGENT, AgentProfileKind.from(null));
        assertEquals(AgentProfileKind.SUBAGENT, AgentProfileKind.from("subagent"));
        assertEquals(AgentProfileKind.SESSION, AgentProfileKind.from("session"));
        assertTrue(new AgentProfile().kind(AgentProfileKind.SESSION).isSession());
    }
}
