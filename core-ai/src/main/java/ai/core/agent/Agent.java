package ai.core.agent;

import ai.core.agent.atmention.AtMentionParser;
import ai.core.agent.guard.CompletionGuard;
import ai.core.agent.internal.AgentHelper;
import ai.core.agent.slashcommand.SlashCommandParser;
import ai.core.agent.todo.TodoCompletionGuard;
import ai.core.agent.todo.TodoStateTracker;
import ai.core.context.Compression;
import ai.core.llm.LLMProvider;
import ai.core.llm.InlineImagePruner;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.llm.domain.ResponseFormat;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Tool;
import ai.core.prompt.Prompts;
import ai.core.rag.RagConfig;
import ai.core.telemetry.AgentTracer;
import ai.core.session.ToolCallDeniedException;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.ToolExecutor;
import ai.core.tool.ToolOrchestration;
import ai.core.tool.approval.AgentHarnessSnapshot;
import ai.core.tool.approval.ApprovalResumeInput;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolMaterialization;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.tools.SubAgentToolCall;
import core.framework.util.Maps;
import io.opentelemetry.api.trace.SpanContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

/**
 * @author stephen
 */
public class Agent extends Node<Agent> {
    static final int MAX_LENGTH_CONTINUATIONS = 3;

    public static AgentBuilder builder() {
        return new AgentBuilder();
    }

    final Logger logger = LoggerFactory.getLogger(Agent.class);
    CancellationToken rootToken;
    String systemPrompt;
    String systemPromptAppendix;
    String promptTemplate;
    LLMProvider llmProvider;
    ToolRegistry toolRegistry;
    RagConfig ragConfig;
    Double temperature;
    String model;
    String multiModalModel;
    boolean preferCaptionPath;
    Boolean useGroupContext;
    Integer maxTurnNumber;
    Integer turnTimeoutSeconds;
    Boolean authenticated = Boolean.FALSE;
    ToolExecutor toolExecutor;
    Compression compression;
    ReasoningEffort reasoningEffort;
    TodoCompletionGuard todoCompletionGuard;
    List<CompletionGuard> completionGuards = List.of();
    AgentHarnessOptions harnessOptions = AgentHarnessOptions.defaults();
    ResponseFormat responseFormat;
    TurnRunner turnRunner;
    List<SubAgentToolCall> subAgents = new ArrayList<>();
    // Span context of the LLM call whose response triggered the current tool execution, scoped to THIS agent.
    // Kept per-agent (not on the shared ExecutionContext) so a parent agent and its sub-agents each track
    // their own triggering LLM span and tool spans nest under the correct agent subtree.
    volatile SpanContext lastLLMSpanContext;

    @Override
    String execute(String query, Map<String, Object> variables) {
        var activeTracer = (AgentTracer) getTracer();
        if (activeTracer == null) {
            return doExecute(query, variables);
        }
        var context = AgentTurnTracing.start(this, query);

        return activeTracer.traceAgentExecution(context, () -> {
            var result = doExecute(query, variables);
            AgentTurnTracing.complete(this, context);
            return result;
        }, this::isCancelled);
    }

    private void chatCommand(String query, Map<String, Object> variables) {
        chatTurns(query, variables, SyntheticMessageFactory.wrapFirstTurn(this, (m, t) -> SyntheticMessageFactory.constructionFakeSlashCommandAssistantMsg(this, m, t)));
    }

    private void chatLoops(String query, Map<String, Object> variables) {
        Map<String, Object> context = variables == null ? Maps.newConcurrentHashMap() : new HashMap<>(variables);
        var ragTemplate = ragConfig.useRag() ? RagConfig.AGENT_RAG_CONTEXT_TEMPLATE : null;
        if (ragTemplate != null) rag(getInput(), context);
        // the query is user (or model) text: only the templates around it are rendered
        var prompt = PromptRenderer.renderUserTurn(promptTemplate, query, ragTemplate, context);

        chatTurns(query, prompt, variables, (m, t) -> ModelGateway.handLLM(this, m, t));
    }

    /**
     * Restores a snapshot that was already read and parsed by {@link ai.core.session.SessionLoads};
     * unlike {@link #load(String)} this never touches the persistence provider again.
     */
    public void restore(String id, AgentPersistence.AgentPersistenceDomain domain) {
        new AgentPersistence().apply(this, domain);
        setId(id);
    }

