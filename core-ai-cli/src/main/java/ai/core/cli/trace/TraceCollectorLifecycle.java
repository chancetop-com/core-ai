package ai.core.cli.trace;

import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Usage;
import ai.core.tool.ToolCallResult;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Streams LLM/TOOL spans as they complete and uploads the root AGENT span alone at turn end.
 *
 * <p>The turn end batch must stay tiny: long turns used to replay every span in one request, and a
 * several-MB final regularly exceeded the client timeout or the server's 10MB body cap, so the root
 * span (and with it the trace status) was lost and the trace was later marked "run interrupted".
 *
 * <p>V1: single-agent sequential nesting. parentSpanId is populated so the server schema is V2-ready.
 *
 * <p>Every turn is gated by {@link PlatformTraceGate} before anything is uploaded: the platform stores only
 * the calls it mediated, so a turn served by a direct provider emits nothing at all.
 *
 * @author Xander
 */
public class TraceCollectorLifecycle extends AbstractLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(TraceCollectorLifecycle.class);
    private static final String SERVICE_NAME = "core-ai-cli";
    private static final String SERVICE_VERSION = "1";
    private static final String ENVIRONMENT = "cli";
    private static final String ROOT_SPAN_NAME = "cli turn";
    private static final int MAX_FIELD_LEN = 100_000;
    private static final ThreadLocal<TurnState> TURN = new ThreadLocal<>();

    // Telemetry must never break the agent turn: isolate every hook body. Catch Throwable because
    // JsonUtil.toJson throws Error on null and the lifecycle dispatch in Agent has no try/catch.
    private static void safe(Runnable body) {
        try {
            body.run();
        } catch (Throwable t) {
            LOGGER.warn("trace collection hook failed, skipping", t);
        }
    }

    private static String toolKey(FunctionCall call) {
        if (call == null) return "tool";
        if (call.id != null) return call.id;
        return call.function != null ? call.function.name : "tool";
    }

    private static String truncate(String value) {
        if (value == null) return null;
        return value.length() <= MAX_FIELD_LEN ? value : value.substring(0, MAX_FIELD_LEN);
    }

    private static String hex32() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String hex16() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static void mark(ExecutionContext context, boolean suppressed) {
        if (context == null) return;
        context.getCustomVariables().put(PlatformTraceGate.SUPPRESSED_KEY, suppressed);
    }

    private static void logSuppression(TurnDecision decision) {
        if (decision.unexpected()) LOGGER.warn("trace upload suppressed: {}", decision.reason());
        else LOGGER.info("trace upload suppressed: {}", decision.reason());
    }

    private final TraceUploader uploader;
    private final String clientType;
    private final PlatformTraceGate gate;

    public TraceCollectorLifecycle(TraceUploader uploader, String clientType, PlatformTraceGate gate) {
        this.uploader = uploader;
        this.clientType = clientType;
        this.gate = gate;
    }

    @Override
    public void beforeAgentRun(AtomicReference<String> query, ExecutionContext executionContext) {
        safe(() -> {
            // Node.aroundExecute does not catch Error, so a turn that dies on an Error leaves the previous
            // turn's state on this long-lived thread; a suppressed turn must not inherit it and append its
            // spans to that trace.
            TURN.remove();
            var decision = decideAndMark(executionContext);
            if (decision.suppressed()) {
                logSuppression(decision);
                return;
            }
            var state = new TurnState();
            state.traceId = hex32();
            state.rootSpanId = hex16();
            state.currentLlmSpanId = state.rootSpanId;
            state.startedAtMs = System.currentTimeMillis();
            state.input = truncate(query != null ? query.get() : null);
            TURN.set(state);
            var start = new CliTraceStart();
            start.traceId = state.traceId;
            start.name = ROOT_SPAN_NAME;
            start.input = state.input;
            start.startedAtEpochMs = state.startedAtMs;
            start.serviceName = SERVICE_NAME;
            start.serviceVersion = SERVICE_VERSION;
            start.environment = ENVIRONMENT;
            start.clientType = clientType;
            uploader.start(start);
        });
    }

    @Override
    public void beforeModel(CompletionRequest req, ExecutionContext ctx) {
        safe(() -> {
            var state = TURN.get();
            if (state == null) {
                refreshContinuationDecision(ctx);
                return;
            }
            state.llmStartMs = System.currentTimeMillis();
        });
    }

    /**
     * A runtime-injected continuation turn bypasses beforeAgentRun, so a subagent it spawns would otherwise
     * inherit the previous user turn's flag. ModelGateway still calls beforeModel on that path, which is
     * early enough: no tool can have run yet.
     */
    private void refreshContinuationDecision(ExecutionContext ctx) {
        if (ctx == null || ctx.getTaskId() != null) return;
        var previous = ctx.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY);
        var decision = decideAndMark(ctx);
        if (!Objects.equals(previous, decision.suppressed())) {
            LOGGER.warn("trace upload decision changed on a continuation turn: {} -> {} ({})",
                    previous, decision.suppressed(), decision.reason());
        }
    }

    /**
     * Resolves this turn's suppression and always overwrites the context flag, so a subagent reading the
     * snapshot inherits this turn's decision instead of a stale one from the reused root context.
     */
    private TurnDecision decideAndMark(ExecutionContext context) {
        boolean isRoot = context == null || context.getTaskId() == null;
        if (!isRoot && Boolean.TRUE.equals(context.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY))) {
            mark(context, true);
            return new TurnDecision(true, "parent turn already suppressed", false);
        }
        var decision = gate.decide(context);
        mark(context, !decision.allowed());
        return new TurnDecision(!decision.allowed(), decision.reason(), decision.unexpected());
    }

    @Override
    public void afterModel(CompletionRequest req, CompletionResponse resp, ExecutionContext ctx) {
        safe(() -> {
            var state = TURN.get();
            if (state == null) return;
            var now = System.currentTimeMillis();
            var span = new CliTraceSpan();
            span.traceId = state.traceId;
            span.spanId = hex16();
            span.parentSpanId = state.rootSpanId;
            span.name = "llm";
            span.type = "LLM";
            span.model = req != null ? req.model : null;
            // the upstream reports the model that actually answered; it differs from the alias when
            // the server-side gateway failed over to another model
            span.resolvedModel = resp != null ? resp.model : null;
            span.input = req != null && req.messages != null ? truncate(JsonUtil.toJson(req.messages)) : null;
            span.output = resp != null && resp.choices != null ? truncate(JsonUtil.toJson(resp.choices)) : null;
            span.ttftMs = resp != null ? resp.ttftMs : null;
            span.firstContentMs = resp != null ? resp.firstContentMs : null;
            span.attributes = requestIds(resp);
            applyUsage(span, resp != null ? resp.usage : null);
            span.status = "OK";
            var start = state.llmStartMs > 0 ? state.llmStartMs : now;
            span.startedAtEpochMs = start;
            span.completedAtEpochMs = now;
            span.durationMs = now - start;
            state.currentLlmSpanId = span.spanId;
            uploader.span(span);
        });
    }

    @Override
    public void beforeTool(FunctionCall functionCall, ExecutionContext ctx) {
        safe(() -> {
            var state = TURN.get();
            if (state == null) return;
            state.toolStartMs.put(toolKey(functionCall), System.currentTimeMillis());
        });
    }

    @Override
    public void afterTool(FunctionCall functionCall, ExecutionContext ctx, ToolCallResult result) {
        safe(() -> {
            var state = TURN.get();
            if (state == null) return;
            var now = System.currentTimeMillis();
            var start = state.toolStartMs.getOrDefault(toolKey(functionCall), now);
            var span = new CliTraceSpan();
            span.traceId = state.traceId;
            span.spanId = hex16();
            span.parentSpanId = state.currentLlmSpanId;
            span.name = functionCall != null && functionCall.function != null ? functionCall.function.name : "tool";
            span.type = "TOOL";
            span.input = functionCall != null && functionCall.function != null ? truncate(functionCall.function.arguments) : null;
            span.output = result != null ? truncate(result.getResult()) : null;
            // A tool that ran and reported a negative result (missing path, invalid argument) is part of
            // the agent loop, not a failed turn; only a call that could not run at all is an error.
            span.status = result == null || !result.isFailed() ? "OK"
                : result.isHardFailure() ? "ERROR" : "WARNING";
            span.startedAtEpochMs = start;
            span.completedAtEpochMs = now;
            span.durationMs = now - start;
            uploader.span(span);
        });
    }

    @Override
    public void afterAgentRun(String query, AtomicReference<String> result, ExecutionContext ctx) {
        safe(() -> finish("OK", result != null ? result.get() : null));
    }

    @Override
    public void afterAgentFailed(String query, ExecutionContext ctx, Exception exception) {
        safe(() -> finish("ERROR", exception != null ? exception.getMessage() : "error"));
    }

    private void finish(String status, String output) {
        var state = TURN.get();
        if (state == null) return;
        TURN.remove();
        var now = System.currentTimeMillis();
        var root = new CliTraceSpan();
        root.traceId = state.traceId;
        root.spanId = state.rootSpanId;
        root.parentSpanId = null;
        root.name = ROOT_SPAN_NAME;
        root.type = "AGENT";
        root.input = truncate(state.input);
        root.output = truncate(output);
        root.status = status;
        root.durationMs = now - state.startedAtMs;
        root.startedAtEpochMs = state.startedAtMs;
        root.completedAtEpochMs = now;

        var request = new CliTraceRequest();
        request.serviceName = SERVICE_NAME;
        request.serviceVersion = SERVICE_VERSION;
        request.environment = ENVIRONMENT;
        request.clientType = clientType;
        request.spans = List.of(root);
        uploader.upload(request);
    }

    private void applyUsage(CliTraceSpan span, Usage usage) {
        if (usage == null) return;
        span.inputTokens = (long) usage.getPromptTokens();
        span.outputTokens = (long) usage.getCompletionTokens();
        var details = usage.getPromptTokensDetails();
        span.cachedTokens = details != null ? (long) details.cachedTokens : 0L;
        var completionDetails = usage.getCompletionTokensDetails();
        span.reasoningTokens = completionDetails != null ? (long) completionDetails.reasoningTokens : 0L;
    }

    // The provider's response id and request id are the handles its support team asks for; keep them on
    // the span so a slow or failed call can be traced back without asking the user for a timestamp.
    private static Map<String, String> requestIds(CompletionResponse resp) {
        if (resp == null) return null;
        var attributes = new LinkedHashMap<String, String>();
        if (resp.responseId != null) attributes.put("gen_ai.response.id", resp.responseId);
        if (resp.providerRequestId != null) attributes.put("provider.request_id", resp.providerRequestId);
        return attributes.isEmpty() ? null : attributes;
    }

    private record TurnDecision(boolean suppressed, String reason, boolean unexpected) {
    }

    // Mutable per-turn state. Each thread (main agent or sub-agent) has an independent turn via
    // ThreadLocal — when a sub-agent runs on a worker thread, it creates its own turn without
    // clobbering the parent thread's state. currentLlmSpanId points at the most recent LLM span so
    // tool spans nest under the call that triggered them.
    private static final class TurnState {
        String traceId;
        String rootSpanId;
        volatile String currentLlmSpanId;
        volatile long llmStartMs;
        long startedAtMs;
        String input;
        final Map<String, Long> toolStartMs = new ConcurrentHashMap<>();
    }
}
