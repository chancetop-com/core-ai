package ai.core.tool.tools;

import ai.core.AgentRuntimeException;
import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.SubAgentConfig;
import ai.core.agent.Task;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.agent.profile.AgentProfile;
import ai.core.agent.subagent.SubagentModelRef;
import ai.core.agent.subagent.SubagentModelUnavailableException;
import ai.core.agent.subagent.SubagentThread;
import ai.core.agent.subagent.SubagentThreadKind;
import ai.core.agent.subagent.SubagentThreadRegistry;
import ai.core.agent.subagent.SubagentThreadUnavailableException;
import ai.core.context.CompressionLifecycle;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Tool;
import ai.core.session.BackgroundTaskManager;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameters;
import ai.core.tool.ToolCallResult;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistry;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * author: lim chen
 * date: 2026/3/23
 * description: task
 */
public class TaskTool extends ToolCall {
    public static final String TOOL_NAME = "task";

    public static Builder builder() {
        return new Builder();
    }

    private static String newTaskId() {
        return String.format("sa-%08x", ThreadLocalRandom.current().nextInt());
    }

    private static String extractLastAssistantText(Agent agent) {
        var messages = agent.getMessages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            var message = messages.get(i);
            if (message.role == RoleType.ASSISTANT) {
                var text = message.getTextContent();
                return text != null ? text : "";
            }
        }
        return "";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * A subagent inherits session-scoped lifecycles (permissions, tracing, hooks) but not the parent's compression:
     * it builds its own from its own model window, and the parent's copy would compress the subagent's context with
     * the parent model's window.
     */
    static List<AbstractLifecycle> inheritedLifecycles(List<AbstractLifecycle> parent) {
        if (parent == null) return List.of();
        return parent.stream()
                .filter(lifecycle -> !(lifecycle instanceof CompressionLifecycle) && lifecycle.inheritInSubagent())
                .toList();
    }

    static ToolRegistry inheritedToolRegistry(ToolRegistry parent) {
        if (parent == null) return null;
        var providers = parent.providers().values();
        boolean allInheritable = providers.stream().allMatch(ToolProvider::inheritInSubagent);
        if (allInheritable) return parent;
        var filtered = new ToolRegistry();
        filtered.excludeTools(parent.excludedToolNames());
        for (var provider : providers) {
            if (provider.inheritInSubagent()) filtered.registerProvider(provider);
        }
        return filtered;
    }

    @Override
    public Tool toTool(ExecutionContext context) {
        var threads = context == null
                ? List.<SubagentThread>of()
                : context.getSubagentThreads().list().stream().filter(thread -> thread.kind() == SubagentThreadKind.TASK).toList();
        setDescription(TaskToolPrompt.buildDescription(resolveAgentTypes(context), threads, SubagentModelSelector.currentModel(context)));
        return super.toTool(context);
    }

    private String resolveAgentTypes(ExecutionContext context) {
        if (context != null && context.getAgentProfileRegistry() != null) {
            var profiles = context.getAgentProfileRegistry().listAll().stream()
                    .filter(profile -> !profile.isSession())
                    .toList();
            if (!profiles.isEmpty()) {
                return TaskToolPrompt.profileAgentTypes(profiles);
            }
        }
        return TaskToolPrompt.builtinAgentTypes();
    }

    @Override
    public long getTimeoutMs() {
        return 30 * 60 * 1000L;
    }

    @Override
    public ToolCallResult execute(String text) {
        throw new AgentRuntimeException("TASK_TOOL_FAILED", "TaskTool requires ExecutionContext");
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        long startTime = System.currentTimeMillis();
        Map<String, Object> argsMap;
        try {
            argsMap = parseArguments(arguments);
        } catch (Exception e) {
            return ToolCallResult.failed("Failed to parse task tool arguments: " + e.getMessage(), e)
                    .withDuration(System.currentTimeMillis() - startTime);
        }
        var call = TaskCall.of(argsMap);
        try {
            return dispatch(call, context).withDuration(System.currentTimeMillis() - startTime);
        } catch (RuntimeException e) {
            return ToolCallResult.failed("Subagent '" + call.taskId() + "' execution error: " + e.getMessage(), e)
                    .withDuration(System.currentTimeMillis() - startTime);
        }
    }

    private ToolCallResult dispatch(TaskCall call, ExecutionContext context) {
        var registry = context.getSubagentThreads();
        var thread = call.taskIdProvided() ? registry.find(call.taskId()).orElse(null) : null;
        if (thread != null) {
            var invalid = validateContinuation(thread, call.subagentType());
            if (invalid != null) return ToolCallResult.failed(invalid);
            if (!registry.tryAcquire(thread)) {
                return SubagentSteering.handleRunning(thread, call.prompt(), call.model(), call.steer());
            }
            if (!blank(call.description())) thread.updateDescription(call.description());
            return continueAcquiredThread(thread, call, registry, context);
        }
        if (blank(call.subagentType())) {
            return ToolCallResult.failed("subagent_type is required to start a new subagent");
        }
        return startAndRunNewThread(call, registry, context, call.taskIdProvided());
    }

