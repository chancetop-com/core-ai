package ai.core.session;

import ai.core.agent.Agent;
import ai.core.agent.CancellationToken;
import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.api.server.session.AgentEvent;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.BatchToolStartEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolApprovalResolvedEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.llm.domain.FunctionCall;
import ai.core.session.permission.PermissionMode;
import ai.core.session.permission.PermissionModePolicy;
import ai.core.session.permission.PermissionRule;
import ai.core.tool.DiffGenerator;
import ai.core.tool.ToolCallResult;
import ai.core.tool.tools.EditFileTool;
import ai.core.tool.tools.TaskTool;
import ai.core.tool.tools.WriteFileTool;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Lifecycle management for server-side tool call permissions.
 *
 * @author stephen
 */
public class ServerPermissionLifecycle extends AbstractLifecycle {
    private static final Set<String> DIFF_TOOLS = Set.of(EditFileTool.TOOL_NAME, WriteFileTool.TOOL_NAME);
    private static final long APPROVAL_TIMEOUT_MINUTES = 5;
    private static final int LARGE_ARGUMENTS_SIZE = 200_000; // skip the preview diff for arguments >200KB

    /** Where a tool of this agent comes from, by the name the model calls it. */
    public static Function<String, String> toolTypesOf(Agent agent) {
        return toolName -> {
            var tools = agent.getLatestToolCalls();
            for (var tool : tools) {
                if (tool.getName().equalsIgnoreCase(toolName)) return tool.getSourceType();
            }
            for (var tool : tools) {
                if (tool.getName().endsWith(toolName)) return tool.getSourceType();
            }
            return "builtin";
        };
    }

    private final Logger logger = LoggerFactory.getLogger(ServerPermissionLifecycle.class);
    private final String sessionId;
    private final Consumer<AgentEvent> dispatcher;
    private final PermissionGate permissionGate;
    private final ToolPermissionStore permissionStore;
    private final Set<String> sessionAllowedTools = ConcurrentHashMap.newKeySet();
    private final Function<String, String> toolTypeResolver;
    private volatile PermissionMode permissionMode;
    private volatile Consumer<String> sessionAllowListener;

    public ServerPermissionLifecycle(String sessionId, Consumer<AgentEvent> dispatcher, PermissionGate permissionGate, boolean autoApproveAll, ToolPermissionStore permissionStore, Function<String, String> toolTypeResolver) {
        this.sessionId = sessionId;
        this.dispatcher = dispatcher;
        this.permissionGate = permissionGate;
        this.permissionMode = autoApproveAll ? PermissionMode.BYPASS : PermissionMode.DEFAULT;
        this.permissionStore = permissionStore;
        this.toolTypeResolver = toolTypeResolver;
    }

    public PermissionMode permissionMode() {
        return permissionMode;
    }

    public void setPermissionMode(PermissionMode mode) {
        this.permissionMode = mode == null ? PermissionMode.DEFAULT : mode;
    }

    public void allowToolsForSession(Collection<String> toolNames) {
        if (toolNames != null) sessionAllowedTools.addAll(toolNames);
    }

    public void onSessionAllow(Consumer<String> listener) {
        this.sessionAllowListener = listener;
    }

    @Override
    public void beforeBatch(String group, List<FunctionCall> tools, ExecutionContext context) {
        var toolInfos = tools.stream()
                .map(tc -> new BatchToolStartEvent.ToolInfo(tc.id, tc.function.name, tc.function.arguments))
                .toList();
        var taskId = resolveBatchTaskId(tools, context);
        dispatcher.accept(new BatchToolStartEvent(sessionId, group, toolInfos, taskId));
    }

    private String resolveBatchTaskId(List<FunctionCall> tools, ExecutionContext context) {
        if (!tools.isEmpty()) {
            var firstArgs = parseArguments(tools.getFirst().function.arguments);
            var taskId = (String) firstArgs.get("task_id");
            if (taskId != null) return taskId;
        }
        return context.getTaskId();
    }

    @Override
    public ToolCallResult interceptTool(FunctionCall functionCall, ExecutionContext executionContext) {
        if (functionCall == null || functionCall.function == null) return null;
        var mode = effectiveMode(executionContext);
        if (!mode.isReadOnly()) return null;
        var toolName = functionCall.function.name;
        var argMap = parseArguments(functionCall.function.arguments);
        if (PermissionModePolicy.isAllowedInReadOnlyMode(toolName, argMap, executionContext)) return null;
        return ToolCallResult.failed(PermissionModePolicy.blockedMessage(mode, toolName)).withToolName(toolName);
    }

