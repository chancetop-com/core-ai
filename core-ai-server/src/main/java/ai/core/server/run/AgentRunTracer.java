package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.NodeStatus;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.TriggerType;
import ai.core.telemetry.TelemetryConfig;
import ai.core.telemetry.TracePayloadPolicy;
import ai.core.tool.approval.ApprovalResumeInput;
import core.framework.inject.Inject;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;

import java.util.List;
import java.util.Locale;

/**
 * Tracing infrastructure for agent runs — span creation, workflow trace attribute propagation,
 * and run-to-trace-id linkage.
 *
 * @author stephen
 */
public class AgentRunTracer {
    static final AttributeKey<String> LANGFUSE_OBSERVATION_TYPE = AttributeKey.stringKey("langfuse.observation.type");
    static final AttributeKey<String> GEN_AI_OPERATION_NAME = AttributeKey.stringKey("gen_ai.operation.name");
    static final AttributeKey<String> GEN_AI_AGENT_NAME = AttributeKey.stringKey("gen_ai.agent.name");
    static final AttributeKey<String> GEN_AI_AGENT_ID = AttributeKey.stringKey("gen_ai.agent.id");
    static final AttributeKey<Long> INPUT_LENGTH = AttributeKey.longKey("core_ai.input_length");
    static final AttributeKey<Long> OUTPUT_LENGTH = AttributeKey.longKey("core_ai.output_length");
    static final AttributeKey<String> AGENT_STATUS = AttributeKey.stringKey("agent.status");
    static final AttributeKey<String> SESSION_ID = AttributeKey.stringKey("session.id");
    static final AttributeKey<String> USER_ID = AttributeKey.stringKey("user.id");
    static final AttributeKey<String> CLIENT_TYPE = AttributeKey.stringKey("client.type");
    static final AttributeKey<String> CORE_AI_RUN_ID = AttributeKey.stringKey("core_ai.run_id");
    static final AttributeKey<String> CORE_AI_SCHEDULE_ID = AttributeKey.stringKey("core_ai.schedule_id");
    static final AttributeKey<String> CORE_AI_WORKFLOW_ID = AttributeKey.stringKey("core_ai.workflow_id");
    static final AttributeKey<String> CORE_AI_WORKFLOW_RUN_ID = AttributeKey.stringKey("core_ai.workflow_run_id");
    static final AttributeKey<String> CORE_AI_WORKFLOW_NODE_ID = AttributeKey.stringKey("core_ai.workflow_node_id");
    static final AttributeKey<String> CORE_AI_WORKFLOW_NODE_TYPE = AttributeKey.stringKey("core_ai.workflow_node_type");
    static final AttributeKey<Boolean> CORE_AI_CANCELLED = AttributeKey.booleanKey("core_ai.cancelled");
    static final AttributeKey<String> CORE_AI_CANCEL_REASON = AttributeKey.stringKey("core_ai.cancel.reason");
    static final AttributeKey<String> CORE_AI_APPROVAL_ID = AttributeKey.stringKey("core_ai.approval_id");
    static final AttributeKey<String> CORE_AI_APPROVAL_TOOL = AttributeKey.stringKey("core_ai.approval_tool");

    static String[] currentSpanIds() {
        var ctx = Span.current().getSpanContext();
        if (!ctx.isValid()) return new String[]{null, null};
        return new String[]{ctx.getTraceId(), ctx.getSpanId()};
    }

    static TriggerType triggerFor(AgentRun runEntity) {
        return runEntity.triggeredBy != null ? runEntity.triggeredBy : TriggerType.MANUAL;
    }

    static String traceSource(TriggerType trigger) {
        return switch (trigger) {
            case SCHEDULE -> "scheduled";
            case WEBHOOK, API, MANUAL -> "api";
            case WORKFLOW -> "workflow";
            case SUBSCRIPTION -> "subscription";
            case SUBAGENT -> "subagent";
        };
    }

    @Inject
    TelemetryConfig telemetryConfig;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    ApiUserQuotaService apiUserQuotaService;

