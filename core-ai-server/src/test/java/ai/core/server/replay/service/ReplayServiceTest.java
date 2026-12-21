package ai.core.server.replay.service;

import ai.core.api.server.replay.CreateReplayRunRequest;
import ai.core.server.replay.ReplayExperimentStore;
import ai.core.server.replay.ReplayRunStore;
import ai.core.server.replay.domain.ReplayExperiment;
import ai.core.server.replay.domain.ReplayExperimentOrigin;
import ai.core.server.replay.domain.ReplayRun;
import ai.core.server.replay.domain.ReplayRunStatus;
import ai.core.server.replay.domain.ReplaySampleStatus;
import ai.core.server.trace.domain.Span;
import ai.core.server.trace.domain.SpanStatus;
import ai.core.server.trace.domain.SpanType;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.service.TraceAccessControl;
import ai.core.server.trace.service.TraceService;
import ai.core.server.trace.service.TraceVisibility;
import ai.core.server.trace.service.TraceVisibilityResolver;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Replay experiment lifecycle: snapshot creation, validation guards, ownership
 * rules and run submission.
 *
 * @author stephen
 */
class ReplayServiceTest {
    private static final String CHATML_INPUT = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    private static Trace trace(String traceId, String userId, String agentId, String agentName, String source) {
        var trace = new Trace();
        trace.id = "doc-" + traceId;
        trace.traceId = traceId;
        trace.userId = userId;
        trace.agentId = agentId;
        trace.agentName = agentName;
        trace.source = source;
        trace.sessionId = "session-1";
        return trace;
    }

    private static Span llmSpan(String spanId, String traceId, String name) {
        var span = new Span();
        span.id = "doc-" + spanId;
        span.spanId = spanId;
        span.traceId = traceId;
        span.name = name;
        span.type = SpanType.LLM;
        span.model = "gpt-5-mini";
        span.input = CHATML_INPUT;
        span.output = "{\"content\":\"hello\",\"role\":\"assistant\"}";
        span.attributes = Map.of(
                "langfuse.observation.model.parameters", "{\"temperature\":0.7}",
                "client.type", "chat");
        span.inputTokens = 10L;
        span.outputTokens = 5L;
        span.cachedTokens = 0L;
        span.costUsd = 0.001D;
        span.durationMs = 250L;
        span.status = SpanStatus.OK;
        return span;
    }

    private static ReplayExperiment experiment(String id, String userId) {
        var experiment = new ReplayExperiment();
        experiment.id = id;
        experiment.userId = userId;
        return experiment;
    }

    private static ReplayRun run(String id, String experimentId) {
        var run = new ReplayRun();
        run.id = id;
        run.experimentId = experimentId;
        run.userId = "user-1";
        return run;
    }

    private final ReplayExperimentStore experimentStore = mock(ReplayExperimentStore.class);
    private final ReplayRunStore runStore = mock(ReplayRunStore.class);
    private final TraceService traceService = mock(TraceService.class);
    private final TraceAccessControl traceAccessControl = mock(TraceAccessControl.class);
    private final ReplayExecutor replayExecutor = mock(ReplayExecutor.class);
    private final ReplayService service;

    ReplayServiceTest() {
        var traceVisibilityResolver = mock(TraceVisibilityResolver.class);
        service = new ReplayService();
        service.experimentStore = experimentStore;
        service.runStore = runStore;
        service.traceService = traceService;
        service.traceAccessControl = traceAccessControl;
        service.traceVisibilityResolver = traceVisibilityResolver;
        service.replayExecutor = replayExecutor;
        when(traceVisibilityResolver.resolve(any())).thenReturn(TraceVisibility.of(Set.of("user-1")));
    }

    @Test
    void createSnapshotsPayloadAndTraceContext() {
        var trace = trace("trace-1", "user-1", "agent-1", "My Agent", "chat");
        var span = llmSpan("span-1", "trace-1", "my-llm-call");
        when(traceService.get("trace-1")).thenReturn(trace);
        when(traceService.span("trace-1", "span-1")).thenReturn(span);
        when(traceService.spans("trace-1")).thenReturn(List.of(span));
        when(traceAccessControl.canRead(any(Trace.class), any(), any(TraceVisibility.class))).thenReturn(Boolean.TRUE);

        var experiment = service.create("user-1", "trace-1", "span-1");

        assertEquals("user-1", experiment.userId);
        assertEquals(ReplayExperimentOrigin.SPAN, experiment.origin);
        assertEquals("trace-1", experiment.traceId);
        assertEquals("agent-1", experiment.agentId);
        assertEquals("My Agent", experiment.agentName);
        assertEquals("chat", experiment.traceSource);
        assertEquals("my-llm-call", experiment.spanName);
        assertEquals("gpt-5-mini", experiment.originalModel);
        assertEquals(CHATML_INPUT, experiment.originalInput);
        assertEquals("{\"content\":\"hello\",\"role\":\"assistant\"}", experiment.originalOutput);
        assertEquals("{\"temperature\":0.7}", experiment.originalParams);
        assertNotNull(experiment.originalUsage);
        assertEquals(10L, experiment.originalUsage.inputTokens);
        assertEquals(5L, experiment.originalUsage.outputTokens);
        assertEquals(0.001D, experiment.originalUsage.costUsd);
        assertTrue(experiment.traceSnapshot.contains("span-1"));
        assertEquals(0, experiment.runCount);
        verify(experimentStore).insert(experiment);
    }

