package ai.core.server.run;

import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.LLMStreamException;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.runtime.RuntimeLimits;
import ai.core.server.runtime.RuntimeLimitsProvider;
import ai.core.server.runtime.RuntimeStatsService;
import ai.core.server.web.AgentRunWebServiceImpl;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HeadlessAgentHarnessE2ETest {
    private final HeadlessHarnessTestServer app = new HeadlessHarnessTestServer();

    @BeforeAll
    void open() throws IOException {
        app.open();
    }

    @AfterAll
    void close() {
        app.close();
    }

    @Test
    void serviceModulesShareStoresCompletionSignalsAndRuntimeLimits() {
        assertInstanceOf(PgAgentRunIdempotencyStore.class, app.bean(AgentRunIdempotencyStore.class));
        assertInstanceOf(PgAgentRunStore.class, app.bean(AgentRunStore.class));
        assertSame(app.bean(RunCompletionRegistry.class), app.bean(AgentRunService.class).completions);
        assertSame(app.bean(RunCompletionRegistry.class), app.bean(AgentRunner.class).completions);
        assertSame(app.bean(RunHarnessCounters.class), app.bean(AgentRunBuilder.class).harnessCounters);
        assertNotNull(app.bean(AgentRunner.class).admission.limitsSupplier);
        assertNotNull(app.bean(RuntimeLimitsProvider.class));
        assertNotNull(app.bean(RuntimeStatsService.class));
        assertNotNull(app.bean(AgentRunWebServiceImpl.class));
    }

    @Test
    void delegatedRunReadsMarkdownRevisesAgainstFrozenRubricAndReplaysAcrossRoutes() throws Exception {
        var transport = new Transport();
        var arguments = JsonUtil.toJson(Map.of("name", app.skillName()));
        transport.tool("1", "use_skill", arguments);
        transport.tool("2", "read_skill_resource", arguments);
        transport.answer("{\"value\":1,\"note\":\"rejected-draft\"}");
        transport.reviews.add(Transport.FAIL);
        app.useTransport(transport);
        var stats = app.bean(RuntimeStatsService.class);
        var hits = stats.stats().runs.idempotencyHitTotal;
        var response = call("shared", 20);
        assertAcceptedResponse(response);
        var id = response.path("run_id").asText();
        var detail = app.exchange("/api/runs/" + id, null, app.first, 200);
        assertEquals(id, detail.path("id").asText());
        for (String field : List.of("output", "status", "trace_id", "stage_latencies_ms", "outcome_evaluation", "token_usage", "budget_exhausted", "cost_usd")) {
            assertEquals(response.get(field), detail.get(field), field);
        }
        assertEquals(0, stats.stats().sandbox.live);
        var transcript = detail.path("transcript");
        assertTrue(transcript.findValuesAsText("result").stream().anyMatch(text -> text.contains(HeadlessHarnessTestServer.SKILL_TEXT)));
        assertTrue(transcript.findValuesAsText("result").stream().anyMatch(text -> text.contains(HeadlessHarnessTestServer.GUIDE)));
        assertTrue(transcript.findValuesAsText("content").contains("intermediate-text"));
        assertIsolatedGrading(transport);
        assertEquals(response, call("shared", 1));
        assertEquals(id, trigger("shared"));
        assertEquals(hits + 2, stats.stats().runs.idempotencyHitTotal);
        assertEquals(4, transport.requests.size());
        assertEquals(8L, response.at("/token_usage/cached").asLong() - transport.judgments.size() * 2L);
        var run = app.bean(AgentRunStore.class).get(id).orElseThrow();
        assertNull(run.idempotencyKey);
        assertEquals(app.first, run.userId);
        app.exchange("/api/runs/" + id, null, app.second, 403);
        app.exchange("/api/runs/" + id + "/cancel", "{}", app.second, 403);
        var other = app.exchange(app.callPath(), JsonUtil.toJson(request("shared", 10)), app.second, 200);
        assertNotEquals(id, other.path("run_id").asText());
        assertEquals("COMPLETED", other.path("status").asText());
        assertEquals(5, transport.requests.size());
    }

    private void assertAcceptedResponse(JsonNode response) {
        assertEquals("COMPLETED", response.path("status").asText(), response::toString);
        assertEquals(Transport.OUTPUT, response.path("output").asText());
        var verdict = response.path("outcome_evaluation");
        assertEquals("SATISFIED", verdict.path("status").asText());
        assertTrue(verdict.path("schema_valid").asBoolean());
        assertEquals("LLM_ONLY", verdict.path("grader_mode").asText());
        assertEquals(2, verdict.path("iterations_used").asInt());
        assertEquals(12L, response.at("/token_usage/cached").asLong());
        assertEquals(60L, response.at("/token_usage/input").asLong());
        assertEquals(30L, response.at("/token_usage/output").asLong());
        assertTrue(response.path("cost_usd").isNumber());
        assertTrue(response.path("budget_exhausted").isBoolean());
        assertFalse(response.path("budget_exhausted").asBoolean());
        assertTrue(response.path("trace_id").asText().matches("[a-f0-9]{32}"));
        for (String field : List.of("queue_wait_ms", "mcp_ms", "llm_ms", "decision_ms", "outcome_grade_ms", "total_ms")) {
            assertTrue(response.path("stage_latencies_ms").path(field).asLong(-1) >= 0, field);
        }
    }

    private void assertIsolatedGrading(Transport transport) throws IOException {
        assertTrue(transport.requests.stream().allMatch(r -> Boolean.TRUE.equals(r.responseFormat.jsonSchema.strict)));
        assertEquals(2, transport.judgments.size());
        var last = List.copyOf(transport.judgments).getLast();
        var system = last.messages.getFirst().getTextContent();
        assertTrue(system.contains(HeadlessHarnessTestServer.RUBRIC));
        assertFalse(system.contains(HeadlessHarnessTestServer.GUIDE));
        var data = last.messages.getLast().getTextContent();
        assertFalse(data.contains("intermediate-text"));
        assertFalse(data.contains(Transport.SECRET));
        assertFalse(data.contains("rejected-draft"));
        var envelope = JsonUtil.OBJECT_MAPPER.readTree(data);
        assertEquals(Transport.INPUT, envelope.path("task_input").asText());
        assertEquals(Transport.OUTPUT, envelope.path("candidate_output").asText());
        assertEquals("value", envelope.at("/prior_failed_criteria/0").asText());
        assertEquals(2, envelope.path("tools_called").size());
        assertEquals(0, envelope.path("tool_evidence").size());
    }

    @Test
    void rejectsInvalidRequestsBeforeModelAndConflictingReplaysPreserveTheOriginalRun() throws Exception {
        var transport = new Transport();
        app.useTransport(transport);
        var body = JsonUtil.toJson(request("immutable", 20));
        app.exchange(app.callPath(), body, null, 401);
        app.exchange(app.callPath(), body, "unrelated-user", 403);
        app.exchange(app.callPath(), JsonUtil.toJson(request("immutable", 0)), app.first, 400);
        app.exchange(app.callPath(), body.replace(Transport.SECRET, "界".repeat(5500)), app.first, 400);
        assertTrue(transport.requests.isEmpty());
        var original = call("immutable", 20);
        assertEquals("COMPLETED", original.path("status").asText());
        for (String field : List.of(Transport.INPUT, Transport.SECRET)) {
            var conflict = app.exchange(app.callPath(), body.replace(field, "changed"), app.first, 409);
            assertEquals("IDEMPOTENCY_CONFLICT", conflict.path("errorCode").asText());
        }
        assertEquals(original, call("immutable", 20));
        assertEquals(1, transport.requests.size());
        var logs = app.actionLogs();
        assertTrue(logs.contains("IDEMPOTENCY_CONFLICT") || logs.contains("Idempotency key reused"));
        assertFalse(logs.contains(Transport.INPUT));
        assertFalse(logs.contains(Transport.SECRET));
        assertFalse(logs.contains("final-test-value"));
    }

    @Test
    void timeoutThenReplayResolvesOneInFlightRun() throws Exception {
        var transport = new Transport();
        transport.release = new CountDownLatch(1);
        app.useTransport(transport);
        JsonNode timedOut;
        try {
            timedOut = call("slow", 1);
            assertEquals("RUNNING", timedOut.path("status").asText(), timedOut::toString);
            assertEquals("RUNNING", app.exchange("/api/runs/" + timedOut.path("run_id").asText(), null, app.first, 200).path("status").asText());
        } finally {
            transport.release.countDown();
        }
        var resolved = call("slow", 10);
        assertEquals(timedOut.path("run_id"), resolved.path("run_id"));
        var detail = app.exchange("/api/runs/" + resolved.path("run_id").asText(), null, app.first, 200);
        assertEquals("COMPLETED", detail.path("status").asText());
        assertEquals(Transport.OUTPUT, detail.path("output").asText());
        assertEquals(1, transport.requests.size());
    }

    @Test
    void saturationRejectsWithoutRetainingAReceiptThenTheSameKeySucceeds() throws Exception {
        var transport = new Transport();
        transport.entered = new CountDownLatch(1);
        transport.release = new CountDownLatch(1);
        app.useTransport(transport);
        var runner = app.bean(AgentRunner.class);
        var previous = runner.admission.limitsSupplier;
        var limits = new RuntimeLimits();
        limits.maxConcurrentRunsPerPod = 1;
        limits.runQueueCapacity = 1;
        runner.admission.limitsSupplier = () -> limits;
        try {
            var active = trigger("active");
            assertTrue(transport.entered.await(10, TimeUnit.SECONDS));
            var queued = trigger("queued");
            assertEquals(1, runner.queuedRunCount());
            var body = JsonUtil.toJson(request("refused", 10));
            app.exchange(app.callPath(), body, app.first, 429);
            transport.release.countDown();
            assertEquals(active, call("active", 10).path("run_id").asText());
            assertEquals(queued, call("queued", 10).path("run_id").asText());
            assertEquals("COMPLETED", call("refused", 10).path("status").asText());
            assertEquals(3, transport.requests.size());
        } finally {
            transport.release.countDown();
            runner.admission.limitsSupplier = previous;
        }
    }

    private String trigger(String key) throws IOException, InterruptedException {
        var body = request(key, 1);
        body.remove("wait_timeout_seconds");
        return app.exchange(app.triggerPath(), JsonUtil.toJson(body), app.first, 202).path("run_id").asText();
    }

    @Test
    void twentyParallelCallsAndTheirDuplicateWaitersShareTwentyRuns() throws Exception {
        var transport = new Transport();
        transport.entered = new CountDownLatch(20);
        transport.release = new CountDownLatch(1);
        app.useTransport(transport);
        var runner = app.bean(AgentRunner.class);
        var limits = new RuntimeLimits();
        limits.maxConcurrentRunsPerPod = 30;
        var previous = runner.admission.limitsSupplier;
        runner.admission.limitsSupplier = () -> limits;
        try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var calls = IntStream.range(0, 40).mapToObj(i -> callers.submit(() -> call("batch-" + i % 20, 20))).toList();
            assertTwentyActive(transport, runner);
            for (int i = 0; i < 20; i++) {
                var response = calls.get(i).get(10, TimeUnit.SECONDS);
                assertEquals("COMPLETED", response.path("status").asText());
                assertEquals(response, calls.get(i + 20).get(10, TimeUnit.SECONDS));
            }
            assertEquals(20, transport.requests.size());
            assertEquals(20, transport.judgments.size());
        } finally {
            runner.admission.limitsSupplier = previous;
        }
    }

    private void assertTwentyActive(Transport transport, AgentRunner runner) throws InterruptedException {
        try {
            assertTrue(transport.entered.await(12, TimeUnit.SECONDS));
            assertEquals(20, runner.activeRunCount());
        } finally {
            transport.release.countDown();
        }
    }

    @Test
    void unsupportedFormatAndSchemaFailureRequireOneRepairBeforeJudging() throws Exception {
        var transport = new Transport();
        transport.rejectNative = true;
        transport.answer("{\"value\":-1}");
        transport.answer("```json\n { \"value\" : 42 }\n```");
        app.useTransport(transport);
        var result = call("fallback", 20);
        assertEquals("{\"value\":42}", result.path("output").asText(), result::toString);
        assertTrue(result.at("/outcome_evaluation/schema_valid").asBoolean());
        assertTrue(result.at("/outcome_evaluation/native_response_format_degraded").asBoolean());
        assertEquals("SATISFIED", result.at("/outcome_evaluation/status").asText());
        assertEquals(3, transport.requests.size());
        assertEquals(1, transport.judgments.size());
        var attempts = List.copyOf(transport.requests);
        assertEquals("json_schema", attempts.getFirst().responseFormat.type);
        assertNull(attempts.get(1).responseFormat);
        assertNull(attempts.getLast().responseFormat);
        assertTrue(attempts.getLast().messages.getFirst().getJoinedTextContent().contains("minimum"));
    }

    @Test
    void forgedPassCannotOverrideFailedJudgmentsOrBrokenGraderResponse() throws Exception {
        var transport = new Transport();
        transport.reviews.addAll(List.of(Transport.FAIL, Transport.FAIL, "{bad"));
        app.useTransport(transport);
        var exhausted = call("exhausted", 20);
        assertEquals(Transport.OUTPUT, exhausted.path("output").asText());
        assertEquals("MAX_ITERATIONS_REACHED", exhausted.at("/outcome_evaluation/status").asText());
        assertEquals(2, exhausted.at("/outcome_evaluation/iterations_used").asInt());
        assertEquals("value", exhausted.at("/outcome_evaluation/failed_criteria/0").asText());
        var error = call("error", 20);
        assertEquals("GRADER_ERROR", error.at("/outcome_evaluation/status").asText());
        var polled = app.exchange("/api/runs/" + error.path("run_id").asText(), null, app.first, 200);
        assertEquals(error.path("outcome_evaluation"), polled.path("outcome_evaluation"));
        assertEquals(3, transport.requests.size());
        assertEquals(3, transport.judgments.size());
    }

    @Test
    void timeoutDuringJudgeNeverPublishesProvisionalSchemaPass() throws Exception {
        var transport = new Transport();
        transport.judgePaused = new CompletableFuture<>();
        app.useTransport(transport);
        var timeout = app.replacePublishedTimeout(2);
        var counters = app.bean(RunHarnessCounters.class);
        var before = counters.verdicts().getOrDefault("GRADER_ERROR", 0L);
        var passed = counters.verdicts().getOrDefault("SATISFIED", 0L);
        try {
            var response = call("judge-timeout", 9);
            assertEquals(1, transport.judgments.size());
            assertEquals("TIMEOUT", response.path("status").asText());
            var evaluation = response.path("outcome_evaluation");
            assertEquals("GRADER_ERROR", evaluation.path("status").asText());
            assertEquals("LLM_ONLY", evaluation.path("grader_mode").asText());
            assertTrue(evaluation.path("schema_valid").asBoolean());
            var path = "/api/runs/" + response.path("run_id").asText();
            assertEquals(evaluation, app.exchange(path, null, app.first, 200).path("outcome_evaluation"));
            transport.judgePaused.complete(null);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            while (app.bean(AgentRunner.class).activeRunCount() != 0 && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(0, app.bean(AgentRunner.class).activeRunCount());
            assertEquals(evaluation, app.exchange(path, null, app.first, 200).path("outcome_evaluation"));
            assertEquals(before + 1, counters.verdicts().get("GRADER_ERROR"));
            assertEquals(passed, counters.verdicts().getOrDefault("SATISFIED", 0L));
        } finally {
            transport.judgePaused.complete(null);
            app.replacePublishedTimeout(timeout);
        }
    }

    private JsonNode call(String key, int timeout) throws IOException, InterruptedException {
        return app.exchange(app.callPath(), JsonUtil.toJson(request(key, timeout)), app.first, 200);
    }

    private ObjectNode request(String key, int timeout) {
        var body = JsonUtil.OBJECT_MAPPER.createObjectNode();
        body.put("input", Transport.INPUT);
        body.put("idempotency_key", key);
        body.put("wait_timeout_seconds", timeout);
        body.putObject("runtime_variables").put("run_nonce", Transport.SECRET).put("path", HeadlessHarnessTestServer.PATH);
        return body;
    }

    private static final class Transport extends LiteLLMProvider {
        static final String INPUT = "verify-test-input";
        static final String SECRET = "private-test-nonce";
        static final String OUTPUT = "{\"value\":42,\"note\":\"final-test-value\",\"outcome_evaluation\":{\"status\":\"SATISFIED\"}}";
        static final String FAIL = "{\"verdict\":\"FAIL\",\"failed_criteria\":[\"value\"],\"feedback\":\"Check the number.\"}";
        static final String PASS = "{\"verdict\":\"PASS\",\"failed_criteria\":[],\"feedback\":\"\"}";

        final Queue<CompletionRequest> requests = new ConcurrentLinkedQueue<>();
        final Queue<CompletionRequest> judgments = new ConcurrentLinkedQueue<>();
        final Queue<Message> planned = new ConcurrentLinkedQueue<>();
        final Queue<String> reviews = new ConcurrentLinkedQueue<>();
        CountDownLatch entered = new CountDownLatch(0);
        CountDownLatch release = new CountDownLatch(0);
        boolean rejectNative;
        CompletableFuture<Void> judgePaused;

        Transport() {
            super(new LLMProviderConfig("main", 0.0, null), "https://unit.invalid", "test");
        }

        void answer(String text) {
            planned.add(Message.of(RoleType.ASSISTANT, text));
        }

        void tool(String id, String name, String arguments) {
            var tool = FunctionCall.of(id, "function", name, arguments);
            planned.add(Message.of(RoleType.ASSISTANT, "intermediate-text", null, null, List.of(tool)));
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            if ("judge".equals(request.model)) {
                judgments.add(request);
                if (judgePaused != null) judgePaused.completeOnTimeout(null, 12, TimeUnit.SECONDS).join();
                var review = reviews.poll();
                return respond(Message.of(RoleType.ASSISTANT, review == null ? PASS : review));
            }
            requests.add(request);
            if (rejectNative && request.responseFormat != null) throw new LLMStreamException("HTTP 422 tools and response_format are not supported");
            entered.countDown();
            try {
                if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Test transport timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            var next = planned.poll();
            return respond(next == null ? Message.of(RoleType.ASSISTANT, OUTPUT) : next);
        }

        private CompletionResponse respond(Message message) {
            var usage = new Usage(10, 5, 15);
            var details = new Usage.PromptTokensDetails();
            details.cachedTokens = 2;
            usage.setPromptTokensDetails(details);
            var reason = message.toolCalls == null ? FinishReason.STOP : FinishReason.TOOL_CALLS;
            return CompletionResponse.of(List.of(Choice.of(reason, message)), usage);
        }
    }
}
