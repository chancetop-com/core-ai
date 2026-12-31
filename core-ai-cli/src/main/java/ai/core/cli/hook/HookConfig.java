package ai.core.cli.hook;

import ai.core.agent.hook.HookEntry;
import ai.core.agent.hook.HookEvent;
import ai.core.cli.plugin.PluginManager;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * CLI hook configuration that loads enabled plugin hooks and workspace hooks with priority merge.
 *
 * @author Stephen
 */
public final class HookConfig {

    public static HookConfig load(Path workspace, PluginManager pluginManager) {
        return new HookConfig(CliHookConfigLoader.loadAll(workspace, pluginManager));
    }

    public static HookConfig parse(String json, Path workspace, String pluginName) throws IOException {
        return new HookConfig(CliHookConfigLoader.parseConfig(json, workspace, pluginName));
    }

    private final ai.core.agent.hook.HookConfig delegate;

    private HookConfig(ai.core.agent.hook.HookConfig delegate) {
        this.delegate = delegate;
    }

    public List<HookEntry> getHooks(HookEvent event) {
        return delegate.getHooks(event);
    }

    public boolean hasHooks(HookEvent event) {
        return delegate.hasHooks(event);
    }

    public boolean isEmpty() {
        return delegate.isEmpty();
    }

    public ai.core.agent.hook.HookConfig toCoreConfig() {
        return delegate;
    }
}
