package ai.core.cli.hook;

import ai.core.agent.hook.HookLifecycle;
import ai.core.cli.plugin.PluginManager;

import java.nio.file.Path;

/**
 * CLI hook lifecycle delegating execution and interception to {@link HookLifecycle}.
 *
 * @author Stephen
 */
public class ScriptHookLifecycle extends HookLifecycle {

    public static void fireSessionStopHooks(Path workspace) {
        var rootDir = Path.of(System.getProperty("user.home"), ".core-ai");
        var hookConfig = HookConfig.load(workspace, PluginManager.getInstance(rootDir));
        if (!hookConfig.isEmpty()) {
            new ScriptHookLifecycle(hookConfig, new ScriptHookRunner(workspace)).runSessionStopHooks();
        }
    }

    public ScriptHookLifecycle(HookConfig config, ScriptHookRunner runner) {
        super(config.toCoreConfig(), runner);
    }
}