    @Override
    public void beforeTool(FunctionCall functionCall, ExecutionContext executionContext) {
        logger.debug("beforeTool: tool={}, callId={}", functionCall.function.name, functionCall.id);
        toolStarted(functionCall, executionContext);
        var argMap = parseArguments(functionCall.function.arguments);
        try {
            authorize(functionCall, argMap, executionContext);
        } catch (ToolCallDeniedException e) {
            dispatchResultEvent(functionCall, executionContext, argMap, ToolCallResult.failed(e.getMessage()));
            throw e;
        }
    }

    /** Announces a call without checking it, for an agent that asks separately and only where its own rules need it. */
    public void toolStarted(FunctionCall functionCall, ExecutionContext executionContext) {
        var arguments = functionCall.function.arguments;
        boolean largeArgs = arguments != null && arguments.length() > LARGE_ARGUMENTS_SIZE;
        dispatchStartEvent(functionCall.id, functionCall.function.name, arguments, parseArguments(arguments), executionContext, largeArgs);
    }

    /**
     * Decides about a call another agent asks permission for. Unlike in {@link #beforeTool}, a refusal concerns this
     * call only: the turn goes on, and the other agent decides what to do without it and reports how the call ended.
     *
     * @param alwaysAsk the call needs the user's own look, so saved rules do not answer for them
     */
    public boolean permitted(FunctionCall functionCall, ExecutionContext executionContext, boolean alwaysAsk) {
        var toolName = functionCall.function.name;
        var argMap = parseArguments(functionCall.function.arguments);
        var mode = effectiveMode(executionContext);
        if (mode.isReadOnly() && !PermissionModePolicy.isAllowedInReadOnlyMode(toolName, argMap, executionContext)) {
            return false;
        }
        try {
            if ((mode == PermissionMode.BYPASS || !alwaysAsk) && shouldSkipApproval(toolName, argMap, executionContext)) return true;
            settle(functionCall, argMap, requestApproval(functionCall, argMap, executionContext, true));
            return true;
        } catch (ToolCallDeniedException e) {
            return false;
        }
    }

    /**
     * Asks whatever the rules and the approval policy say, and leaves it to the caller what the answer means.
     *
     * @return the answer; {@link ApprovalDecision#DENY} when nobody gave one in time
     */
    public ApprovalDecision ask(FunctionCall functionCall, ExecutionContext executionContext) {
        try {
            var decision = requestApproval(functionCall, parseArguments(functionCall.function.arguments), executionContext, true);
            return decision == null ? ApprovalDecision.DENY : decision;
        } catch (ToolCallDeniedException e) {
            return ApprovalDecision.DENY;
        }
    }

    private void authorize(FunctionCall functionCall, Map<String, Object> argMap, ExecutionContext executionContext) {
        if (shouldSkipApproval(functionCall.function.name, argMap, executionContext)) return;
        settle(functionCall, argMap, requestApproval(functionCall, argMap, executionContext, executionContext.isSubagent()));
    }

    private void settle(FunctionCall functionCall, Map<String, Object> argMap, ApprovalDecision decision) {
        var toolName = functionCall.function.name;
        logger.debug("approval received: tool={}, callId={}, decision={}", toolName, functionCall.id, decision);
        if (decision == null) throw ToolCallDeniedException.unanswered(toolName, APPROVAL_TIMEOUT_MINUTES);
        applyDecision(decision, toolName, PermissionRule.buildPattern(toolName, argMap));
    }

    /**
     * @param outlivesRefusal whether the asking agent goes on without the call; otherwise a refusal ends its turn
     * @return null when nobody answered in time
     */
    private ApprovalDecision requestApproval(FunctionCall functionCall, Map<String, Object> argMap,
                                             ExecutionContext executionContext, boolean outlivesRefusal) {
        var toolName = functionCall.function.name;
        var request = ToolApprovalRequestEvent.of(sessionId, functionCall.id, toolName, functionCall.function.arguments,
                PermissionRule.buildPattern(toolName, argMap));
        request.approvalId = UUID.randomUUID().toString();
        request.taskId = executionContext.getTaskId();
        request.taskName = executionContext.getTaskName();
        if (!permissionGate.prepare(request.callId, request.approvalId)) throw ToolCallDeniedException.cancelled(toolName);
        logger.debug("dispatching approval request: tool={}, callId={}, taskId={}", toolName, request.callId, request.taskId);
        try {
            dispatcher.accept(request);
        } catch (RuntimeException e) {
            permissionGate.abandon(request.callId);
            throw e;
        }

        var outcome = awaitDecision(request.callId, executionContext.getCancellationToken(), outlivesRefusal);
        var interrupted = Thread.interrupted();
        var decision = outcome.timedOut() ? null : outcome.decision();
        dispatcher.accept(ToolApprovalResolvedEvent.of(request, decision == null ? ApprovalDecision.DENY : decision));
        boolean cancelledByCaller = !outcome.answered()
                && (interrupted || executionContext.isSubagent() && executionContext.isCancelled());
        if (outcome.cancelled() || cancelledByCaller) {
            throw ToolCallDeniedException.cancelled(toolName);
        }
        return decision;
    }

