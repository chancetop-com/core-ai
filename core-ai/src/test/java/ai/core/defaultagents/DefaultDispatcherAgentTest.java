package ai.core.defaultagents;

import ai.core.agent.profile.AgentProfileKind;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class DefaultDispatcherAgentTest {
    @Test
    void dispatcherIsASessionRoleWithTheDispatchAllowlistAndNoTurnCap() {
        var profile = DefaultDispatcherAgent.profile();

        assertEquals("dispatcher", profile.name());
        assertEquals(AgentProfileKind.SESSION, profile.kind());
        assertTrue(profile.isSession());
        assertEquals(Set.of("find_sessions", "inspect_session", "start_session", "send_session_message",
                        "watch_session", "list_session_watches", "cancel_session_watch", "scheduled_task"),
                new HashSet<>(profile.tools()));
        assertEquals(0, profile.maxTurnNumber());
        assertEquals(300, profile.turnTimeoutSeconds());
        assertTrue(profile.systemPrompt() != null && !profile.systemPrompt().isBlank());
    }
}
