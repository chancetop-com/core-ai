package ai.core.cli.auth;

import ai.core.cli.ui.TerminalUI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The login prompt has no built-in server: the default comes from {@code core.server.url} or the user
 * has to enter a URL.
 *
 * @author stephen
 */
class LoginServerUrlTest {
    private static final String PROMPT = "  Server URL: ";

    @TempDir
    Path tempDir;

    @Test
    void asksAgainUntilUrlIsEnteredWhenThereIsNoDefault() {
        var ui = mock(TerminalUI.class);
        when(ui.readRawLine(PROMPT)).thenReturn("", "  ", " https://core-ai.example.com/ ");

        assertEquals("https://core-ai.example.com", AuthManager.readServerUrl(ui, null));

        verify(ui, times(3)).readRawLine(PROMPT);
        verify(ui, times(2)).printStreamingChunk(contains("Enter the URL of your server"));
    }

    @Test
    void cancellingThePromptCancelsTheLogin() {
        var ui = mock(TerminalUI.class);
        when(ui.readRawLine(PROMPT)).thenReturn("", (String) null);

        assertNull(AuthManager.loginInteractive(ui, null));

        verify(ui, times(2)).readRawLine(PROMPT);
    }

    @Test
    void emptyInputAcceptsTheConfiguredDefault() {
        var ui = mock(TerminalUI.class);
        when(ui.readRawLine("  Server URL [https://core-ai.example.com/]: ")).thenReturn("");

        assertEquals("https://core-ai.example.com", AuthManager.readServerUrl(ui, "https://core-ai.example.com/"));
    }

    @Test
    void defaultComesFromCoreServerUrl() throws IOException {
        var configFile = tempDir.resolve("agent.properties");
        assertNull(LoginCommand.configuredDefaultServerUrl(configFile));

        Files.writeString(configFile, "core.server.url=\n");
        assertNull(LoginCommand.configuredDefaultServerUrl(configFile));

        Files.writeString(configFile, "core.server.url=https://core-ai.example.com\n");
        assertEquals("https://core-ai.example.com", LoginCommand.configuredDefaultServerUrl(configFile));
    }
}