    private String doExecute(String query, Map<String, Object> variables) {
        boolean isFirstExecution = getInput() == null;
        if (isFirstExecution) {
            setInput(query);
            if (getNodeStatus() == NodeStatus.WAITING_FOR_USER_INPUT && Prompts.CONFIRMATION_PROMPT.equalsIgnoreCase(query)) {
                authenticated = Boolean.TRUE;
            }
            updateNodeStatus(NodeStatus.RUNNING);
        }
        commandOrLoops(query, variables);
        if (isFirstExecution && getNodeStatus() == NodeStatus.RUNNING) {
            updateNodeStatus(NodeStatus.COMPLETED);
        }
        return getOutput();
    }

    private void commandOrLoops(String query, Map<String, Object> variables) {
        if (turnRunner != null) {
            ExternalTurn.run(this, query);
        } else if (SlashCommandParser.isSlashCommand(query)) {
            chatCommand(query, variables);
        } else if (isAtMention(query)) {
            chatAtMention(query, variables);
        } else {
            chatLoops(query, variables);
        }
    }

    private boolean isAtMention(String query) {
        return AtMentionParser.isAtMention(query) && getExecutionContext().getAgentProfileRegistry() != null;
    }

    private void chatAtMention(String query, Map<String, Object> variables) {
        chatTurns(query, variables, SyntheticMessageFactory.wrapFirstTurn(this, (m, t) -> SyntheticMessageFactory.constructionFakeAtMentionAssistantMsg(this, m)));
    }

    protected void chatTurns(String query, Map<String, Object> variables, BiFunction<List<Message>, List<Tool>, Choice> constructionAssistantMsg) {
        chatTurns(query, query, variables, constructionAssistantMsg);
    }

    private void chatTurns(String query, String prompt, Map<String, Object> variables, BiFunction<List<Message>, List<Tool>, Choice> constructionAssistantMsg) {
        buildUserQueryToMessage(prompt, variables);
        runTurnsLoop(query, constructionAssistantMsg);
    }

    private String runTurnsLoop(String query, BiFunction<List<Message>, List<Tool>, Choice> constructionAssistantMsg) {
        var tracker = TodoStateTracker.of(getExecutionContext());
        if (tracker != null) tracker.beginRun();
        var guards = new AgentCompletionGuardRunner(this, query);
        return executeTurnsLoop(guards, 0, 0L, constructionAssistantMsg);
    }

    private String executeTurnsLoop(AgentCompletionGuardRunner guards, int initialTurns, long priorActiveElapsedMs,
                                    BiFunction<List<Message>, List<Tool>, Choice> constructionAssistantMsg) {
        int turns = initialTurns;
        int lengthContinuations = 0;
        long segmentStartMs = System.currentTimeMillis();
        try {
            while (!isCancelled() && turns < maxTurnNumber) {
                guards.beginTurn(++turns);
                PendingUserInputInjector.inject(this);
                var mat = toolRegistry.materialize(getExecutionContext());
                var outcome = executeTurn(getMessages(), mat, constructionAssistantMsg, lengthContinuations, turns < maxTurnNumber);
                lengthContinuations = outcome.nextLengthContinuations();
                logger.debug("Agent[{}] turn {}: received {} messages", getName(), turns, outcome.messages().size());
                addTurnMessages(outcome.messages());
                if (getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL) {
                    capturePauseHarness(guards, turns, priorActiveElapsedMs + System.currentTimeMillis() - segmentStartMs);
                    break;
                }
                if (outcome.stopAfterLengthCap()) {
                    guards.stopForLengthCap(outcome.messages(), outcome.lengthCapReached());
                    break;
                }
                if (!guards.afterTurn(outcome.messages(), maxTurnNumber - turns, outcome.continuingTruncatedText())) break;
            }
            return guards.finish(turns);
        } finally {
            guards.close();
        }
    }

    private void capturePauseHarness(AgentCompletionGuardRunner guards, int turnsUsed, long activeElapsedMs) {
        var pauseState = getExecutionContext().getPauseState();
        if (pauseState != null) {
            pauseState.setHarnessSnapshot(guards.captureHarnessSnapshot(turnsUsed, Math.max(0L, activeElapsedMs)));
        }
    }