    @Test
    void createRejectsNonLlmSpan() {
        var trace = trace("trace-1", "user-1", "agent-1", "My Agent", "chat");
        var span = llmSpan("span-1", "trace-1", "tool-call");
        span.type = SpanType.TOOL;
        when(traceService.get("trace-1")).thenReturn(trace);
        when(traceService.span("trace-1", "span-1")).thenReturn(span);
        when(traceAccessControl.canRead(any(Trace.class), any(), any(TraceVisibility.class))).thenReturn(Boolean.TRUE);

        assertThrows(BadRequestException.class, () -> service.create("user-1", "trace-1", "span-1"));
        verify(experimentStore, never()).insert(any(ReplayExperiment.class));
    }

    @Test
    void createRejectsNonChatMLInput() {
        var trace = trace("trace-1", "user-1", "agent-1", "My Agent", "chat");
        var span = llmSpan("span-1", "trace-1", "my-llm-call");
        span.input = "plain text, not json";
        when(traceService.get("trace-1")).thenReturn(trace);
        when(traceService.span("trace-1", "span-1")).thenReturn(span);
        when(traceAccessControl.canRead(any(Trace.class), any(), any(TraceVisibility.class))).thenReturn(Boolean.TRUE);

        assertThrows(BadRequestException.class, () -> service.create("user-1", "trace-1", "span-1"));
    }

    @Test
    void createRejectsOversizedInput() {
        var trace = trace("trace-1", "user-1", "agent-1", "My Agent", "chat");
        var span = llmSpan("span-1", "trace-1", "my-llm-call");
        span.input = "{\"messages\":[" + "x".repeat(ReplayService.MAX_REQUEST_BYTES) + "]}";
        when(traceService.get("trace-1")).thenReturn(trace);
        when(traceService.span("trace-1", "span-1")).thenReturn(span);
        when(traceAccessControl.canRead(any(Trace.class), any(), any(TraceVisibility.class))).thenReturn(Boolean.TRUE);

        assertThrows(BadRequestException.class, () -> service.create("user-1", "trace-1", "span-1"));
    }

    @Test
    void createBlankExperimentWithoutSpan() {
        var experiment = service.create("user-1", null, null);

        assertEquals("user-1", experiment.userId);
        assertEquals(ReplayExperimentOrigin.BLANK, experiment.origin);
        assertNull(experiment.traceId);
        assertNull(experiment.originalInput);
        assertNull(experiment.traceSnapshot);
        assertEquals(ReplayService.BLANK_DRAFT, experiment.draftRequest);
        assertEquals(0, experiment.runCount);
        verify(experimentStore).insert(experiment);
        verify(traceService, never()).get(any());
    }

    @Test
    void listFiltersByOrigin() {
        when(experimentStore.find("user-1", false, null, ReplayExperimentOrigin.BLANK, 0, 20)).thenReturn(List.of());

        service.list("user-1", false, null, ReplayExperimentOrigin.BLANK, 0, 20);

        verify(experimentStore).find("user-1", false, null, ReplayExperimentOrigin.BLANK, 0, 20);
    }

    @Test
    void createRejectsPartialSpanReference() {
        assertThrows(BadRequestException.class, () -> service.create("user-1", "trace-1", null));
        assertThrows(BadRequestException.class, () -> service.create("user-1", null, "span-1"));
        verify(experimentStore, never()).insert(any(ReplayExperiment.class));
    }

    @Test
    void createRequiresTraceReadAccess() {
        var trace = trace("trace-1", "user-1", "agent-1", "My Agent", "chat");
        when(traceService.get("trace-1")).thenReturn(trace);
        when(traceAccessControl.canRead(any(Trace.class), any(), any(TraceVisibility.class))).thenReturn(Boolean.FALSE);

        assertThrows(NotFoundException.class, () -> service.create("user-2", "trace-1", "span-1"));
        verify(traceService, never()).span(any(), any());
    }

