package ai.core.server.run;

import ai.core.api.server.run.LLMCallRequest;
import ai.core.sandbox.Sandbox;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.ChannelTarget;

import java.util.List;
import java.util.Map;

/**
 * Parameters of one asynchronous run execution on {@link AgentRunner}'s pool.
 *
 * @author stephen
 */
record ExecuteAsyncParams(AgentRun runEntity, AgentDefinition definition, Sandbox sandbox,
                          Map<String, Object> resolvedVariables, WorkflowTraceContext traceContext,
                          ChannelTarget channel, boolean staged, List<LLMCallRequest.Attachment> attachments) {
}