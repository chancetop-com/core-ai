package ai.core.cli.trace;

import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TraceCollectorLifecycleTest {

    private static final String PLATFORM_ENDPOINT = "https://platform.example.com/api/cli/v1";
    private static final String DIRECT_ENDPOINT = "https://api.deepseek.com/v1";

    private static PlatformTraceGate platformGate() {
        return new PlatformTraceGate(() -> PLATFORM_ENDPOINT, PLATFORM_ENDPOINT);
    }

    private static ExecutionContext context(String endpoint) {
        var context = ExecutionContext.builder().build();
        context.setLlmProvider(new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), endpoint, "k"));
        return context;
    }

    private static ExecutionContext platformContext() {
        return context(PLATFORM_ENDPOINT);
    }

    private static ExecutionContext directContext() {
        return context(DIRECT_ENDPOINT);
    }

    /** A subagent context as TaskTool builds it: its own taskId plus a snapshot of the parent's custom variables. */
    private static ExecutionContext subagentContext(ExecutionContext parent, String endpoint) {
        var context = ExecutionContext.builder()
                .taskId("task-1")
                .customVariables(parent.getCustomVariables())
                .build();
        context.setLlmProvider(new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), endpoint, "k"));
        return context;
    }

    /** TaskTool runs a subagent on its own thread, which is what keeps the per-turn state independent. */
    private static void runSubagentTurn(Runnable turn) {
        var thread = new Thread(turn);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private CliTraceRequest captured;

    @Test
    void uploaderSerializesViaReflectionFreeMap() {
        // Guards the wire contract: HttpTraceUploader.toMap must emit the exact server field names,
        // and the result must serialize without per-class reflection (native-image safety).
        var s = new CliTraceSpan();
        s.traceId = "t1";
        s.spanId = "s1";
        s.parentSpanId = null;
        s.type = "LLM";
        s.inputTokens = 10L;
        s.startedAtEpochMs = 5L;
        var req = new CliTraceRequest();
        req.serviceName = "core-ai-cli";
        req.clientType = "desktop";
        req.spans = List.of(s);

        var map = HttpTraceUploader.toMap(req);
        assertEquals("core-ai-cli", map.get("serviceName"));
        assertEquals("desktop", map.get("clientType"));
        var spans = (List<?>) map.get("spans");
        assertEquals(1, spans.size());
        var sm = (Map<?, ?>) spans.get(0);
        assertEquals("t1", sm.get("traceId"));
        assertEquals("LLM", sm.get("type"));
        assertEquals(10L, sm.get("inputTokens"));
        assertEquals(5L, sm.get("startedAtEpochMs"));

        var json = ai.core.utils.JsonUtil.toJson(map);
        assertTrue(json.contains("\"traceId\":\"t1\""));
        assertTrue(json.contains("\"inputTokens\":10"));
        assertTrue(json.contains("\"clientType\":\"desktop\""));
    }

    @Test
    void uploadCarriesDeclaredClientType() {
        var lifecycle = new TraceCollectorLifecycle(req -> this.captured = req, "desktop", platformGate());
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        assertNotNull(captured);
        assertEquals("desktop", captured.clientType, "desktop sessions must not be attributed to the CLI");
    }

    @Test
    void buildsNestedSpanTreeForOneTurn() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        lifecycle.beforeAgentRun(new AtomicReference<>("hello"), platformContext());

        var request = CompletionRequest.of(new ArrayList<>(), null, 0.8, "gpt-4o", "agent");
        var usage = new Usage(10, 5, 15);
        var response = CompletionResponse.of(List.of(), usage);
        lifecycle.afterModel(request, response, null);

        var call = FunctionCall.of("call-1", "function", "read_file", "{\"path\":\"x\"}");
        lifecycle.beforeTool(call, null);
        lifecycle.afterTool(call, null, ToolCallResult.completed("file contents"));

        lifecycle.afterAgentRun("hello", new AtomicReference<>("done"), null);

        assertEquals(1, recorder.uploads.size(), "a final batch should be uploaded at turn end");
        var finalRequest = recorder.uploads.get(0);
        assertEquals("cli", finalRequest.clientType);
        assertEquals(1, finalRequest.spans.size(), "final carries the root span only");
        var root = finalRequest.spans.get(0);
        var llm = recorder.spans.get(0);
        var tool = recorder.spans.get(1);

        assertNull(root.parentSpanId, "root has no parent");
        assertEquals(root.spanId, llm.parentSpanId, "llm nests under root");
        assertEquals(llm.spanId, tool.parentSpanId, "tool nests under its triggering llm call");

        assertEquals("done", root.output);
        assertEquals("OK", root.status);
        assertEquals("gpt-4o", llm.model);
        assertEquals(10L, llm.inputTokens);
        assertEquals(5L, llm.outputTokens);
        assertEquals("read_file", tool.name);
        assertEquals(root.traceId, llm.traceId);
        assertEquals(root.traceId, tool.traceId);
        assertEquals(root.traceId, recorder.starts.get(0).traceId);
    }

    @Test
    void llmSpanRecordsTheModelTheUpstreamReported() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());

        var request = CompletionRequest.of(new ArrayList<>(), null, 0.8, "deepseek-flash", "agent");
        var response = CompletionResponse.of(List.of(), new Usage(10, 5, 15));
        // the server-side gateway failed over and the upstream answered with the fallback model
        response.model = "gpt-6-luna";
        lifecycle.afterModel(request, response, null);
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        var llm = recorder.spans.get(0);
        assertEquals("deepseek-flash", llm.model);
        assertEquals("gpt-6-luna", llm.resolvedModel);

        var req = new CliTraceRequest();
        req.serviceName = "core-ai-cli";
        req.spans = List.of(llm);
        var spanMap = (Map<?, ?>) ((List<?>) HttpTraceUploader.toMap(req).get("spans")).get(0);
        assertEquals("gpt-6-luna", spanMap.get("resolvedModel"));
    }

    @Test
    void marksRootErrorOnFailure() {
        var lifecycle = new TraceCollectorLifecycle(req -> this.captured = req, "cli", platformGate());
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        lifecycle.afterAgentFailed("hi", null, new RuntimeException("boom"));

        assertNotNull(captured);
        var root = captured.spans.get(0);
        assertEquals("AGENT", root.type);
        assertEquals("ERROR", root.status);
    }

    @Test
    void llmSpanSurvivesNullMessagesWithoutBreakingTurn() {
        // req.messages == null must NOT throw out of the hook (JsonUtil.toJson(null) throws Error).
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        var request = CompletionRequest.of(null, null, 0.8, "gpt-4o", "agent");
        lifecycle.afterModel(request, CompletionResponse.of(List.of(), new Usage(1, 1, 2)), null);
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        assertEquals(1, recorder.uploads.size());
        var llm = recorder.spans.get(0);
        assertNull(llm.input, "null messages -> null input, span still recorded");
        assertEquals("gpt-4o", llm.model);
    }

    @Test
    void recoverableToolFailureMarksToolSpanWarning() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        lifecycle.afterModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"),
                CompletionResponse.of(List.of(), new Usage(1, 1, 2)), null);
        var call = FunctionCall.of("c1", "function", "grep_file", "{}");
        lifecycle.beforeTool(call, null);
        lifecycle.afterTool(call, null, ToolCallResult.failed("Error: path does not exist: nope"));
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        var tool = recorder.spans.stream().filter(s -> "TOOL".equals(s.type)).findFirst().orElseThrow();
        assertEquals("WARNING", tool.status, "a missing path is a model-level miss, not a failed turn");
    }

    @Test
    void hardToolFailureMarksToolSpanError() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        lifecycle.afterModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"),
                CompletionResponse.of(List.of(), new Usage(1, 1, 2)), null);
        var call = FunctionCall.of("c1", "function", "bad_tool", "{}");
        lifecycle.beforeTool(call, null);
        lifecycle.afterTool(call, null, ToolCallResult.hardFailed("SANDBOX_UNAVAILABLE: docker is down"));
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        var tool = recorder.spans.stream().filter(s -> "TOOL".equals(s.type)).findFirst().orElseThrow();
        assertEquals("ERROR", tool.status);
    }

    @Test
    void llmSpanCapturesDurationFromBeforeModel() throws InterruptedException {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        var request = CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a");
        lifecycle.beforeModel(request, null);
        Thread.sleep(2);
        lifecycle.afterModel(request, CompletionResponse.of(List.of(), new Usage(1, 1, 2)), null);
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        var llm = recorder.spans.get(0);
        assertNotNull(llm.durationMs);
        assertTrue(llm.durationMs >= 0);
        assertTrue(llm.completedAtEpochMs >= llm.startedAtEpochMs);
        assertTrue(llm.startedAtEpochMs <= llm.completedAtEpochMs);
    }

    @Test
    void multipleToolsNestUnderSameLlmSpan() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        lifecycle.afterModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"),
                CompletionResponse.of(List.of(), new Usage(1, 1, 2)), null);
        var c1 = FunctionCall.of("c1", "function", "t1", "{}");
        var c2 = FunctionCall.of("c2", "function", "t2", "{}");
        lifecycle.beforeTool(c1, null);
        lifecycle.afterTool(c1, null, ToolCallResult.completed("a"));
        lifecycle.beforeTool(c2, null);
        lifecycle.afterTool(c2, null, ToolCallResult.completed("b"));
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        var llm = recorder.spans.get(0);
        var tools = recorder.spans.stream().filter(s -> "TOOL".equals(s.type)).toList();
        assertEquals(2, tools.size());
        assertTrue(tools.stream().allMatch(t -> llm.spanId.equals(t.parentSpanId)),
                "both tools nest under the same triggering llm span");
    }

    @Test
    void beforeAgentRunEmitsStartWithTruncatedInputAndConsistentMetadata() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "desktop", platformGate());
        var longQuery = "q".repeat(120_000);

        lifecycle.beforeAgentRun(new AtomicReference<>(longQuery), platformContext());

        assertEquals(1, recorder.starts.size());
        assertTrue(recorder.spans.isEmpty());
        assertTrue(recorder.uploads.isEmpty());

        var start = recorder.starts.get(0);
        assertNotNull(start.traceId);
        assertEquals(32, start.traceId.length());
        assertEquals("cli turn", start.name);
        assertEquals(100_000, start.input.length());
        assertNotNull(start.startedAtEpochMs);
        assertEquals("core-ai-cli", start.serviceName);
        assertEquals("1", start.serviceVersion);
        assertEquals("cli", start.environment);
        assertEquals("desktop", start.clientType);

        lifecycle.afterAgentRun(longQuery, new AtomicReference<>("ok"), null);

        assertEquals(1, recorder.uploads.size());
        var finalReq = recorder.uploads.get(0);
        assertEquals(start.serviceName, finalReq.serviceName);
        assertEquals(start.serviceVersion, finalReq.serviceVersion);
        assertEquals(start.environment, finalReq.environment);
        assertEquals(start.clientType, finalReq.clientType);
        assertEquals(1, finalReq.spans.size());
        var root = finalReq.spans.get(0);
        assertEquals(start.traceId, root.traceId);
        assertEquals(start.startedAtEpochMs, root.startedAtEpochMs);
        assertEquals(start.input, root.input);
    }

    @Test
    void afterModelAndAfterToolEmitCompletedSpansAndFinalCarriesOnlyRoot() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        lifecycle.beforeAgentRun(new AtomicReference<>("hello"), platformContext());
        var request = CompletionRequest.of(new ArrayList<>(), null, 0.8, "gpt-4o", "agent");
        var usage = new Usage(12, 7, 19);
        var response = CompletionResponse.of(List.of(), usage);
        lifecycle.beforeModel(request, null);
        lifecycle.afterModel(request, response, null);

        var call1 = FunctionCall.of("call-1", "function", "read_file", "{\"path\":\"a\"}");
        lifecycle.beforeTool(call1, null);
        lifecycle.afterTool(call1, null, ToolCallResult.completed("contents"));

        var call2 = FunctionCall.of("call-2", "function", "grep_file", "{\"q\":\"x\"}");
        lifecycle.beforeTool(call2, null);
        lifecycle.afterTool(call2, null, ToolCallResult.failed("not found"));

        lifecycle.afterAgentRun("hello", new AtomicReference<>("done"), null);

        assertEquals(List.of("start", "span:LLM", "span:TOOL", "span:TOOL", "upload"), recorder.events);
        assertEquals(1, recorder.starts.size());
        assertEquals(3, recorder.spans.size());
        assertEquals(1, recorder.uploads.size());

        var finalSpans = recorder.uploads.get(0).spans;
        assertEquals(1, finalSpans.size(), "final batch carries the root span only; spans already streamed live");
        var root = finalSpans.get(0);
        var liveLlm = recorder.spans.get(0);
        var liveTool1 = recorder.spans.get(1);
        var liveTool2 = recorder.spans.get(2);

        assertEquals("AGENT", root.type);
        assertEquals(root.spanId, liveLlm.parentSpanId);
        assertEquals("OK", liveLlm.status);
        assertEquals(12L, liveLlm.inputTokens);
        assertEquals(7L, liveLlm.outputTokens);
        assertEquals(liveLlm.spanId, liveTool1.parentSpanId);
        assertEquals("OK", liveTool1.status);
        assertEquals(liveLlm.spanId, liveTool2.parentSpanId);
        assertEquals("WARNING", liveTool2.status);
    }

    @Test
    void afterModelKeepsProviderRequestIdsOnTheLlmSpan() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        lifecycle.beforeAgentRun(new AtomicReference<>("hello"), platformContext());
        var response = CompletionResponse.of(List.of(), new Usage(1, 1, 2));
        response.responseId = "chatcmpl-123";
        response.providerRequestId = "req-456";
        lifecycle.afterModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"), response, null);

        var llmSpan = recorder.spans.get(0);
        assertEquals("chatcmpl-123", llmSpan.attributes.get("gen_ai.response.id"));
        assertEquals("req-456", llmSpan.attributes.get("provider.request_id"));
    }

    @Test
    void afterModelOmitsAttributesWhenTheProviderSentNoIds() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        lifecycle.beforeAgentRun(new AtomicReference<>("hello"), platformContext());
        lifecycle.afterModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"),
                CompletionResponse.of(List.of(), new Usage(1, 1, 2)), null);

        assertNull(recorder.spans.get(0).attributes);
    }

    @Test
    void uploaderExceptionsNeverBreakTurnAcrossAllHooks() {
        var flaky = new ThrowingUploader();
        var lifecycle = new TraceCollectorLifecycle(flaky, "cli", platformGate());

        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        lifecycle.afterModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"),
                CompletionResponse.of(List.of(), new Usage(3, 4, 7)), null);
        var call = FunctionCall.of("c1", "function", "read_file", "{}");
        lifecycle.beforeTool(call, null);
        lifecycle.afterTool(call, null, ToolCallResult.completed("ok"));
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        assertEquals(1, flaky.startCalls.get());
        assertEquals(2, flaky.spanCalls.get());
        assertEquals(1, flaky.uploadCalls.get());
        assertNotNull(flaky.capturedFinal.get(), "turn state must survive start/span uploader failures");
        assertEquals(1, flaky.capturedFinal.get().spans.size(), "final carries the root span only");
        var root = flaky.capturedFinal.get().spans.get(0);
        var llm = flaky.spans.get(0);
        var tool = flaky.spans.get(1);
        assertEquals(root.spanId, llm.parentSpanId);
        assertEquals(llm.spanId, tool.parentSpanId);
    }

    @Test
    void directProviderTurnUploadsNothing() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        var context = directContext();
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), context);
        lifecycle.afterModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"),
                CompletionResponse.of(List.of(), new Usage(1, 1, 2)), context);
        var call = FunctionCall.of("c1", "function", "read_file", "{}");
        lifecycle.beforeTool(call, context);
        lifecycle.afterTool(call, context, ToolCallResult.completed("contents"));
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), context);

        assertTrue(recorder.events.isEmpty(), "a direct provider turn must not reach the platform at all");
        assertEquals(Boolean.TRUE, context.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY));
    }

    @Test
    void subagentOnDirectProviderUploadsNothingEvenWhenRootIsOnPlatform() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        var root = platformContext();
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), root);
        var sub = subagentContext(root, DIRECT_ENDPOINT);
        runSubagentTurn(() -> {
            lifecycle.beforeAgentRun(new AtomicReference<>("sub"), sub);
            lifecycle.afterAgentRun("sub", new AtomicReference<>("sub done"), sub);
        });
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), root);

        assertEquals(List.of("start", "upload"), recorder.events, "only the root turn's own spans may be uploaded");
        assertEquals(Boolean.TRUE, sub.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY));
    }

    @Test
    void subagentInheritsParentSuppression() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        var root = directContext();
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), root);
        // the subagent picks the platform connection, but its parent turn was already suppressed
        var sub = subagentContext(root, PLATFORM_ENDPOINT);
        runSubagentTurn(() -> {
            lifecycle.beforeAgentRun(new AtomicReference<>("sub"), sub);
            lifecycle.afterAgentRun("sub", new AtomicReference<>("sub done"), sub);
        });
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), root);

        assertTrue(recorder.events.isEmpty(), "a subagent must not escape the parent turn's suppression");
    }

    @Test
    void nullContextSuppressesUpload() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), null);
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        assertTrue(recorder.events.isEmpty(), "an undecidable turn must fail closed");
    }

    @Test
    void rootResetsStaleFlagAndSubagentOfLaterPlatformTurnUploads() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        // the root context instance is reused across turns, so the first turn's flag must not survive
        var root = directContext();
        lifecycle.beforeAgentRun(new AtomicReference<>("turn 1"), root);
        lifecycle.afterAgentRun("turn 1", new AtomicReference<>("done"), root);
        assertEquals(Boolean.TRUE, root.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY));

        root.setLlmProvider(new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), PLATFORM_ENDPOINT, "k"));
        lifecycle.beforeAgentRun(new AtomicReference<>("turn 2"), root);
        assertEquals(Boolean.FALSE, root.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY),
                "an allowed turn must overwrite the flag, not leave the previous turn's value behind");

        var sub = subagentContext(root, PLATFORM_ENDPOINT);
        runSubagentTurn(() -> {
            lifecycle.beforeAgentRun(new AtomicReference<>("sub"), sub);
            lifecycle.afterAgentRun("sub", new AtomicReference<>("sub done"), sub);
        });
        lifecycle.afterAgentRun("turn 2", new AtomicReference<>("done"), root);

        assertEquals(List.of("start", "start", "upload", "upload"), recorder.events);
    }

    @Test
    void suppressionFlagStaysOutOfToolArgumentPayloads() {
        assertTrue(PlatformTraceGate.SUPPRESSED_KEY.startsWith(ExecutionContext.INTERNAL_VARIABLE_PREFIX),
                "a non-internal key would be injected into tool arguments and sent to the model");
    }

    @Test
    void staleTurnStateFromAnErroredTurnIsClearedBeforeTheNextTurn() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        // an Error escapes Node.aroundExecute, so afterAgentFailed never runs and the state stays on the thread
        lifecycle.beforeAgentRun(new AtomicReference<>("turn 1"), platformContext());
        assertEquals(1, recorder.starts.size());

        lifecycle.beforeAgentRun(new AtomicReference<>("turn 2"), directContext());
        lifecycle.afterModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"),
                CompletionResponse.of(List.of(), new Usage(1, 1, 2)), null);
        lifecycle.afterAgentRun("turn 2", new AtomicReference<>("done"), null);

        assertEquals(1, recorder.starts.size(), "the suppressed turn must not start a trace");
        assertTrue(recorder.spans.isEmpty(), "the suppressed turn must not append spans to the previous trace");
        assertTrue(recorder.uploads.isEmpty());
    }

    @Test
    void continuationTurnRefreshesTheRootFlagForSubagentsItSpawns() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        var root = directContext();
        lifecycle.beforeAgentRun(new AtomicReference<>("turn 1"), root);
        lifecycle.afterAgentRun("turn 1", new AtomicReference<>("done"), root);

        // the session switches to the platform connection while idle, then a background task completes:
        // continueWithInjectedMessage bypasses beforeAgentRun, but beforeModel still runs
        root.setLlmProvider(new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), PLATFORM_ENDPOINT, "k"));
        lifecycle.beforeModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"), root);
        assertEquals(Boolean.FALSE, root.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY));

        var sub = subagentContext(root, PLATFORM_ENDPOINT);
        runSubagentTurn(() -> {
            lifecycle.beforeAgentRun(new AtomicReference<>("sub"), sub);
            lifecycle.afterAgentRun("sub", new AtomicReference<>("sub done"), sub);
        });

        assertEquals(List.of("start", "upload"), recorder.events);
    }

    @Test
    void continuationTurnRefreshAlsoSuppressesWhenTheSessionSwitchedToDirect() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli", platformGate());

        var root = platformContext();
        lifecycle.beforeAgentRun(new AtomicReference<>("turn 1"), root);
        lifecycle.afterAgentRun("turn 1", new AtomicReference<>("done"), root);

        root.setLlmProvider(new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), DIRECT_ENDPOINT, "k"));
        lifecycle.beforeModel(CompletionRequest.of(new ArrayList<>(), null, 0.8, "m", "a"), root);
        assertEquals(Boolean.TRUE, root.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY));

        var sub = subagentContext(root, PLATFORM_ENDPOINT);
        runSubagentTurn(() -> {
            lifecycle.beforeAgentRun(new AtomicReference<>("sub"), sub);
            lifecycle.afterAgentRun("sub", new AtomicReference<>("sub done"), sub);
        });

        assertEquals(List.of("start", "upload"), recorder.events, "only the first turn's own trace may exist");
    }

    @Test
    void uploaderBoundToAnotherServerSuppressesUpload() {
        var recorder = new RecordingUploader();
        // the session switched servers: the live login points at B while the uploader still targets A
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli",
                new PlatformTraceGate(() -> "https://b.example.com/api/cli/v1", PLATFORM_ENDPOINT));

        var context = context("https://b.example.com/api/cli/v1");
        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), context);
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), context);

        assertTrue(recorder.events.isEmpty(), "uploading server B's conversation to server A must never happen");
        assertEquals(Boolean.TRUE, context.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY));
    }

    @Test
    void gateFailureNeverBreaksTheTurn() {
        var recorder = new RecordingUploader();
        var lifecycle = new TraceCollectorLifecycle(recorder, "cli",
                new PlatformTraceGate(() -> {
                    throw new IllegalStateException("boom");
                }, PLATFORM_ENDPOINT));

        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), platformContext());
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), null);

        assertTrue(recorder.events.isEmpty(), "a failing gate must suppress, not propagate");
    }

    @Test
    void allowedTurnWritesAnExplicitFalseFlag() {
        var lifecycle = new TraceCollectorLifecycle(new RecordingUploader(), "cli", platformGate());
        var context = platformContext();

        lifecycle.beforeAgentRun(new AtomicReference<>("hi"), context);

        assertEquals(Boolean.FALSE, context.getCustomVariable(PlatformTraceGate.SUPPRESSED_KEY));
        lifecycle.afterAgentRun("hi", new AtomicReference<>("done"), context);
    }

    private static final class ThrowingUploader implements TraceUploader {
        final AtomicInteger startCalls = new AtomicInteger();
        final AtomicInteger spanCalls = new AtomicInteger();
        final AtomicInteger uploadCalls = new AtomicInteger();
        final AtomicReference<CliTraceRequest> capturedFinal = new AtomicReference<>();
        final List<CliTraceSpan> spans = new ArrayList<>();

        @Override
        public void start(CliTraceStart start) {
            startCalls.incrementAndGet();
            throw new IllegalStateException("start boom");
        }

        @Override
        public void span(CliTraceSpan span) {
            spanCalls.incrementAndGet();
            spans.add(span);
            throw new IllegalStateException("span boom");
        }

        @Override
        public void upload(CliTraceRequest request) {
            uploadCalls.incrementAndGet();
            capturedFinal.set(request);
            throw new IllegalStateException("upload boom");
        }
    }

    private static final class RecordingUploader implements TraceUploader {
        final List<CliTraceStart> starts = new ArrayList<>();
        final List<CliTraceSpan> spans = new ArrayList<>();
        final List<CliTraceRequest> uploads = new ArrayList<>();
        final List<String> events = new ArrayList<>();

        @Override
        public void start(CliTraceStart start) {
            starts.add(start);
            events.add("start");
        }

        @Override
        public void span(CliTraceSpan span) {
            spans.add(span);
            events.add("span:" + span.type);
        }

        @Override
        public void upload(CliTraceRequest request) {
            uploads.add(request);
            events.add("upload");
        }
    }

}