    public String resumeFromApproval(ApprovalResumeInput resumeInput) {
        Objects.requireNonNull(resumeInput, "resumeInput must not be null");
        Objects.requireNonNull(resumeInput.pendingCall(), "pendingCall must not be null");
        validateResumeMessageTail(resumeInput.pendingCall().id);
        var snapshot = resumeInput.harnessSnapshot() != null
                ? resumeInput.harnessSnapshot()
                : AgentHarnessSnapshot.empty(getInput() != null ? getInput() : "");
        var context = getExecutionContext();
        context.clearPauseState();
        setInput(snapshot.originalQuery());
        updateNodeStatus(NodeStatus.RUNNING);
        var tracker = TodoStateTracker.of(context);
        if (tracker != null && snapshot.todoSnapshot() != null) tracker.restoreFrom(snapshot.todoSnapshot());
        var guards = AgentCompletionGuardRunner.forResume(this, snapshot);
        try {
            return executeResumedCallsAndLoop(resumeInput, snapshot, guards, context);
        } catch (RuntimeException e) {
            updateNodeStatus(NodeStatus.FAILED);
            agentLifecycles.forEach(alc -> alc.afterAgentFailed(snapshot.originalQuery(), context, e));
            throw e;
        } finally {
            guards.close();
        }
    }

    private String executeResumedCallsAndLoop(ApprovalResumeInput resumeInput, AgentHarnessSnapshot snapshot,
                                              AgentCompletionGuardRunner guards, ExecutionContext context) {
        long segmentStartMs = System.currentTimeMillis();
        long priorElapsedMs = Math.max(0L, snapshot.activeElapsedMs());
        int turns = Math.max(0, snapshot.turnsUsed());
        var mat = toolRegistry.materialize(context);
        var settledMessages = settleApprovedOrRejectedCall(resumeInput, mat.getDispatchMap());
        addTurnMessages(settledMessages);
        if (!resumeInput.remainingCalls().isEmpty() && !isCancelled() && getNodeStatus() == NodeStatus.RUNNING) {
            var orchestration = new ToolOrchestration(mat.getDispatchMap(), agentLifecycles, getToolExecutor(), context);
            addTurnMessages(orchestration.execute(resumeInput.remainingCalls()));
            if (getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL) {
                capturePauseHarness(guards, turns, priorElapsedMs + System.currentTimeMillis() - segmentStartMs);
                var pausedOutput = guards.finish(turns);
                agentLifecycles.forEach(alc -> alc.afterAgentPaused(this, context));
                return pausedOutput;
            }
        }
        if (!settledMessages.isEmpty() && !AgentHelper.lastIsToolMsg(getMessages()) && !guards.afterTurn(settledMessages, maxTurnNumber - turns)) {
            var result = guards.finish(turns);
            completeResumedAgent(snapshot.originalQuery(), result, context);
            return result;
        }
        var result = executeTurnsLoop(guards, turns, priorElapsedMs + System.currentTimeMillis() - segmentStartMs,
                (m, t) -> ModelGateway.handLLM(this, m, t));
        if (getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL) {
            agentLifecycles.forEach(alc -> alc.afterAgentPaused(this, context));
            return result;
        }
        completeResumedAgent(snapshot.originalQuery(), result, context);
        return result;
    }

    private void completeResumedAgent(String query, String result, ExecutionContext context) {
        if (getNodeStatus() == NodeStatus.RUNNING) {
            updateNodeStatus(NodeStatus.COMPLETED);
        }
        var resultRef = new AtomicReference<>(result);
        agentLifecycles.forEach(alc -> alc.afterAgentRun(query, resultRef, context));
    }

    private void validateResumeMessageTail(String pendingCallId) {
        var msgs = getMessages();
        if (msgs == null || msgs.isEmpty()) {
            throw new IllegalStateException("cannot resume from approval: message history is empty");
        }
        int idx = msgs.size() - 1;
        while (idx >= 0 && msgs.get(idx).role == RoleType.TOOL) {
            if (Objects.equals(pendingCallId, msgs.get(idx).toolCallId)) {
                throw new IllegalStateException("cannot resume from approval: tool message already exists for callId=" + pendingCallId);
            }
            idx--;
        }
        if (idx < 0 || msgs.get(idx).role != RoleType.ASSISTANT || msgs.get(idx).toolCalls == null) {
            throw new IllegalStateException("cannot resume from approval: missing preceding assistant tool_calls message");
        }
        boolean found = msgs.get(idx).toolCalls.stream().anyMatch(tc -> Objects.equals(pendingCallId, tc.id));
        if (!found) {
            throw new IllegalStateException("cannot resume from approval: pending callId not found in assistant tool_calls: " + pendingCallId);
        }
    }