    @Test
    void createRunValidatesSampleCountAndRequest() {
        var experiment = experiment("exp-1", "user-1");
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));

        var badCount = new CreateReplayRunRequest();
        badCount.sampleCount = 6;
        badCount.request = CHATML_INPUT;
        assertThrows(BadRequestException.class, () -> service.createRun("exp-1", "user-1", false, badCount));

        var badJson = new CreateReplayRunRequest();
        badJson.sampleCount = 1;
        badJson.request = "not json";
        assertThrows(BadRequestException.class, () -> service.createRun("exp-1", "user-1", false, badJson));

        verify(runStore, never()).insert(any(ReplayRun.class));
        verify(replayExecutor, never()).submit(any(ReplayRun.class));
    }

    @Test
    void createRunInsertsRunAndSubmitsToExecutor() {
        var experiment = experiment("exp-1", "user-1");
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));

        var request = new CreateReplayRunRequest();
        request.request = CHATML_INPUT;
        request.model = "gpt-5.1";
        request.temperature = 0.3;
        request.reasoningEffort = "high";
        request.sampleCount = 3;
        request.label = "shortened system prompt";

        var run = service.createRun("exp-1", "user-1", false, request);

        assertNotNull(run.id);
        assertEquals("exp-1", run.experimentId);
        assertEquals("gpt-5.1", run.model);
        assertEquals(0.3D, run.temperature);
        assertEquals("high", run.reasoningEffort);
        assertEquals("shortened system prompt", run.label);
        assertEquals(3, run.sampleCount);
        assertEquals(3, run.samples.size());
        assertTrue(run.samples.stream().allMatch(sample -> sample.status == ReplaySampleStatus.RUNNING));
        assertEquals(ReplayRunStatus.RUNNING, run.status);
        verify(runStore).insert(run);
        verify(replayExecutor).submit(run);
        verify(experimentStore).incrementRunCount(eq("exp-1"), any());
    }

    @Test
    void createRunRejectsOtherUsersExperiment() {
        var experiment = experiment("exp-1", "other-user");
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));

        var request = new CreateReplayRunRequest();
        request.request = CHATML_INPUT;
        request.sampleCount = 1;

        assertThrows(NotFoundException.class, () -> service.createRun("exp-1", "user-1", false, request));
    }

    @Test
    void adminCanOperateOnAnyExperiment() {
        var experiment = experiment("exp-1", "other-user");
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));

        var updated = service.update("exp-1", "admin-1", true, "{\"messages\":[]}", "note");
        assertEquals("{\"messages\":[]}", updated.draftRequest);
        assertEquals("note", updated.note);
        verify(experimentStore).replace(experiment);
    }

    @Test
    void updatePatchesOnlyProvidedFields() {
        var experiment = experiment("exp-1", "user-1");
        experiment.draftRequest = "{\"messages\":[]}";
        experiment.note = "old note";
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));

        var afterNoteSave = service.update("exp-1", "user-1", false, null, "new note");
        assertEquals("{\"messages\":[]}", afterNoteSave.draftRequest);
        assertEquals("new note", afterNoteSave.note);

        var afterDraftSave = service.update("exp-1", "user-1", false, CHATML_INPUT, null);
        assertEquals(CHATML_INPUT, afterDraftSave.draftRequest);
        assertEquals("new note", afterDraftSave.note);
    }

    @Test
    void cleanupReturnsDeletedCount() {
        when(experimentStore.deleteUntouchedBlankBefore(any(), eq(ReplayService.BLANK_DRAFT))).thenReturn(3);

        assertEquals(3L, service.cleanupAbandonedBlankExperiments());

        verify(experimentStore).deleteUntouchedBlankBefore(any(), eq(ReplayService.BLANK_DRAFT));
    }

    @Test
    void nonAdminCannotUpdateOthersExperiment() {
        var experiment = experiment("exp-1", "other-user");
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));

        assertThrows(NotFoundException.class, () -> service.update("exp-1", "user-1", false, null, null));
    }

    @Test
    void deleteCascadesToRuns() {
        var experiment = experiment("exp-1", "user-1");
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));

        service.delete("exp-1", "user-1", false);

        verify(runStore).deleteByExperiment("exp-1");
        verify(experimentStore).delete("exp-1");
    }

    @Test
    void getRunSummaryExcludesHeavyPayloads() {
        when(runStore.summaries("exp-1")).thenReturn(List.of(run("run-1", "exp-1")));

        var runs = service.runSummaries("exp-1");

        assertEquals(1, runs.size());
        assertEquals("run-1", runs.getFirst().id);
    }

    @Test
    void cancelRunRequiresOwner() {
        when(runStore.get("run-1")).thenReturn(Optional.of(run("run-1", "exp-1")));

        assertThrows(NotFoundException.class, () -> service.cancelRun("run-1", "user-2", false));
        verify(replayExecutor, never()).cancel(any());
    }

    @Test
    void cancelRunDelegatesToExecutor() {
        when(runStore.get("run-1")).thenReturn(Optional.of(run("run-1", "exp-1")));

        service.cancelRun("run-1", "user-1", false);

        verify(replayExecutor).cancel("run-1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void createNormalizesAnthropicMessagesSpanInputToChatML() {
        var trace = trace("trace-1", "user-1", "agent-1", "My Agent", "gateway");
        var span = llmSpan("span-1", "trace-1", "gateway.messages");
        span.input = "{\"system\":[{\"type\":\"text\",\"text\":\"be nice\"}],"
                + "\"tools\":[{\"name\":\"read_file\",\"description\":\"read\",\"input_schema\":{\"type\":\"object\"}}],"
                + "\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"hi\"}]}]}";
        when(traceService.get("trace-1")).thenReturn(trace);
        when(traceService.span("trace-1", "span-1")).thenReturn(span);
        when(traceService.spans("trace-1")).thenReturn(List.of(span));
        when(traceAccessControl.canRead(any(Trace.class), any(), any(TraceVisibility.class))).thenReturn(Boolean.TRUE);

        var experiment = service.create("user-1", "trace-1", "span-1");

        var saved = JsonUtil.toMap(experiment.originalInput);
        var messages = (List<Map<String, Object>>) saved.get("messages");
        assertEquals("system", messages.getFirst().get("role"));
        var tools = (List<Map<String, Object>>) saved.get("tools");
        assertEquals("function", tools.getFirst().get("type"));
        assertEquals("read_file", ((Map<String, Object>) tools.getFirst().get("function")).get("name"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void createNormalizesResponsesSpanInputToChatML() {
        var trace = trace("trace-1", "user-1", "agent-1", "My Agent", "gateway");
        var span = llmSpan("span-1", "trace-1", "gateway.responses");
        span.input = "{\"instructions\":\"be brief\",\"max_output_tokens\":2048,"
                + "\"tools\":[{\"type\":\"function\",\"name\":\"read_file\",\"description\":\"read\","
                + "\"parameters\":{\"type\":\"object\",\"properties\":{}}}],"
                + "\"input\":[{\"role\":\"user\",\"content\":\"hi\"},"
                + "{\"type\":\"function_call\",\"call_id\":\"call_1\",\"name\":\"read_file\",\"arguments\":\"{}\"},"
                + "{\"type\":\"function_call_output\",\"call_id\":\"call_1\",\"output\":\"body\"}]}";
        when(traceService.get("trace-1")).thenReturn(trace);
        when(traceService.span("trace-1", "span-1")).thenReturn(span);
        when(traceService.spans("trace-1")).thenReturn(List.of(span));
        when(traceAccessControl.canRead(any(Trace.class), any(), any(TraceVisibility.class))).thenReturn(Boolean.TRUE);

        var experiment = service.create("user-1", "trace-1", "span-1");

        var saved = JsonUtil.toMap(experiment.originalInput);
        var messages = (List<Map<String, Object>>) saved.get("messages");
        assertEquals(4, messages.size());
        assertEquals("system", messages.get(0).get("role"));
        assertEquals("tool", messages.get(3).get("role"));
        assertEquals("call_1", messages.get(3).get("tool_call_id"));
        assertEquals(2048, saved.get("max_completion_tokens"));
    }

    @Test
    void getNormalizesLegacySnapshotsLazily() {
        var experiment = experiment("exp-1", "user-1");
        experiment.originalInput = "{\"instructions\":\"be brief\",\"input\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
        experiment.draftRequest = experiment.originalInput;
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));

        var loaded = service.get("exp-1");

        assertTrue(loaded.originalInput.contains("\"messages\""));
        assertTrue(loaded.draftRequest.contains("\"messages\""));
    }

    @Test
    void createRunNormalizesResponsesDraftToChatML() {
        var experiment = experiment("exp-1", "user-1");
        when(experimentStore.get("exp-1")).thenReturn(Optional.of(experiment));
        var request = new CreateReplayRunRequest();
        request.request = "{\"instructions\":\"be brief\",\"input\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
        request.sampleCount = 1;

        var run = service.createRun("exp-1", "user-1", false, request);

        assertTrue(run.request.contains("\"messages\""));
        assertTrue(run.request.contains("\"role\":\"system\""));
        verify(runStore).insert(run);
        verify(replayExecutor).submit(run);
    }
}