    private PermissionGate.WaitOutcome awaitDecision(String callId, CancellationToken token, boolean outlivesRefusal) {
        long timeoutMs = TimeUnit.MINUTES.toMillis(APPROVAL_TIMEOUT_MINUTES);
        if (token == null || !outlivesRefusal) return permissionGate.await(callId, timeoutMs, token);
        // a refusal cancels the token it is given, so an agent that outlives it gets one for this request only
        var requestToken = token.createChild();
        try {
            return permissionGate.await(callId, timeoutMs, requestToken);
        } finally {
            requestToken.disconnect();
        }
    }

    private void dispatchStartEvent(String callId, String toolName, String arguments, Map<String, Object> argMap, ExecutionContext context, boolean skipDiff) {
        var startEvent = ToolStartEvent.of(sessionId, callId, toolName, arguments);
        if (!skipDiff) {
            startEvent.diff = generatePreviewDiff(toolName, argMap);
        }
        startEvent.taskId = (String) argMap.getOrDefault("task_id", context.getTaskId());
        startEvent.parentCallId = context.getParentCallId();
        startEvent.runInBackground = isBackground(argMap);
        startEvent.toolType = toolTypeResolver != null ? toolTypeResolver.apply(toolName) : null;
        if (TaskTool.TOOL_NAME.equals(toolName)) {
            startEvent.model = resolveSubagentModel(argMap, context);
        }
        dispatcher.accept(startEvent);
    }

    private String resolveSubagentModel(Map<String, Object> argMap, ExecutionContext context) {
        var requested = (String) argMap.get("model");
        if (requested != null && !requested.isBlank()) return requested.trim();
        var taskId = (String) argMap.get("task_id");
        if (taskId != null && !taskId.isBlank()) {
            var thread = context.getSubagentThreads().find(taskId).orElse(null);
            if (thread != null && thread.model() != null && !thread.model().isBlank()) return thread.model();
        }
        var subagentType = (String) argMap.get("subagent_type");
        if (subagentType == null || subagentType.isBlank()) return null;
        var configs = context.getSubAgentConfigs();
        if (configs != null) {
            var config = configs.get(subagentType);
            if (config != null && config.model() != null && !config.model().isBlank()) {
                return config.model();
            }
        }
        return context.getModel();
    }

    private Boolean isBackground(Map<String, Object> argMap) {
        return Boolean.TRUE.equals(argMap.get("run_in_background"))
                || Boolean.TRUE.equals(argMap.get("is_daemon"));
    }


    private PermissionMode effectiveMode(ExecutionContext executionContext) {
        var local = permissionMode;
        var ctx = executionContext != null ? executionContext.getPermissionMode() : null;
        if (local == PermissionMode.READ_ONLY || ctx == PermissionMode.READ_ONLY) return PermissionMode.READ_ONLY;
        if (local == PermissionMode.PLAN || ctx == PermissionMode.PLAN) return PermissionMode.PLAN;
        if (local != null && local != PermissionMode.DEFAULT) return local;
        if (ctx != null && ctx != PermissionMode.DEFAULT) return ctx;
        return PermissionMode.DEFAULT;
    }

    private boolean shouldSkipApproval(String toolName, Map<String, Object> argMap, ExecutionContext executionContext) {
        var mode = effectiveMode(executionContext);
        if (mode == PermissionMode.BYPASS) return true;
        if (permissionStore != null) {
            var result = permissionStore.checkPermission(toolName, argMap);
            if (result.isPresent() && !result.get()) throw ToolCallDeniedException.savedRule(toolName);
            if (result.isPresent()) return true;
        }
        if (mode == PermissionMode.ACCEPT_EDITS
                && PermissionModePolicy.isWorkspaceEditAllowed(toolName, argMap, executionContext)
                && !needsOwnApproval(toolName, argMap)) {
            return true;
        }
        return sessionAllowedTools.contains(toolName) && !needsOwnApproval(toolName, argMap);
    }