    private List<Message> settleApprovedOrRejectedCall(ApprovalResumeInput resumeInput, Map<String, ToolCall> dispatchMap) {
        var call = resumeInput.pendingCall();
        var context = getExecutionContext();
        if (!resumeInput.approved()) {
            var reason = resumeInput.rejectionReason() == null || resumeInput.rejectionReason().isBlank()
                    ? "rejected by approver"
                    : resumeInput.rejectionReason();
            var content = "[USER_APPROVAL_DENIED] approvalId=" + resumeInput.approvalId()
                    + " tool=" + call.function.name + " reason=" + reason
                    + ". Do NOT retry this tool call unless the user explicitly asks.";
            return List.of(Message.of(RoleType.TOOL, content, call.function.name, call.id, null));
        }
        var tool = resolveDispatchTool(dispatchMap, call.function.name);
        if (tool == null) {
            var content = "[TOOL_UNAVAILABLE_ON_RESUME] Tool '" + call.function.name
                    + "' is no longer available in the tool registry.";
            return List.of(Message.of(RoleType.TOOL, content, call.function.name, call.id, null));
        }
        if (resumeInput.beforeApprovedToolExecute() != null) {
            resumeInput.beforeApprovedToolExecute().run();
        }
        var result = getToolExecutor().executeApprovedFrozen(tool, call, resumeInput.approvedReceipt(), context);
        if (resumeInput.afterApprovedToolExecute() != null) {
            resumeInput.afterApprovedToolExecute().run();
        }
        var msgs = new ArrayList<Message>();
        if (result.isDirectReturn()) {
            TodoStateTracker.markDirectReturn(context);
            msgs.add(AgentHelper.buildToolMessage(call, result, true, context));
            msgs.add(Message.of(RoleType.ASSISTANT, result.toResultForLLM()));
        } else {
            msgs.add(AgentHelper.buildToolMessage(call, result, false, context));
        }
        return msgs;
    }

    private ToolCall resolveDispatchTool(Map<String, ToolCall> dispatchMap, String toolName) {
        var exact = dispatchMap.get(toolName);
        if (exact != null) return exact;
        for (var entry : dispatchMap.entrySet()) {
            if (entry.getKey().endsWith(toolName)) return entry.getValue();
        }
        return null;
    }

    public List<Message> turn(List<Message> messages, ToolMaterialization toolMaterialization, BiFunction<List<Message>, List<Tool>, Choice> constructionAssistantMsg) {
        return executeTurn(messages, toolMaterialization, constructionAssistantMsg, 0, true).messages();
    }

    private TurnOutcome executeTurn(List<Message> messages, ToolMaterialization toolMaterialization,
                                    BiFunction<List<Message>, List<Tool>, Choice> constructionAssistantMsg,
                                    int lengthContinuations, boolean hasMoreTurns) {
        var choice = constructionAssistantMsg.apply(messages, toolMaterialization.definitions());
        var assistantMsg = choice.message.toMessage();
        if (choice.finishReason == FinishReason.LENGTH) {
            return handleLengthTruncation(assistantMsg, lengthContinuations, hasMoreTurns);
        }
        var resultMsg = new ArrayList<Message>();
        resultMsg.add(assistantMsg);
        if (choice.finishReason == FinishReason.TOOL_CALLS) {
            var funcMsg = handleFunc(assistantMsg, toolMaterialization.getDispatchMap());
            resultMsg.addAll(funcMsg);
        }
        return new TurnOutcome(resultMsg, 0, false, false, false);
    }

