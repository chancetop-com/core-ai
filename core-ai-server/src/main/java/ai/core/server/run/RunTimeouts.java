package ai.core.server.run;

import ai.core.server.domain.AgentDefinition;

/**
 * Execution budget of one agent run: the published snapshot wins over the editable definition, and a
 * definition without its own timeout falls back to the platform default.
 *
 * @author xander
 */
public final class RunTimeouts {
    public static final int DEFAULT_TIMEOUT_SECONDS = 600;

    public static int seconds(AgentDefinition definition) {
        var config = definition.publishedConfig;
        if (config != null && config.timeoutSeconds != null) return config.timeoutSeconds;
        return definition.timeoutSeconds != null ? definition.timeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
    }

    private RunTimeouts() {
    }
}