    private ToolCallResult continueAcquiredThread(SubagentThread thread, TaskCall call,
                                                  SubagentThreadRegistry registry, ExecutionContext context) {
        var gateHeld = true;
        try {
            var profile = resolveProfile(thread.type(), context);
            var selection = selectModel(call, thread, profile, context);
            if (selection.failure() != null) return selection.failure();
            var subContext = buildSubContext(thread.type(), context, call.taskId(), call.description());
            gateHeld = false;
            return runThread(new ThreadRun(thread, call, registry, context, subContext, false, selection.value(), profile));
        } finally {
            if (gateHeld) registry.abort(thread);
        }
    }

    private ToolCallResult startAndRunNewThread(TaskCall call, SubagentThreadRegistry registry,
                                                ExecutionContext context, boolean noEarlierContext) {
        var type = call.subagentType();
        var profile = resolveProfile(type, context);
        var selection = selectModel(call, null, profile, context);
        if (selection.failure() != null) return selection.failure();
        var subContext = buildSubContext(type, context, call.taskId(), call.description());
        var activeThread = startNewThread(call, registry, subContext, type, profile, selection.value());
        if (call.forkContext()) SubagentContextForker.seedFromParent(activeThread.agent(), context);
        if (!registry.tryAcquire(activeThread)) {
            SubagentSteering.close(subContext);
            return SubagentSteering.handleRunning(activeThread, call.prompt(), call.model(), call.steer());
        }
        return runThread(new ThreadRun(activeThread, call, registry, context, subContext, noEarlierContext, selection.value(), profile));
    }

    private ModelSelectionResult selectModel(TaskCall call, SubagentThread thread, AgentProfile profile, ExecutionContext context) {
        var type = thread != null ? thread.type() : call.subagentType();
        try {
            var selection = SubagentModelSelector.select(call.model(), thread, profile, resolveConfig(type, context), context);
            return new ModelSelectionResult(selection, null);
        } catch (SubagentModelUnavailableException e) {
            if (thread != null && blank(call.model()) && !blank(thread.model())) {
                return new ModelSelectionResult(null, ToolCallResult.failed("[SUBAGENT_THREAD_MODEL_UNAVAILABLE] subagent " + thread.taskId()
                        + " was created with model '" + e.model() + "', which is no longer available. "
                        + "Start a new subagent or restore the provider configuration."));
            }
            return new ModelSelectionResult(null, ToolCallResult.failed(SubagentModelSelector.error(e, context)));
        }
    }

    private SubagentThread startNewThread(TaskCall call, SubagentThreadRegistry registry, ExecutionContext subContext,
                                          String type, AgentProfile profile, SubagentModelSelector.ModelSelection selection) {
        Agent created;
        try {
            created = SubagentAgentFactory.create(type, subContext, profile, selection);
        } catch (RuntimeException e) {
            throw new SubagentThreadUnavailableException("Cannot start subagent '" + type + "': " + e.getMessage(), e);
        }
        return registry.registerWithModel(call.taskId(), SubagentThreadKind.TASK, type, call.description(),
                new SubagentModelRef(selection.model(), selection.providerName()), created);
    }

    private AgentProfile resolveProfile(String type, ExecutionContext context) {
        var registry = context.getAgentProfileRegistry();
        return registry == null ? null : registry.get(type).orElse(null);
    }

    private SubAgentConfig resolveConfig(String type, ExecutionContext context) {
        var configs = context.getSubAgentConfigs();
        return configs == null ? null : configs.get(type);
    }

    private ToolCallResult runThread(ThreadRun run) {
        var gateOwned = true;
        try {
            var agent = resolveThreadAgent(run);
            agent.resetCancellation();
            agent.setExecutionContext(run.subContext());
            if (("CALL".equals(run.selection().source()) || blank(run.thread().model())) && !blank(run.selection().model())) {
                run.thread().updateModel(run.selection().model(), run.selection().providerName());
            }
            gateOwned = false;
            var taskManager = run.context().getTaskManager();
            if (taskManager != null && run.call().runInBackground()) {
                return launchBackground(run, agent, taskManager);
            }
            var sync = runSync(run, agent);
            if (run.call().runInBackground()) {
                return sync.withResult((sync.getResult() == null ? "" : sync.getResult()) + "\n\n"
                        + "[background execution is unavailable for this session; the subagent ran synchronously]");
            }
            return sync;
        } catch (SubagentThreadUnavailableException e) {
            return ToolCallResult.failed("Cannot continue subagent " + run.call().taskId() + ": " + e.getMessage());
        } finally {
            if (gateOwned) {
                SubagentSteering.close(run.subContext());
                run.registry().abort(run.thread());
            }
        }
    }

