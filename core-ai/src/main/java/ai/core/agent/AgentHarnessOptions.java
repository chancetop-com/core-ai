package ai.core.agent;

import ai.core.agent.budget.RunBudget;
import ai.core.agent.guard.RunHarnessState;

import java.util.function.Supplier;

/**
 * @author Lim Chen
 */
public record AgentHarnessOptions(boolean decideFailClosed, Supplier<RunBudget> budgetFactory) {
    public static final String TURN_INDEX = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "harness_turn_index";
    public static final String DECISION_FAILURE = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "harness_decision_failure";

    public static AgentHarnessOptions defaults() {
        return new AgentHarnessOptions(false, null);
    }

    public static ExecutionContext forSubAgent(Agent agent, ExecutionContext parent) {
        var ownPolicy = agent.getExecutionContext().getToolApprovalPolicy();
        var hasOwnApprovalPolicy = ownPolicy != null && !ownPolicy.isEmpty();
        var index = parent.getCustomVariable(TURN_INDEX, Integer.class);
        if (!hasOwnApprovalPolicy && (index == null || index == 0) && !RunHarnessState.isDecideFailClosed(parent)
            && parent.getRunBudget() == null && !agent.hasStructuredOrOutcomeGuard()
            && !agent.harnessOptions.decideFailClosed() && agent.harnessOptions.budgetFactory() == null) return parent;
        var child = ExecutionContext.builder().sessionId(parent.getSessionId()).userId(parent.getUserId())
            .caller(parent.getCaller()).taskId(parent.getTaskId()).taskName(parent.getTaskName())
            .parentCallId(parent.getCurrentToolCallId()).customVariables(parent.getCustomVariables())
            .asyncTaskManager(parent.getAsyncTaskManager()).persistenceProvider(parent.getPersistenceProvider())
            .subagentOutputSinkFactory(parent.getSubagentOutputSinkFactory()).backgroundTaskStore(parent.getBackgroundTaskStore())
            .todoStoreFactory(parent.getTodoStoreFactory()).promptSections(parent.getPromptSections())
            .sandbox(parent.getSandbox()).taskManager(parent.getTaskManager()).cancellationToken(parent.getCancellationToken())
            .runBudget(parent.getRunBudget()).waitCapability(parent.getWaitCapability()).build();
        child.setAttachedContents(parent.getAttachedContents());
        child.setMediaProvider(parent.getMediaProvider());
        child.setImageMediaProvider(parent.getImageMediaProvider());
        child.setVideoMediaProvider(parent.getVideoMediaProvider());
        child.setDecisionProvider(parent.getDecisionProvider());
        child.setTokenCostCallback(parent.getTokenCostCallback());
        child.setSubAgentConfigs(parent.getSubAgentConfigs());
        child.setSubagentModelResolver(parent.getSubagentModelResolver());
        child.setSubagentThreads(parent.getSubagentThreads());
        child.setAgentProfileRegistry(parent.getAgentProfileRegistry());
        child.setProcessEnvironment(parent.getProcessEnvironment());
        child.setSkillCapabilities(parent.getSkillCapabilities());
        if (parent.isSkillCapabilityScopeActive()) child.activateSkillCapabilityScope();
        child.setWaitEventListener(parent.getWaitEventListener());
        child.setToolApprovalPolicy(ownPolicy != null ? ownPolicy : parent.getToolApprovalPolicy());
        child.setPermissionMode(parent.getPermissionMode());
        return child;
    }
}
