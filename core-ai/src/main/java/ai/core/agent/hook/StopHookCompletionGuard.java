package ai.core.agent.hook;

import ai.core.agent.guard.CompletionGuard;
import ai.core.agent.guard.CompletionGuardContext;
import ai.core.agent.guard.GuardVerdict;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Objects;

/**
 * Completion guard that runs declarative Stop hooks when an agent proposes finishing a turn,
 * feeding hook rejection reasons back to the model up to a bounded retry cap.
 *
 * @author Stephen
 */
public class StopHookCompletionGuard implements CompletionGuard {
    public static final int DEFAULT_MAX_STOP_HOOK_RETRIES = 3;

    private static final Logger LOGGER = LoggerFactory.getLogger(StopHookCompletionGuard.class);

    private final HookConfig config;
    private final HookRunner runner;
    private final int maxStopHookRetries;

    public StopHookCompletionGuard(HookConfig config, HookRunner runner) {
        this(config, runner, DEFAULT_MAX_STOP_HOOK_RETRIES);
    }

    public StopHookCompletionGuard(HookConfig config, HookRunner runner, int maxStopHookRetries) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.runner = Objects.requireNonNull(runner, "runner must not be null");
        this.maxStopHookRetries = Math.max(0, maxStopHookRetries);
    }

    @Override
    public boolean requiresBufferedOutput() {
        return false;
    }

    @Override
    public GuardVerdict evaluate(CompletionGuardContext context) {
        var hooks = config.getHooks(HookEvent.STOP);
        if (hooks.isEmpty()) {
            return GuardVerdict.satisfied();
        }
        if (context.agent() != null && context.agent().isCancelled()) {
            return GuardVerdict.satisfied();
        }
        if (context.iterationIndex() > maxStopHookRetries) {
            LOGGER.warn("Stop hook retry limit reached ({}), allowing completion", maxStopHookRetries);
            return GuardVerdict.satisfied();
        }
        if (context.canInject() != null && !context.canInject().getAsBoolean()) {
            return GuardVerdict.satisfied();
        }

        var query = context.taskInput() != null ? context.taskInput() : "";
        var output = context.candidateOutput() != null ? context.candidateOutput() : "";
        var sessionId = context.executionContext() != null ? context.executionContext().getSessionId() : null;

        var payload = new LinkedHashMap<String, Object>();
        payload.put("event", HookEvent.STOP.jsonName());
        payload.put("query", query);
        payload.put("output", output);
        payload.put("iteration", context.iterationIndex());
        if (sessionId != null && !sessionId.isBlank()) {
            payload.put("sessionId", sessionId);
        }
        var stdinJson = JsonUtil.toJson(payload);

        var env = new LinkedHashMap<String, String>();
        env.put("CORE_AI_HOOK_EVENT", HookEvent.STOP.jsonName());
        env.put("CORE_AI_QUERY", query);
        env.put("CORE_AI_RESULT", output);
        if (sessionId != null && !sessionId.isBlank()) {
            env.put("CORE_AI_SESSION_ID", sessionId);
        }

        for (var hook : hooks) {
            var decision = runner.run(hook, stdinJson, env);
            if (decision.isBlocked()) {
                var reason = decision.reason() != null && !decision.reason().isBlank()
                        ? decision.reason() : "blocked by hook";
                LOGGER.info("Stop hook blocked completion (iteration={}/{}): {}", context.iterationIndex(), maxStopHookRetries, reason);
                return GuardVerdict.needsRevision("[STOP_HOOK_BLOCKED] " + reason);
            }
        }
        return GuardVerdict.satisfied();
    }
}
