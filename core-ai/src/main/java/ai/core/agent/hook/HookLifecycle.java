package ai.core.agent.hook;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.context.CompressionReport;
import ai.core.llm.domain.FunctionCall;
import ai.core.tool.ToolCallResult;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Core agent lifecycle adapter that fires declarative hooks across session, prompt, tool,
 * compression, and run boundaries with deterministic tool interception and input rewriting.
 *
 * @author Stephen
 */
public class HookLifecycle extends AbstractLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(HookLifecycle.class);

    private static String toolName(FunctionCall functionCall) {
        return functionCall != null && functionCall.function != null && functionCall.function.name != null
                ? functionCall.function.name : "";
    }

    private static String sessionIdOf(ExecutionContext context) {
        return context != null ? context.getSessionId() : null;
    }

    private static Object parseJsonOrRaw(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            return Map.of();
        }
        try {
            JsonNode node = JsonUtil.OBJECT_MAPPER.readTree(arguments);
            if (node != null && node.isObject()) {
                return node;
            }
        } catch (IOException ignored) {
            return arguments;
        }
        return arguments;
    }

    private static Map<String, String> envWithEvent(HookEvent event, String sessionId) {
        var env = new LinkedHashMap<String, String>();
        env.put("CORE_AI_HOOK_EVENT", event.jsonName());
        if (sessionId != null && !sessionId.isBlank()) {
            env.put("CORE_AI_SESSION_ID", sessionId);
        }
        return env;
    }

    private static Map<String, Object> payloadWithEvent(HookEvent event, String sessionId) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("event", event.jsonName());
        if (sessionId != null && !sessionId.isBlank()) {
            payload.put("sessionId", sessionId);
        }
        return payload;
    }

    private final HookConfig config;
    private final HookRunner runner;
    private final AtomicBoolean compressionListenerAttached = new AtomicBoolean(false);

    public HookLifecycle(HookConfig config, HookRunner runner) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.runner = Objects.requireNonNull(runner, "runner must not be null");
    }

    @Override
    public boolean inheritInSubagent() {
        return false;
    }

    @Override
    public void afterAgentBuild(Agent agent) {
        if (agent == null || agent.getCompression() == null) {
            return;
        }
        if (!config.hasHooks(HookEvent.PRE_COMPACT) && !config.hasHooks(HookEvent.POST_COMPACT)) {
            return;
        }
        if (!compressionListenerAttached.compareAndSet(false, true)) {
            return;
        }
        agent.getCompression().addListener(this::onCompressionReport);
    }

    public String runSessionStartHooks() {
        var hooks = config.getHooks(HookEvent.SESSION_START);
        if (hooks.isEmpty()) {
            return "";
        }
        var stdinJson = JsonUtil.toJson(payloadWithEvent(HookEvent.SESSION_START, null));
        var env = envWithEvent(HookEvent.SESSION_START, null);
        var sb = new StringBuilder();
        for (var hook : hooks) {
            var decision = runner.run(hook, stdinJson, env);
            if (decision.additionalContext() != null && !decision.additionalContext().isBlank()) {
                sb.append(decision.additionalContext()).append('\n');
            }
        }
        return sb.toString().strip();
    }

    public void runSessionStopHooks() {
        var hooks = config.getHooks(HookEvent.SESSION_STOP);
        if (hooks.isEmpty()) {
            return;
        }
        var stdinJson = JsonUtil.toJson(payloadWithEvent(HookEvent.SESSION_STOP, null));
        var env = envWithEvent(HookEvent.SESSION_STOP, null);
        for (var hook : hooks) {
            runner.run(hook, stdinJson, env);
        }
    }

    @Override
    public void beforeAgentRun(AtomicReference<String> query, ExecutionContext executionContext) {
        var hooks = config.getHooks(HookEvent.USER_PROMPT_SUBMIT);
        if (hooks.isEmpty()) {
            return;
        }
        var currentQuery = query.get() != null ? query.get() : "";
        var sessionId = sessionIdOf(executionContext);
        var payload = payloadWithEvent(HookEvent.USER_PROMPT_SUBMIT, sessionId);
        payload.put("prompt", currentQuery);
        var stdinJson = JsonUtil.toJson(payload);
        var env = envWithEvent(HookEvent.USER_PROMPT_SUBMIT, sessionId);
        env.put("CORE_AI_USER_QUERY", currentQuery);

        var sb = new StringBuilder();
        for (var hook : hooks) {
            var decision = runner.run(hook, stdinJson, env);
            if (decision.isBlocked()) {
                LOGGER.warn("UserPromptSubmit hook blocked prompt (reason={})", decision.reason());
                return;
            }
            if (decision.additionalContext() != null && !decision.additionalContext().isBlank()) {
                sb.append(decision.additionalContext()).append('\n');
            }
        }
        if (!sb.isEmpty()) {
            query.set(currentQuery + "\n\n" + sb.toString().strip());
        }
    }

    @Override
    public ToolCallResult interceptTool(FunctionCall functionCall, ExecutionContext executionContext) {
        if (functionCall == null || functionCall.function == null) {
            return null;
        }
        var hooks = config.getHooks(HookEvent.PRE_TOOL_USE);
        if (hooks.isEmpty()) {
            return null;
        }
        var name = toolName(functionCall);
        var sessionId = sessionIdOf(executionContext);

        for (var hook : hooks) {
            if (!hook.matches(name)) {
                continue;
            }
            var currentArgs = functionCall.function.arguments != null ? functionCall.function.arguments : "";
            var payload = payloadWithEvent(HookEvent.PRE_TOOL_USE, sessionId);
            payload.put("toolName", name);
            if (functionCall.id != null) {
                payload.put("toolCallId", functionCall.id);
            }
            payload.put("toolInput", parseJsonOrRaw(currentArgs));
            var env = envWithEvent(HookEvent.PRE_TOOL_USE, sessionId);
            env.put("CORE_AI_TOOL_NAME", name);
            env.put("CORE_AI_TOOL_ARGUMENTS", currentArgs);

            var decision = runner.run(hook, JsonUtil.toJson(payload), env);
            if (decision.isBlocked()) {
                var reason = decision.reason() != null && !decision.reason().isBlank()
                        ? decision.reason() : "blocked by hook";
                return ToolCallResult.failed("[HOOK_BLOCKED] " + reason).withToolName(name);
            }
            if (decision.updatedInputJson() != null) {
                functionCall.function.arguments = decision.updatedInputJson();
            }
        }
        return null;
    }

    @Override
    public void afterTool(FunctionCall functionCall, ExecutionContext executionContext, ToolCallResult toolResult) {
        var hooks = config.getHooks(HookEvent.POST_TOOL_USE);
        if (hooks.isEmpty()) {
            return;
        }
        var name = toolName(functionCall);
        var args = functionCall != null && functionCall.function != null && functionCall.function.arguments != null
                ? functionCall.function.arguments : "";
        var toolOutput = toolResult != null && toolResult.getResult() != null ? toolResult.getResult() : "";
        var sessionId = sessionIdOf(executionContext);

        var payload = payloadWithEvent(HookEvent.POST_TOOL_USE, sessionId);
        payload.put("toolName", name);
        if (functionCall != null && functionCall.id != null) {
            payload.put("toolCallId", functionCall.id);
        }
        payload.put("toolInput", parseJsonOrRaw(args));
        payload.put("toolOutput", toolOutput);
        payload.put("isError", toolResult != null && toolResult.isFailed());
        var stdinJson = JsonUtil.toJson(payload);

        var env = envWithEvent(HookEvent.POST_TOOL_USE, sessionId);
        env.put("CORE_AI_TOOL_NAME", name);
        env.put("CORE_AI_TOOL_ARGUMENTS", args);
        env.put("CORE_AI_TOOL_OUTPUT", toolOutput);

        for (var hook : hooks) {
            if (!hook.matches(name)) {
                continue;
            }
            var decision = runner.run(hook, stdinJson, env);
            if (toolResult != null && decision.additionalContext() != null && !decision.additionalContext().isBlank()) {
                var current = toolResult.getResult();
                toolResult.withResult((current != null ? current : "") + "\n" + decision.additionalContext());
            }
        }
    }

    @Override
    public void afterAgentRun(String query, AtomicReference<String> result, ExecutionContext executionContext) {
        var hooks = config.getHooks(HookEvent.AFTER_AGENT_RUN);
        if (hooks.isEmpty()) {
            return;
        }
        var queryValue = query != null ? query : "";
        var resultValue = result != null && result.get() != null ? result.get() : "";
        var sessionId = sessionIdOf(executionContext);

        var payload = payloadWithEvent(HookEvent.AFTER_AGENT_RUN, sessionId);
        payload.put("query", queryValue);
        payload.put("result", resultValue);
        var stdinJson = JsonUtil.toJson(payload);

        var env = envWithEvent(HookEvent.AFTER_AGENT_RUN, sessionId);
        env.put("CORE_AI_QUERY", queryValue);
        env.put("CORE_AI_RESULT", resultValue);

        for (var hook : hooks) {
            runner.run(hook, stdinJson, env);
        }
    }

    private void onCompressionReport(CompressionReport report) {
        if (report == null) {
            return;
        }
        HookEvent event;
        if (report.phase() == CompressionReport.Phase.STARTED) {
            event = HookEvent.PRE_COMPACT;
        } else if (report.phase() == CompressionReport.Phase.COMPLETED) {
            event = HookEvent.POST_COMPACT;
        } else {
            return;
        }
        var hooks = config.getHooks(event);
        if (hooks.isEmpty()) {
            return;
        }
        var payload = payloadWithEvent(event, null);
        payload.put("beforeCount", report.beforeCount());
        payload.put("afterCount", report.afterCount());
        payload.put("contextTokens", report.contextTokens());
        payload.put("afterContextTokens", report.afterContextTokens());
        payload.put("maxContextTokens", report.maxContextTokens());
        var stdinJson = JsonUtil.toJson(payload);

        var env = envWithEvent(event, null);
        env.put("CORE_AI_COMPACT_BEFORE_COUNT", String.valueOf(report.beforeCount()));
        env.put("CORE_AI_COMPACT_AFTER_COUNT", String.valueOf(report.afterCount()));
        env.put("CORE_AI_COMPACT_CONTEXT_TOKENS", String.valueOf(report.contextTokens()));
        env.put("CORE_AI_COMPACT_AFTER_CONTEXT_TOKENS", String.valueOf(report.afterContextTokens()));

        for (var hook : hooks) {
            runner.run(hook, stdinJson, env);
        }
    }
}