    private TurnOutcome handleLengthTruncation(Message assistantMsg, int lengthContinuations, boolean hasMoreTurns) {
        var resultMsg = new ArrayList<Message>();
        resultMsg.add(assistantMsg);
        boolean hasToolCalls = assistantMsg.toolCalls != null && !assistantMsg.toolCalls.isEmpty();
        boolean capReached = lengthContinuations >= MAX_LENGTH_CONTINUATIONS;
        boolean canContinue = !capReached && hasMoreTurns && !isCancelled();
        if (hasToolCalls) {
            for (var tc : assistantMsg.toolCalls) {
                if (tc == null) continue;
                var toolName = tc.function != null ? tc.function.name : null;
                resultMsg.add(Message.of(RoleType.TOOL, Prompts.LENGTH_TRUNCATED_TOOL_CALL_ERROR, toolName, tc.id, null));
            }
            if (canContinue) {
                logger.warn("Agent[{}] tool call(s) truncated by max_tokens (continuation {}/{}), skipping execution",
                        getName(), lengthContinuations + 1, MAX_LENGTH_CONTINUATIONS);
                return new TurnOutcome(resultMsg, lengthContinuations + 1, false, false, false);
            }
            logger.warn("Agent[{}] tool call(s) truncated by max_tokens, stopping continuation", getName());
            return new TurnOutcome(resultMsg, lengthContinuations, false, true, capReached);
        }
        if (canContinue) {
            logger.warn("Agent[{}] text reply truncated by max_tokens (continuation {}/{}), requesting continuation",
                    getName(), lengthContinuations + 1, MAX_LENGTH_CONTINUATIONS);
            resultMsg.add(Message.of(RoleType.USER, Prompts.LENGTH_CONTINUATION_REMINDER));
            return new TurnOutcome(resultMsg, lengthContinuations + 1, true, false, false);
        }
        logger.warn("Agent[{}] text reply truncated by max_tokens, stopping continuation", getName());
        return new TurnOutcome(resultMsg, lengthContinuations, false, false, capReached);
    }

    public List<Message> handleFunc(Message funcMsg, Map<String, ToolCall> dispatchMap) {
        if (isCancelled()) return List.of();
        var orchestration = new ToolOrchestration(dispatchMap, agentLifecycles, getToolExecutor(), getExecutionContext());
        return orchestration.execute(funcMsg.toolCalls);
    }

    /**
     * Runs one tool outside any turn, for callers that act on behalf of the session but are not the
     * model (the sandbox Hub). Skips lifecycle hooks and orchestration so nothing is appended to the
     * agent's conversation, and executes against the session's own {@link ExecutionContext} so caller
     * identity, tracing, async-task registration and token accounting behave exactly as inside a turn.
     */
    public ToolCallResult executeToolOutsideTurn(ToolCall tool, FunctionCall functionCall, ExecutionContext context) {
        return getToolExecutor().executeWithoutLifecycle(tool, functionCall, context);
    }

    /**
     * Runs one tool outside any turn with trace isolation: does NOT attach tool spans to this agent's
     * {@code lastLLMSpanContext}. Used by background sandbox jobs so bulk SDK calls never pollute the
     * main conversation trace.
     */
    public ToolCallResult executeToolOutsideTurnIsolated(ToolCall tool, FunctionCall functionCall, ExecutionContext context) {
        return getToolExecutor().executeWithoutLifecycleIsolated(tool, functionCall, context);
    }

    private ToolExecutor getToolExecutor() {
        if (toolExecutor == null) {
            toolExecutor = new ToolExecutor(agentLifecycles, getTracer(), this::updateNodeStatus,
                    this::addLlmUsage, () -> this.lastLLMSpanContext);
        }
        toolExecutor.setAuthenticated(authenticated);
        return toolExecutor;
    }

    private void buildUserQueryToMessage(String query, Map<String, Object> variables) {
        normalizeMessages();

        if (getMessages().isEmpty()) {
            addMessage(buildSystemMessage(variables));
        } else if (getMessages().getFirst().role != RoleType.SYSTEM) {
            // history restored without a system message (e.g. session rebuilt from DB) — prepend it
            addMessageToFront(buildSystemMessage(variables));
        }

        if (isUseGroupContext() && getParentNode() != null) {
            addMessages(getParentNode().getMessages());
        }

        var reqMsg = AgentHelper.buildUserMessage(query, getExecutionContext());
        removeLastAssistantToolCallMessageIfNotToolResult(reqMsg);
        addMessage(reqMsg);
    }

    private void removeLastAssistantToolCallMessageIfNotToolResult(Message reqMsg) {
        var lastMsg = getMessages().getLast();
        if (lastMsg.role == RoleType.ASSISTANT && lastMsg.toolCalls != null
                && reqMsg.role != RoleType.TOOL && !lastMsg.toolCalls.isEmpty()) {
            removeMessage(lastMsg);
        }
    }

