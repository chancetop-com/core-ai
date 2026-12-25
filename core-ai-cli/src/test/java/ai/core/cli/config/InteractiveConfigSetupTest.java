package ai.core.cli.config;

import ai.core.cli.ui.TerminalUI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class InteractiveConfigSetupTest {
    @TempDir
    Path tempDir;

    private boolean isConfigValid() {
        return InteractiveConfigSetup.isConfigValid(agentProperties(), providerStore());
    }

    private Path agentProperties() {
        return tempDir.resolve("agent.properties");
    }

    private Path providerStore() {
        return tempDir.resolve("llm-providers.json");
    }

    @Test
    void nothingConfiguredIsNotValid() {
        assertFalse(isConfigValid());
    }

    @Test
    void providerKeyInAgentPropertiesIsValid() throws IOException {
        Files.writeString(agentProperties(), "openai.api.key=k\n");

        assertTrue(isConfigValid());
    }

    @Test
    void profileSavedOnlyInTheProviderStoreIsValid() {
        var profile = LlmProviderProfile.preset("deepseek");
        profile.apiKey = "k";
        LlmProviderStore.load(providerStore(), agentProperties()).saveProfile(profile);

        assertTrue(isConfigValid());
    }

    @Test
    void profileWithoutApiKeyIsValidBecauseLocalServersNeedNone() throws IOException {
        Files.writeString(providerStore(), """
                {"version": 2, "profiles": [{"id": "local", "baseUrl": "http://localhost:11434/v1"}]}
                """);

        assertTrue(isConfigValid());
    }

    @Test
    void storeWithoutUsableProfileIsNotValid() throws IOException {
        Files.writeString(providerStore(), """
                {"version": 2, "default": "server", "profiles": [{"id": "broken", "baseUrl": " ", "apiKey": "k"}]}
                """);
        assertFalse(isConfigValid());

        Files.writeString(providerStore(), "not json");
        assertFalse(isConfigValid());
    }

    @Test
    void loginPromptIsSkippedWithoutAnInteractiveTerminal() {
        var ui = mock(TerminalUI.class);
        when(ui.canPrompt()).thenReturn(Boolean.FALSE);

        InteractiveConfigSetup.promptLogin(ui, null);

        verify(ui, never()).readRawLine(any());
        verify(ui, never()).printStreamingChunk(anyString());
    }

    @Test
    void loginPromptIsShownInAnInteractiveTerminal() {
        var ui = mock(TerminalUI.class);
        when(ui.canPrompt()).thenReturn(Boolean.TRUE);

        InteractiveConfigSetup.promptLogin(ui, "https://core-ai.example.com");

        verify(ui).readRawLine("  Server URL [https://core-ai.example.com]: ");
    }
}
