package ai.core.server.run;

import ai.core.api.server.run.LLMCallRequest;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.ChannelTarget;
import ai.core.server.domain.TriggerType;

import java.util.List;
import java.util.Map;

/**
 * Parameters of one run submission to {@link AgentRunner}.
 *
 * @author stephen
 */
record RunParams(AgentDefinition definition, String input, TriggerType trigger, String callerUserId,
                 String scheduleId, Map<String, String> runtimeVariables, WorkflowRunContext workflowContext,
                 ChannelTarget channel, List<LLMCallRequest.Attachment> attachments) {
}