    String runAgentWithTrace(AgentRun runEntity, AgentDefinition definition, Agent agent,
                            WorkflowTraceContext traceContext) {
        return runWithTrace(runEntity, definition, traceContext, "agent.run", span -> {
            var output = agent.run(runEntity.input);
            recordAgentSpanOutcome(span, agent, output);
            return output;
        });
    }

    String resumeAgentWithTrace(AgentRun runEntity, AgentDefinition definition, Agent agent,
                                ApprovalResumeInput resumeInput, String parentTraceId, String parentSpanId) {
        var spanBuilder = buildAgentSpan(runEntity, definition, null, "agent.run.resume");
        if (resumeInput != null && resumeInput.approvalId() != null) {
            spanBuilder.setAttribute(CORE_AI_APPROVAL_ID, resumeInput.approvalId());
        }
        if (parentTraceId != null && parentSpanId != null && !parentTraceId.isBlank() && !parentSpanId.isBlank()) {
            var linked = SpanContext.createFromRemoteParent(parentTraceId, parentSpanId,
                    TraceFlags.getSampled(), TraceState.getDefault());
            if (linked.isValid()) spanBuilder.addLink(linked);
        }
        var span = spanBuilder.startSpan();
        try (var _ = span.makeCurrent();
             var _ = TracePayloadPolicy.metadataOnly()) {
            var output = agent.resumeFromApproval(resumeInput);
            recordAgentSpanOutcome(span, agent, output);
            return output;
        } catch (Exception e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    private void recordAgentSpanOutcome(Span span, Agent agent, String output) {
        if (output != null) span.setAttribute(OUTPUT_LENGTH, (long) output.length());
        if (agent.getNodeStatus() != null) {
            span.setAttribute(AGENT_STATUS, agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL
                    ? "WAITING_APPROVAL" : agent.getNodeStatus().name());
        }
        var pause = agent.getExecutionContext() != null ? agent.getExecutionContext().getPauseState() : null;
        if (pause != null && pause.getPendingApproval() != null) {
            span.setAttribute(CORE_AI_APPROVAL_TOOL, pause.getPendingApproval().toolName());
        }
        if (agent.isCancelled()) {
            span.setAttribute(CORE_AI_CANCELLED, Boolean.TRUE);
            var reason = agent.getCancellationToken().getReason();
            if (reason != null) span.setAttribute(CORE_AI_CANCEL_REASON, reason.name().toLowerCase(Locale.ENGLISH));
            span.setAttribute(AGENT_STATUS, "CANCELLED");
        }
    }

    LLMCallExecutor.Result runLLMCallWithTrace(AgentRun runEntity, AgentDefinition definition,
                              WorkflowTraceContext traceContext, LLMCallExecutor llmCallExecutor,
                              List<LLMCallRequest.Attachment> attachments) {
        return runLLMCallWithTrace(runEntity, definition, traceContext, llmCallExecutor, attachments, null);
    }

    LLMCallExecutor.Result runLLMCallWithTrace(AgentRun runEntity, AgentDefinition definition,
                              WorkflowTraceContext traceContext, LLMCallExecutor llmCallExecutor,
                              List<LLMCallRequest.Attachment> attachments, Integer timeoutOverrideSeconds) {
        return runWithTrace(runEntity, definition, traceContext, "llm_call.run", span -> {
            var result = timeoutOverrideSeconds == null
                    ? llmCallExecutor.execute(definition, runEntity.input, attachments)
                    : llmCallExecutor.execute(definition, runEntity.input, attachments, timeoutOverrideSeconds);
            if (result.output() != null) span.setAttribute(OUTPUT_LENGTH, (long) result.output().length());
            // LLM_CALL runs bypass the agent node tree, so token usage never reaches the
            // ExecutionContext quota callback — meter the run initiator here instead
            apiUserQuotaService.recordUsage(runEntity.userId, result.inputTokens(), result.outputTokens());
            return result;
        });
    }

    <T> T runDirectLLMCallWithTrace(String source, String callerUserId, AgentDefinition definition, TraceCallable<T> callable) {
        var spanBuilder = telemetryConfig.getOpenTelemetry().getTracer("core-ai-server", "1.0.0")
                .spanBuilder("llm_call.call")
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(LANGFUSE_OBSERVATION_TYPE, "agent")
                .setAttribute(GEN_AI_OPERATION_NAME, "agent")
                .setAttribute(CLIENT_TYPE, source);
        if (definition.id != null) spanBuilder.setAttribute(GEN_AI_AGENT_ID, definition.id);
        if (definition.name != null) spanBuilder.setAttribute(GEN_AI_AGENT_NAME, definition.name);
        if (callerUserId != null) spanBuilder.setAttribute(USER_ID, callerUserId);
        var span = spanBuilder.startSpan();
        try (var _ = span.makeCurrent();
             var _ = TracePayloadPolicy.metadataOnly()) {
            return callable.call(span);
        } catch (Exception e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    <T> T runWithTrace(AgentRun runEntity, AgentDefinition definition, WorkflowTraceContext traceContext,
                       String spanName, TraceCallable<T> callable) {
        var span = buildAgentSpan(runEntity, definition, traceContext, spanName).startSpan();
        var spanContext = span.getSpanContext();
        if (spanContext.isValid()) {
            setRunTraceId(runEntity, spanContext.getTraceId());
        }
        if (runEntity.scheduleId != null) span.setAttribute(CORE_AI_SCHEDULE_ID, runEntity.scheduleId);
        if (runEntity.input != null) span.setAttribute(INPUT_LENGTH, (long) runEntity.input.length());
        try (var _ = span.makeCurrent();
             var _ = TracePayloadPolicy.metadataOnly()) {
            return callable.call(span);
        } catch (Exception e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    private SpanBuilder buildAgentSpan(AgentRun runEntity, AgentDefinition definition,
                                       WorkflowTraceContext traceContext, String spanName) {
        var spanBuilder = telemetryConfig.getOpenTelemetry().getTracer("core-ai-server", "1.0.0")
                .spanBuilder(spanName)
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(LANGFUSE_OBSERVATION_TYPE, "agent")
                .setAttribute(GEN_AI_OPERATION_NAME, "agent")
                .setAttribute(SESSION_ID, "run:" + runEntity.id)
                .setAttribute(CLIENT_TYPE, traceSource(triggerFor(runEntity)))
                .setAttribute(CORE_AI_RUN_ID, runEntity.id);
        addWorkflowTraceAttributes(spanBuilder, traceContext);
        if (runEntity.requestKeyHash != null) spanBuilder.setAttribute("core_ai.idempotency_key_hash", runEntity.requestKeyHash);
        if (definition.id != null) spanBuilder.setAttribute(GEN_AI_AGENT_ID, definition.id);
        if (definition.name != null) spanBuilder.setAttribute(GEN_AI_AGENT_NAME, definition.name);
        if (definition.userId != null) spanBuilder.setAttribute(USER_ID, definition.userId);
        return spanBuilder;
    }

    void addWorkflowTraceAttributes(SpanBuilder spanBuilder, WorkflowTraceContext traceContext) {
        if (traceContext == null) return;
        setSpanAttribute(spanBuilder, CORE_AI_WORKFLOW_ID, traceContext.workflowId());
        setSpanAttribute(spanBuilder, CORE_AI_WORKFLOW_RUN_ID, traceContext.workflowRunId());
        setSpanAttribute(spanBuilder, CORE_AI_WORKFLOW_NODE_ID, traceContext.workflowNodeId());
        setSpanAttribute(spanBuilder, CORE_AI_WORKFLOW_NODE_TYPE, traceContext.workflowNodeType());
    }

    private void setSpanAttribute(SpanBuilder spanBuilder, AttributeKey<String> key, String value) {
        if (value != null && !value.isBlank()) spanBuilder.setAttribute(key, value);
    }

    private void setRunTraceId(AgentRun runEntity, String traceId) {
        if (traceId == null || traceId.isBlank()) return;
        runEntity.traceId = traceId;
        agentRunStore.claimTraceId(runEntity.id, traceId);
    }
}

