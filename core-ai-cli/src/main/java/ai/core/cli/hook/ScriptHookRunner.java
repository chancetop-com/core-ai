package ai.core.cli.hook;

import ai.core.agent.hook.HookRunner;

import java.nio.file.Path;
import java.util.Map;

/**
 * CLI hook subprocess runner delegating to the core cross-platform {@link HookRunner}.
 *
 * @author Stephen
 */
public class ScriptHookRunner extends HookRunner {

    public ScriptHookRunner(Path workspace) {
        super(workspace);
    }

    public String run(String command, Map<String, String> env) {
        var decision = super.run(command, null, env);
        return decision.additionalContext() != null ? decision.additionalContext() : "";
    }
}
