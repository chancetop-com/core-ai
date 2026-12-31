package ai.core.cli.agent.profile;

import ai.core.agent.profile.AgentProfileKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class FilesystemAgentProfileProviderTest {
    @TempDir
    Path tempDir;

    @Test
    void parsesSessionRoleFields() throws Exception {
        Files.writeString(tempDir.resolve("dispatcher.md"), """
                ---
                name: dispatcher
                description: Dispatch only
                kind: session
                tools: find_sessions, inspect_session, start_session
                disallowedTools:
                  - inspect_session
                maxTurnNumber: 0
                turnTimeoutSeconds: 300
                ---
                You dispatch.
                """);

        var profiles = new FilesystemAgentProfileProvider(tempDir, 50).provide();

        assertEquals(1, profiles.size());
        var profile = profiles.getFirst();
        assertEquals("dispatcher", profile.name());
        assertEquals(AgentProfileKind.SESSION, profile.kind());
        assertTrue(profile.isSession());
        assertEquals(List.of("find_sessions", "inspect_session", "start_session"), profile.tools());
        assertEquals(List.of("inspect_session"), profile.disallowedTools());
        assertEquals(List.of("find_sessions", "start_session"), profile.effectiveTools());
        assertEquals(0, profile.maxTurnNumber());
        assertEquals(300, profile.turnTimeoutSeconds());
        assertEquals("You dispatch.", profile.systemPrompt());
    }

    @Test
    void oldFilesWithoutTheNewFieldsStaySubagentProfiles() throws Exception {
        Files.writeString(tempDir.resolve("explore.md"), """
                ---
                name: explore
                description: Explores the codebase
                tools:
                  - read_file
                ---
                You explore.
                """);

        var profile = new FilesystemAgentProfileProvider(tempDir, 50).provide().getFirst();

        assertEquals(AgentProfileKind.SUBAGENT, profile.kind());
        assertEquals(List.of("read_file"), profile.tools());
        assertNull(profile.turnTimeoutSeconds());
    }
}
