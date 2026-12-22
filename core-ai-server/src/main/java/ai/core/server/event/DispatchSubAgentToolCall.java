package ai.core.server.event;

import ai.core.agent.ExecutionContext;
import ai.core.event.EventTriggerPrompt;
import ai.core.server.domain.AgentDefinition;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallParameterType;
import ai.core.tool.ToolCallResult;

import java.util.List;

/**
 * Asynchronous-only dispatch tool generated for subagents mounted in dispatch mode. Launches a
 * detached {@code AgentRun}, binds an {@code agent.run.ended} subscription, and returns immediately.
 *
 * @author stephen
 */
public final class DispatchSubAgentToolCall extends ToolCall {
    private static final String QUERY_PARAM = "query";

    public static DispatchSubAgentToolCall create(String toolName,
                                                  AgentDefinition parentDefinition,
                                                  AgentDefinition targetDefinition,
                                                  String ownerUserId,
                                                  DetachedAgentInvocationService invocationService) {
        var description = buildDescription(targetDefinition);
        var queryParam = ToolCallParameter.builder()
                .name(QUERY_PARAM)
                .description("The task or instructions to dispatch to the agent.")
                .type(ToolCallParameterType.STRING)
                .required(Boolean.TRUE)
                .build();
        var tool = new DispatchSubAgentToolCall(parentDefinition, targetDefinition, ownerUserId, invocationService);
        tool.setName(toolName);
        tool.setDescription(description);
        tool.setParameters(List.of(queryParam));
        return tool;
    }

    private static String buildDescription(AgentDefinition target) {
        var name = target.name != null && !target.name.isBlank() ? target.name : target.id;
        var base = "Dispatch a long-running job to " + name
                + "; returns immediately with a run id; you will be notified automatically when it completes. Do not poll.";
        if (target.description != null && !target.description.isBlank()) {
            return base + " Agent description: " + target.description;
        }
        return base;
    }

    private final AgentDefinition parentDefinition;
    private final AgentDefinition targetDefinition;
    private final String ownerUserId;
    private final DetachedAgentInvocationService invocationService;

    private DispatchSubAgentToolCall(AgentDefinition parentDefinition,
                                     AgentDefinition targetDefinition,
                                     String ownerUserId,
                                     DetachedAgentInvocationService invocationService) {
        this.parentDefinition = parentDefinition;
        this.targetDefinition = targetDefinition;
        this.ownerUserId = ownerUserId;
        this.invocationService = invocationService;
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return ToolCallResult.failed("dispatch tool requires a session execution context");
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        if (invocationService == null) {
            return ToolCallResult.hardFailed("detached agent invocation service is not configured");
        }
        if (context == null || context.getSessionId() == null || context.getSessionId().isBlank()
                || context.getSessionId().startsWith("run:") || context.isSubagent()) {
            return ToolCallResult.failed("dispatch tool can only be invoked from a top-level session");
        }
        var args = parseArguments(arguments);
        var query = getStringValue(args, QUERY_PARAM);
        if (query == null || query.isBlank()) {
            return ToolCallResult.failed("missing required parameter: query");
        }
        var effectiveOwner = ownerUserId != null && !ownerUserId.isBlank() ? ownerUserId : context.getUserId();
        var request = DetachedAgentInvocationService.LaunchRequest.ofSession(
                parentDefinition, targetDefinition.id, query, effectiveOwner, context.getSessionId());
        var result = invocationService.launch(request);
        var targetName = EventTriggerPrompt.escapeXml(targetDefinition.name != null ? targetDefinition.name : targetDefinition.id);
        var xml = "<detached-invocation run-id=\"" + EventTriggerPrompt.escapeXml(result.runId())
                + "\" subscription-id=\"" + EventTriggerPrompt.escapeXml(result.subscriptionId())
                + "\" agent-name=\"" + targetName + "\">"
                + "Job dispatched asynchronously. Do not poll; you will receive an event notification when this run ends."
                + "</detached-invocation>";
        return ToolCallResult.asyncLaunched(result.runId(), xml);
    }

    @Override
    public boolean isSubAgent() {
        return true;
    }
}