    private Agent resolveThreadAgent(ThreadRun run) {
        var thread = run.thread();
        var agent = thread.agent();
        if (agent != null) {
            if (SubagentModelSelector.shouldApplyToLiveAgent(run.selection())) {
                SubagentModelSelector.applySelection(agent, run.selection());
            }
            return agent;
        }
        return run.registry().rehydrate(thread,
                () -> SubagentAgentFactory.create(thread.type(), run.subContext(), run.profile(), run.selection()));
    }

    private ToolCallResult runSync(ThreadRun run, Agent agent) {
        return ToolCallResult.completed(runAndCollect(run, agent));
    }

    private ToolCallResult launchBackground(ThreadRun run, Agent agent, BackgroundTaskManager taskManager) {
        var submitted = false;
        try {
            var handle = taskManager.submit(run.call().taskId(),
                    () -> runAndCollect(run, agent), run.context().getCancellationToken(),
                    () -> {
                        SubagentSteering.close(run.subContext());
                        run.registry().abort(run.thread());
                    }, run.call().notifyOnCompletion());
            submitted = true;
            taskManager.register(new Task(run.call().taskId(), run.call().description(), run.context().getTaskId(), handle.future(), run.subContext()));
            return ToolCallResult.asyncLaunched(run.call().taskId(), TaskToolPrompt.asyncLaunchedNotificationXml(
                    run.call().taskId(), handle.outputRef(), run.call().description(), run.thread().type(), run.thread().model(),
                    run.call().notifyOnCompletion()));
        } finally {
            if (!submitted) {
                SubagentSteering.close(run.subContext());
                releaseThread(run, agent);
            }
        }
    }

    private String runAndCollect(ThreadRun run, Agent agent) {
        return runAndRelease(run, agent) + "\n\n" + TaskToolPrompt.threadFooter(run.thread(), run.noEarlierContext());
    }

    private String runAndRelease(ThreadRun run, Agent agent) {
        try {
            return runAgent(agent, run.call().prompt(), run.subContext());
        } finally {
            SubagentSteering.close(run.subContext());
            releaseThread(run, agent);
        }
    }

    private String runAgent(Agent agent, String prompt, ExecutionContext subContext) {
        agent.run(prompt, subContext);
        return extractLastAssistantText(agent);
    }

    private void releaseThread(ThreadRun run, Agent agent) {
        var thread = run.thread();
        var effectiveModel = SubagentModelSelector.effectiveModel(agent);
        if (!blank(effectiveModel)) {
            thread.updateModel(effectiveModel, SubagentModelSelector.selectionProvider(run.selection(), thread, agent));
        }
        run.registry().release(thread, agent, extractLastAssistantText(agent));
        run.registry().persist(thread);
        run.registry().evictIfNeeded();
    }

    private String validateContinuation(SubagentThread thread, String subagentType) {
        if (thread.kind() != SubagentThreadKind.TASK) {
            return "task_id '" + thread.taskId() + "' belongs to subagent tool '" + thread.type()
                    + "'; call that tool to use it, or omit task_id to start a new subagent";
        }
        if (subagentType != null && !subagentType.isBlank() && !subagentType.equals(thread.type())) {
            return "task_id " + thread.taskId() + " belongs to subagent type '" + thread.type() + "', not '" + subagentType + "'";
        }
        return null;
    }

    private ExecutionContext buildSubContext(String subagentType, ExecutionContext context, String taskId, String taskName) {
        var subContext = ExecutionContext.builder()
                .sessionId("subagent:" + subagentType + "-" + System.currentTimeMillis())
                .userId(context.getUserId())
                .caller(context.getCaller())
                .customVariables(context.getCustomVariables())
                .asyncTaskManager(context.getAsyncTaskManager())
                .attachedContent(context.getAttachedContent())
                .persistenceProvider(context.getPersistenceProvider())
                .taskManager(context.getTaskManager() != null ? context.getTaskManager().createChild() : null)
                .promptSections(context.getPromptSections())
                .sandbox(context.getSandbox())
                .taskId(taskId)
                .taskName(taskName)
                .parentCallId(context.getCurrentToolCallId())
                .runBudget(context.getRunBudget() == null ? null : context.getRunBudget().childScope())
                .waitCapability(context.getWaitCapability())
                .build();
        // nested subagents share the session's threads: same registry, same persistence, same gate
        subContext.setSubagentThreads(context.getSubagentThreads());
        subContext.setLlmProvider(context.getLlmProvider());
        subContext.setModel(context.getModel());
        subContext.setDecisionProvider(context.getDecisionProvider());
        subContext.setLifecycles(inheritedLifecycles(context.getLifecycle()));
        subContext.setTokenCostCallback(context.getTokenCostCallback());
        subContext.setSubAgentConfigs(context.getSubAgentConfigs());
        subContext.setSubagentModelResolver(context.getSubagentModelResolver());
        subContext.setToolRegistry(inheritedToolRegistry(context.getToolRegistry()));
        subContext.setAgentProfileRegistry(context.getAgentProfileRegistry());
        subContext.setPermissionMode(context.getPermissionMode());
        subContext.setPendingUserInput(SubagentSteering.newQueue());
        return subContext;
    }