    private boolean needsOwnApproval(String toolName, Map<String, Object> argMap) {
        return permissionStore != null && permissionStore.alwaysAsks(toolName, argMap);
    }

    private void applyDecision(ApprovalDecision decision, String toolName, String pattern) {
        switch (decision) {
            case DENY -> throw new ToolCallDeniedException(toolName);
            case DENY_ALWAYS -> {
                if (permissionStore != null) permissionStore.deny(pattern);
                throw new ToolCallDeniedException(toolName);
            }
            case APPROVE_ALWAYS -> {
                if (permissionStore != null) permissionStore.allow(pattern);
            }
            case APPROVE_SESSION -> grantForSession(toolName);
            default -> {
            }
        }
    }

    private void grantForSession(String toolName) {
        var granted = DIFF_TOOLS.contains(toolName) ? DIFF_TOOLS : Set.of(toolName);
        var listener = sessionAllowListener;
        for (var tool : granted) {
            sessionAllowedTools.add(tool);
            if (listener != null) listener.accept(tool);
        }
    }

    @Override
    public void afterTool(FunctionCall functionCall, ExecutionContext executionContext, ToolCallResult toolResult) {
        dispatchResultEvent(functionCall, executionContext, parseArguments(functionCall.function.arguments), toolResult);
    }

    private void dispatchResultEvent(FunctionCall functionCall, ExecutionContext executionContext, Map<String, Object> argMap,
                                     ToolCallResult toolResult) {
        var callId = functionCall.id;
        var toolName = functionCall.function.name;
        var status = toolResult.isCompleted() ? "success"
                : toolResult.isWaitingUserApproval() ? "wait_user_approval"
                : toolResult.isPending() ? "pending"
                : toolResult.isAsyncLaunched() ? "async_launched" : "failure";
        var result = toolResult.getResult();

        logger.debug("tool result: tool={}, callId={}, status={}", toolName, callId, status);
        var event = ToolResultEvent.of(sessionId, callId, toolName, status, result);
        event.taskId = toolResult.getTaskId() != null
                ? toolResult.getTaskId()
                : (String) argMap.getOrDefault("task_id", executionContext.getTaskId());
        event.toolType = toolTypeResolver != null ? toolTypeResolver.apply(toolName) : null;
        event.parentCallId = executionContext.getParentCallId();
        event.durationMs = toolResult.getDurationMs();
        dispatcher.accept(event);
    }

    @SuppressWarnings("unchecked")
    private String generatePreviewDiff(String toolName, Map<String, Object> argMap) {
        if (!DIFF_TOOLS.contains(toolName)) return null;
        try {
            if (EditFileTool.TOOL_NAME.equals(toolName)) {
                var filePath = (String) argMap.get("file_path");
                var oldString = (String) argMap.get("old_string");
                var newString = (String) argMap.get("new_string");
                if (filePath == null || oldString == null || newString == null) return null;
                var path = Path.of(filePath);
                if (!Files.isRegularFile(path)) return null;
                var content = Files.readString(path, StandardCharsets.UTF_8);
                var result = DiffGenerator.forEdit(content, oldString, newString);
                return result != null ? result.serialize() : null;
            }
            if (WriteFileTool.TOOL_NAME.equals(toolName)) {
                var filePath = (String) argMap.get("file_path");
                var newContent = (String) argMap.get("content");
                if (filePath == null || newContent == null) return null;
                var path = Path.of(filePath);
                var oldContent = Files.isRegularFile(path) ? Files.readString(path, StandardCharsets.UTF_8) : null;
                var result = DiffGenerator.forWrite(oldContent, newContent);
                return result != null ? result.serialize() : null;
            }
        } catch (Exception e) {
            logger.debug("failed to generate preview diff for tool={}: {}", toolName, e.getMessage());
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArguments(String arguments) {
        if (arguments == null || arguments.isBlank()) return Map.of();
        try {
            return JsonUtil.fromJson(Map.class, arguments);
        } catch (Exception e) {
            logger.debug("failed to parse arguments for rule matching: {}", e.getMessage());
            return Map.of();
        }
    }
}
