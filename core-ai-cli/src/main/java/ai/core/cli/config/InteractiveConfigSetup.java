package ai.core.cli.config;

import ai.core.cli.auth.AuthConfig;
import ai.core.cli.auth.AuthManager;
import ai.core.cli.auth.LoginCommand;
import ai.core.cli.ui.TerminalUI;
import ai.core.cli.utils.PathUtils;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * @author stephen
 */
public class InteractiveConfigSetup {

    public static void setupIfNeeded(TerminalUI ui) {
        if (isConfigValid(PathUtils.DEFAULT_CONFIG, PathUtils.LLM_PROVIDERS)) return;
        if (hasAuthCredentials()) return;

        // No provider config and not logged in — run the login flow.
        promptLogin(ui, LoginCommand.configuredDefaultServerUrl());
    }

    /** Skips the prompt when nobody can answer it; startup then reports the missing model itself. */
    static void promptLogin(TerminalUI ui, String defaultServerUrl) {
        if (!ui.canPrompt()) return;
        AuthManager.loginInteractive(ui, defaultServerUrl);
    }

    static boolean isConfigValid(Path agentPropertiesFile, Path providerStoreFile) {
        return hasProviderKey(agentPropertiesFile) || hasUsableProfile(providerStoreFile, agentPropertiesFile);
    }

    @SuppressFBWarnings("SACM_STATIC_ARRAY_CREATED_IN_METHOD")
    private static boolean hasProviderKey(Path agentPropertiesFile) {
        if (!Files.exists(agentPropertiesFile)) return false;
        var props = new Properties();
        try (var is = Files.newInputStream(agentPropertiesFile)) {
            props.load(is);
        } catch (IOException e) {
            return false;
        }
        for (String prefix : new String[]{"openrouter", "litellm", "openai", "deepseek", "azure"}) {
            String key = props.getProperty(prefix + ".api.key");
            if (key != null && !key.isBlank()) return true;
        }
        return false;
    }

    /** Direct providers added through {@code /model} or the desktop settings live only in the provider store. */
    private static boolean hasUsableProfile(Path providerStoreFile, Path agentPropertiesFile) {
        return LlmProviderStore.read(providerStoreFile, agentPropertiesFile).profiles.stream()
                .anyMatch(LlmProviderProfile::hasEndpoint);
    }

    private static boolean hasAuthCredentials() {
        var auth = AuthConfig.load();
        return auth != null && auth.apiKey() != null;
    }
}