    Message buildSystemMessage(Map<String, Object> variables) {
        if (getParentNode() != null && isUseGroupContext()) {
            this.putSystemVariable(getParentNode().getSystemVariables());
        }
        return Message.of(RoleType.SYSTEM, PromptRenderer.renderSystem(systemPrompt, systemPromptAppendix, variables, getSystemVariables()));
    }

    private void rag(String query, Map<String, Object> variables) {
        RagPipeline.execute(ragConfig, query, variables, this::addTokenCost);
    }

    public Boolean isUseGroupContext() {
        return this.useGroupContext;
    }

    public Integer getTurnTimeoutSeconds() {
        return turnTimeoutSeconds;
    }

    public void setTurnTimeoutSeconds(Integer turnTimeoutSeconds) {
        this.turnTimeoutSeconds = turnTimeoutSeconds;
    }

    public List<ToolCall> getToolCalls() {
        return toolRegistry.getToolCalls();
    }

    /** The tools the model chose from last, see {@link ToolRegistry#latestToolCalls}. */
    public List<ToolCall> getLatestToolCalls() {
        return toolRegistry.latestToolCalls();
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public void setSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
    }

    /** Text appended after the rendered prompt; it never goes through Mustache, so it may hold any characters. */
    public String getSystemPromptAppendix() {
        return systemPromptAppendix;
    }

    public void setSystemPromptAppendix(String systemPromptAppendix) {
        this.systemPromptAppendix = systemPromptAppendix;
    }

    public Double getTemperature() {
        return temperature;
    }

    public String getModel() {
        return model;
    }

    public String getMultiModalModel() {
        return multiModalModel;
    }

    public void setMultiModalModel(String multiModalModel) {
        this.multiModalModel = multiModalModel;
    }

    public LLMProvider getLLMProvider() {
        return llmProvider;
    }

    public void setTurnRunner(TurnRunner turnRunner) {
        this.turnRunner = turnRunner;
    }

    public Compression getCompression() {
        return compression;
    }

    public TodoCompletionGuard getTodoCompletionGuard() {
        return todoCompletionGuard;
    }

    public List<CompletionGuard> getCompletionGuards() {
        return completionGuards;
    }

    public boolean hasStructuredOrOutcomeGuard() {
        return responseFormat != null || completionGuards.stream().anyMatch(CompletionGuard::requiresBufferedOutput);
    }

    public void setAuthenticated(boolean authenticated) {
        this.authenticated = authenticated;
    }

    public void setLlmProvider(LLMProvider llmProvider) {
        this.llmProvider = llmProvider;
    }

    public List<SubAgentToolCall> getSubAgents() {
        return subAgents;
    }

    public boolean hasSubAgents() {
        return subAgents != null && !subAgents.isEmpty();
    }

    public SubAgentToolCall toSubAgentToolCall() {
        return SubAgentToolCall.builder().subAgent(this).build();
    }

    public SubAgentToolCall toSubAgentToolCall(Class<?>... classes) {
        return SubAgentToolCall.builder().subAgent(this, classes).build();
    }

    public void addTools(List<ToolCall> tools) {
        if (tools == null || tools.isEmpty() || toolRegistry == null) {
            logger.warn("No tools to register");
            return;
        }
        for (var tc : tools) {
            toolRegistry.registerProvider(ListToolProvider.of(tc.getName(), List.of(tc)));
        }
    }

    public void injectUserMessage(String content) {
        addMessage(Message.of(RoleType.USER, content));
    }

    public void injectApprovalDeniedMarker(ToolCallDeniedException denied) {
        AgentInterruptionHandler.injectApprovalDeniedMarker(this, denied);
    }

    // restore prior conversation messages on session rebuild — only user/assistant text, skip thinking/tools
    public void restoreHistory(List<Message> messages) {
        if (messages == null || messages.isEmpty()) return;

        if (AgentInterruptionHandler.isInterruptionMarker(messages.getLast())) {
            logger.debug("detected persisted interruption marker in history");
        }

        addMessages(messages);
    }

    public AgentFootprint footprint() {
        return AgentFootprintCalculator.calculate(getMessages(), getHistory());
    }