    private record TaskCall(String taskId, boolean taskIdProvided, String subagentType, String description,
                            String prompt, String model, boolean runInBackground, boolean notifyOnCompletion,
                            boolean forkContext, boolean steer) {
        static TaskCall of(Map<String, Object> argsMap) {
            var requestedTaskId = getStringValue(argsMap, "task_id");
            var taskIdProvided = requestedTaskId != null && !requestedTaskId.isBlank();
            return new TaskCall(
                    taskIdProvided ? requestedTaskId : newTaskId(),
                    taskIdProvided,
                    getStringValue(argsMap, "subagent_type"),
                    getStringValue(argsMap, "description"),
                    getStringValue(argsMap, "prompt"),
                    getStringValue(argsMap, "model"),
                    Boolean.TRUE.equals(argsMap.get("run_in_background")),
                    !Boolean.FALSE.equals(argsMap.get("notify")),
                    Boolean.TRUE.equals(argsMap.get("fork_context")),
                    Boolean.TRUE.equals(argsMap.get("steer")));
        }
    }

    private record ModelSelectionResult(SubagentModelSelector.ModelSelection value, ToolCallResult failure) {
    }

    private record ThreadRun(SubagentThread thread, TaskCall call, SubagentThreadRegistry registry,
                             ExecutionContext context, ExecutionContext subContext, boolean noEarlierContext,
                             SubagentModelSelector.ModelSelection selection, AgentProfile profile) {
    }

    public static class Builder extends ToolCall.Builder<Builder, TaskTool> {
        @Override
        protected Builder self() {
            return this;
        }

        public TaskTool build() {
            this.name(TOOL_NAME);
            this.sourceType("subagent");
            this.description(TaskToolPrompt.buildDescription(TaskToolPrompt.builtinAgentTypes(), List.of(), null));
            this.parameters(ToolCallParameters.of(
                    ToolCallParameters.ParamSpec.of(String.class, "task_id",
                                    "Identifier of a subagent. Omit to start a new subagent; pass an existing id (see Active subagents in this description) to continue that subagent with its full previous context.")
                            .optional(),
                    ToolCallParameters.ParamSpec.of(String.class, "description", "A short (3-5 words) description of the task").required(),
                    ToolCallParameters.ParamSpec.of(String.class, "prompt", "The task for the agent to perform").required(),
                    ToolCallParameters.ParamSpec.of(String.class, "subagent_type",
                                    "The type of specialized agent to use for this task. Required when starting a new subagent; may be omitted when continuing an existing one.")
                            .optional(),
                    ToolCallParameters.ParamSpec.of(String.class, "model",
                                    "Optional model id for this subagent run. Omit to inherit your current model. "
                                            + "An unavailable model fails the call instead of falling back. "
                                            + "When continuing a subagent with task_id, a different model switches that subagent to it.")
                            .optional(),
                    ToolCallParameters.ParamSpec.of(Boolean.class, "run_in_background",
                            "Set to true to run this agent in the background."
                                    + "Setting up background processing can effectively support multiple tasks running in parallel. "
                                    + "Returns immediately with a taskId. "
                                    + "You will receive a <task-notification> when the agent completes. "
                                    + "Launch multiple agents concurrently by calling task() with run_in_background=true multiple times in a single message.")
                            .optional(),
                    ToolCallParameters.ParamSpec.of(Boolean.class, "notify",
                            "Only for run_in_background=true. Set to false when you only need this agent's side effect and will not act on its result; "
                                    + "you can still poll it with async_task_output. Defaults to true.")
                            .optional(),
                    ToolCallParameters.ParamSpec.of(Boolean.class, "fork_context",
                            "Set to true when starting a new subagent to inherit a snapshot of the parent conversation history so the subagent has full context without repeating background. Ignored when continuing an existing task_id.")
                            .optional(),
                    ToolCallParameters.ParamSpec.of(Boolean.class, "steer",
                            "Set to true with an existing running task_id to deliver a steering message to the in-flight subagent without waiting for it to finish. Ignored when the subagent is idle (runs as a normal continuation).")
                            .optional()
            ));

            var tool = new TaskTool();
            build(tool);
            return tool;
        }
    }
}