    /**
     * Session retention: bounds the inline images the live conversation keeps. A request budget cannot
     * do this because it treats the newest attachment set as untouchable, while an idle session would
     * hold that set (and every older one) forever. Runs before each model call and when a turn ends.
     */
    public void applyRetentionBudget() {
        applyRetentionBudget(InlineImagePruner.DEFAULT_RETENTION_MAX_INLINE_CHARS);
    }

    public void applyRetentionBudget(long maxInlineChars) {
        var messages = LiveMessages.snapshot(getMessages());
        var pruned = InlineImagePruner.pruneForRetention(messages, InlineImagePruner.DEFAULT_MAX_IMAGES,
                InlineImagePruner.DEFAULT_MAX_BYTES, maxInlineChars);
        if (pruned.prunedCount() == 0) return;
        LiveMessages.replaceFirst(getMessages(), messages.size(), pruned.messages());
    }

    /**
     * Resumes the turn loop for a message injected by the runtime — an async task notification or a
     * background completion — traced as a turn of its own: without the agent span the continuation's LLM
     * and tool spans become orphan traces with no session, so the work after a task finishes disappears
     * from the session's trace view.
     */
    public String continueWithInjectedMessage() {
        if (turnRunner != null) return ExternalTurn.answer(this, AgentHelper.lastUserMessageText(getMessages()));
        var activeTracer = (AgentTracer) getTracer();
        if (activeTracer == null) {
            return runTurnsLoop(AgentHelper.lastUserMessageText(getMessages()), (m, t) -> ModelGateway.handLLM(this, m, t));
        }
        var context = AgentTurnTracing.start(this, AgentHelper.lastUserMessageText(getMessages()));

        return activeTracer.traceAgentExecution(context, () -> {
            var result = runTurnsLoop(AgentHelper.lastUserMessageText(getMessages()), (m, t) -> ModelGateway.handLLM(this, m, t));
            AgentTurnTracing.complete(this, context);
            return result;
        }, this::isCancelled);
    }

    public void cancel() {
        AgentInterruptionHandler.cancel(this);
    }

    public void cancel(CancelReason reason) {
        AgentInterruptionHandler.cancel(this, reason);
    }

    /**
     * Injects the interruption marker with the given reason and persists the session,
     * without cancelling the root token. Used when a turn is cancelled via its turn
     * token (e.g. CLI ESC) so the interrupted turn survives process death.
     */
    public void persistInterruption(CancelReason reason) {
        AgentInterruptionHandler.persistInterruption(this, reason);
    }

    public CancellationToken getCancellationToken() {
        return AgentInterruptionHandler.getCancellationToken(this);
    }

    public void resetCancellation() {
        AgentInterruptionHandler.getCancellationToken(this).reset();
    }

    public boolean isCancelled() {
        return getExecutionContext().isCancelled();
    }

    private void normalizeMessages() {
        MessageNormalizer.normalize(this);
    }

    @Override
    public ExecutionContext getExecutionContext() {
        var context = super.getExecutionContext();
        if (context.getCancellationToken() == null) {
            context.setCancellationToken(AgentInterruptionHandler.getCancellationToken(this));
        }
        context.setLlmProvider(llmProvider);
        context.setModel(model);
        context.setMultiModalModel(multiModalModel);
        context.setVisionNative(resolveContextVisionNative());
        context.setStreamingCallback(getStreamingCallback());
        context.setLifecycles(agentLifecycles);
        context.setToolRegistry(toolRegistry);
        context.setParentMessagesSupplier(() -> LiveMessages.snapshot(getMessages()));
        return context;
    }

    // null registry/config only happens with hand-built providers (e.g. mocks); default to legacy native behavior
    private boolean resolveContextVisionNative() {
        if (preferCaptionPath) return false;
        var registry = llmProvider == null ? null : llmProvider.getModalityRegistry();
        if (registry == null) return true;
        var effectiveModel = model != null ? model : llmProvider.config == null ? null : llmProvider.config.getModel();
        return AgentHelper.resolveVisionNative(effectiveModel, registry);
    }

    private record TurnOutcome(List<Message> messages,
                               int nextLengthContinuations,
                               boolean continuingTruncatedText,
                               boolean stopAfterLengthCap,
                               boolean lengthCapReached) {
    }
}
