package ai.core.server.evaluation.service;

import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.evaluation.domain.DatasetRevisionEntity;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalCaseEntity;
import ai.core.server.evaluation.domain.EvaluationEntity;
import ai.core.server.evaluation.store.EvalAuditStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.run.AgentRunService;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for production AgentRun to evaluation dataset golden case import.
 *
 * @author stephen
 */
class EvalFromRunsImporterTest {
    private static EvalFromRunsImporter.ImportFromRunsDraft simpleDraft(String key, List<String> runIds) {
        return new EvalFromRunsImporter.ImportFromRunsDraft(key, runIds, null, null, null, null, null, null);
    }

    private static AgentRun completedRun(String id, String agentId, String input, String output, List<TranscriptEntry> transcript) {
        var run = new AgentRun();
        run.id = id;
        run.agentId = agentId;
        run.userId = "owner";
        run.status = RunStatus.COMPLETED;
        run.input = input;
        run.output = output;
        run.transcript = transcript;
        run.startedAt = ZonedDateTime.now().minusMinutes(1);
        run.completedAt = ZonedDateTime.now();
        return run;
    }

    private static TranscriptEntry userEntry(String content) {
        var entry = new TranscriptEntry();
        entry.role = "user";
        entry.content = content;
        return entry;
    }

    private static TranscriptEntry assistantEntry(String content) {
        var entry = new TranscriptEntry();
        entry.role = "assistant";
        entry.content = content;
        return entry;
    }

    private static TranscriptEntry toolCallEntry(String name, String args, String result) {
        var entry = new TranscriptEntry();
        entry.role = "tool_call";
        entry.name = name;
        entry.args = args;
        entry.result = result;
        entry.status = "COMPLETED";
        return entry;
    }

    @Test
    void extractsSingleTurnAndMultiTurnInputsWithTagsSplitAndReference() {
        var fixture = new Fixture();

        var noTranscript = completedRun("r1", "agent-1", "What is 2+2?", "4", null);
        var singleUser = completedRun("r2", "agent-1", "Check order 42", "Shipped", List.of(
            userEntry("Check order 42"),
            userEntry("   "),
            assistantEntry("Shipped")
        ));
        var multiUser = completedRun("r3", "agent-1", "First turn", "Final answer", List.of(
            userEntry("First question"),
            userEntry(""),
            assistantEntry("Clarify?"),
            userEntry("Second question"),
            assistantEntry("Final answer")
        ));
        fixture.putRun(noTranscript);
        fixture.putRun(singleUser);
        fixture.putRun(multiUser);

        var draft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-1",
            List.of("r1", "r2", "r3"),
            "prod-batch",
            "VALIDATION",
            null,
            null,
            null,
            List.of(" prod ", "", "imported:from-runs", "prod", "support")
        );

        var result = fixture.importer.importFromRuns(fixture.evaluation, draft, "owner");

        assertTrue(result.created());
        assertEquals(3, result.importedCount());
        assertTrue(result.skippedDuplicateRunIds().isEmpty());
        assertTrue(result.alreadyInPreviousRevisionRunIds().isEmpty());
        assertTrue(result.warnings().isEmpty());

        var storedCases = fixture.casesByRevision.get(result.revision().id);
        assertEquals(3, storedCases.size());

        var case1 = JsonUtil.fromJson(EvalBodies.CaseBody.class, storedCases.get(0).bodyJson);
        assertEquals("run-r1", case1.caseId);
        assertEquals("SINGLE_TURN", case1.input.mode);
        assertEquals("What is 2+2?", case1.input.text);
        assertNull(case1.input.turns);
        assertEquals("4", case1.reference.output);
        assertNull(case1.reference.trajectory);
        assertNull(case1.environment);
        assertEquals("VALIDATION", case1.metadata.split);
        assertEquals(List.of("prod", "imported:from-runs", "support"), case1.metadata.tags);

        var case2 = JsonUtil.fromJson(EvalBodies.CaseBody.class, storedCases.get(1).bodyJson);
        assertEquals("run-r2", case2.caseId);
        assertEquals("SINGLE_TURN", case2.input.mode);
        assertEquals("Check order 42", case2.input.text);

        var case3 = JsonUtil.fromJson(EvalBodies.CaseBody.class, storedCases.get(2).bodyJson);
        assertEquals("run-r3", case3.caseId);
        assertEquals("SCRIPTED_TURNS", case3.input.mode);
        assertNull(case3.input.text);
        assertEquals(List.of("First question", "Second question"), case3.input.turns);
        assertEquals("Final answer", case3.reference.output);
    }

    @Test
    void extractsTrajectoryWithCanonicalJsonAndDowngradesInvalidArgs() {
        var fixture = new Fixture();
        var run = completedRun("r-traj", "agent-1", "Weather?", "Sunny", List.of(
            userEntry("Weather?"),
            toolCallEntry("get_weather", "{ \"city\" : \"Seattle\" , \"unit\" : \"C\" }", "ok"),
            toolCallEntry("   ", "{\"ignored\":true}", "ignored"),
            toolCallEntry("broken_tool", "{not-json", "raw"),
            toolCallEntry("no_args_tool", "   ", "done")
        ));
        fixture.putRun(run);

        var defaultDraft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-traj-default", List.of("r-traj"), "traj-default", null, null, null, null, null);
        var defaultResult = fixture.importer.importFromRuns(fixture.evaluation, defaultDraft, "owner");

        var body = JsonUtil.fromJson(EvalBodies.CaseBody.class, fixture.casesByRevision.get(defaultResult.revision().id).get(0).bodyJson);
        assertEquals(3, body.reference.trajectory.size());
        assertEquals("get_weather", body.reference.trajectory.get(0).toolName);
        assertEquals("SUBSET", body.reference.trajectory.get(0).argMatchMode);
        assertEquals("{\"city\":\"Seattle\",\"unit\":\"C\"}", body.reference.trajectory.get(0).argsJson);

        assertEquals("broken_tool", body.reference.trajectory.get(1).toolName);
        assertEquals("IGNORE", body.reference.trajectory.get(1).argMatchMode);
        assertNull(body.reference.trajectory.get(1).argsJson);

        assertEquals("no_args_tool", body.reference.trajectory.get(2).toolName);
        assertEquals("SUBSET", body.reference.trajectory.get(2).argMatchMode);
        assertNull(body.reference.trajectory.get(2).argsJson);

        assertTrue(defaultResult.warnings().stream().anyMatch(w -> w.contains("r-traj") && w.contains("broken_tool")));
        assertNull(body.environment);

        var exactDraft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-traj-exact", List.of("r-traj"), "traj-exact", "DEV", "EXACT", Boolean.TRUE, Boolean.FALSE, null);
        var exactResult = fixture.importer.importFromRuns(fixture.evaluation, exactDraft, "owner");
        var exactBody = JsonUtil.fromJson(EvalBodies.CaseBody.class, fixture.casesByRevision.get(exactResult.revision().id).get(0).bodyJson);
        assertEquals("EXACT", exactBody.reference.trajectory.get(0).argMatchMode);
        assertEquals("IGNORE", exactBody.reference.trajectory.get(1).argMatchMode);

        var disabledDraft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-traj-off", List.of("r-traj"), "traj-off", "DEV", "SUBSET", Boolean.FALSE, Boolean.FALSE, null);
        var disabledResult = fixture.importer.importFromRuns(fixture.evaluation, disabledDraft, "owner");
        var disabledBody = JsonUtil.fromJson(EvalBodies.CaseBody.class, fixture.casesByRevision.get(disabledResult.revision().id).get(0).bodyJson);
        assertNull(disabledBody.reference.trajectory);
    }

    @Test
    void extractsMockResponsesWithTruncationInvalidArgsAndSkipsEmptyResults() {
        var fixture = new Fixture();
        var longResult = "A".repeat(10_500);
        var run = completedRun("r-mock", "agent-1", "Fetch", "Done", List.of(
            userEntry("Fetch"),
            toolCallEntry("lookup", "{\"id\":1}", longResult),
            toolCallEntry("no_result_tool", "{\"id\":2}", null),
            toolCallEntry("blank_result_tool", "{\"id\":3}", "   "),
            toolCallEntry("bad_args_tool", "{invalid", "{\"token\":\"tok_abcdef123456\"}")
        ));
        fixture.putRun(run);

        var draft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-mock", List.of("r-mock"), "mock-set", "DEV", "SUBSET", Boolean.FALSE, Boolean.TRUE, null);
        var result = fixture.importer.importFromRuns(fixture.evaluation, draft, "owner");

        var body = JsonUtil.fromJson(EvalBodies.CaseBody.class, fixture.casesByRevision.get(result.revision().id).get(0).bodyJson);
        assertNotNull(body.environment);
        assertEquals(2, body.environment.mockResponses.size());

        var rule0 = body.environment.mockResponses.get(0);
        assertEquals("lookup", rule0.toolName);
        assertEquals("SUBSET", rule0.argMatchMode);
        assertEquals("{\"id\":1}", rule0.argsJson);
        assertEquals(10_240, rule0.response.length());

        var rule1 = body.environment.mockResponses.get(1);
        assertEquals("bad_args_tool", rule1.toolName);
        assertEquals("SUBSET", rule1.argMatchMode);
        assertNull(rule1.argsJson);
        assertEquals("{\"token\":\"[REDACTED]\"}", rule1.response);

        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("truncated") && w.contains("lookup")));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("bad_args_tool") && w.contains("mock_response")));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("redacted credential-like text")));
    }

    @Test
    void redactsCredentialsWithoutBreakingJsonValidity() throws Exception {
        var fixture = new Fixture();
        var secretBearer = "Bearer eyJhbGciOiJIUzI1NiJ9.payload";
        var secretSk = "sk-proj-1234567890abcdef";
        var secretApiKey = "my_secret_key_99999";
        var run = completedRun(
            "r-sec",
            "agent-1",
            "Call with " + secretBearer + " and api_key=" + secretApiKey,
            "Used key " + secretSk,
            List.of(
                userEntry("Call with " + secretBearer + " and api_key=" + secretApiKey),
                toolCallEntry("http_call",
                    "{\"authorization\":\"" + secretBearer + "\",\"api_key\":\"" + secretApiKey + "\",\"note\":\"use " + secretSk + "\"}",
                    "{\"ok\":true,\"header\":\"" + secretBearer + "\"}")
            )
        );
        fixture.putRun(run);

        var draft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-sec", List.of("r-sec"), "sec", "DEV", "SUBSET", Boolean.TRUE, Boolean.TRUE, null);
        var result = fixture.importer.importFromRuns(fixture.evaluation, draft, "owner");

        var caseJson = fixture.casesByRevision.get(result.revision().id).get(0).bodyJson;
        assertFalse(caseJson.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertFalse(caseJson.contains(secretSk));
        assertFalse(caseJson.contains(secretApiKey));

        var body = JsonUtil.fromJson(EvalBodies.CaseBody.class, caseJson);
        assertTrue(body.input.text.contains("[REDACTED]"));
        assertTrue(body.reference.output.contains("[REDACTED]"));

        var argsNode = JsonUtil.OBJECT_MAPPER.readTree(body.reference.trajectory.get(0).argsJson);
        assertEquals("[REDACTED]", argsNode.get("authorization").textValue());
        assertEquals("[REDACTED]", argsNode.get("api_key").textValue());
        assertEquals("use [REDACTED]", argsNode.get("note").textValue());

        var mockNode = JsonUtil.OBJECT_MAPPER.readTree(body.environment.mockResponses.get(0).response);
        assertEquals("[REDACTED]", mockNode.get("header").textValue());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("r-sec") && w.contains("redacted")));
        assertTrue(result.warnings().stream().noneMatch(w -> w.contains(secretSk) || w.contains(secretApiKey)));
    }

    @Test
    void enforcesPermissionsAndValidationConstraints() {
        var fixture = new Fixture();

        doThrow(new ForbiddenException("run belongs to another user, id=forbidden-run"))
            .when(fixture.agentRunService).requireReadable("forbidden-run", "owner");
        doThrow(new NotFoundException("run not found, id=missing-run"))
            .when(fixture.agentRunService).requireReadable("missing-run", "owner");

        assertThrows(ForbiddenException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-forb", List.of("forbidden-run")), "owner"));
        assertThrows(NotFoundException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-miss", List.of("missing-run")), "owner"));

        fixture.putRun(completedRun("wrong-agent", "other-agent", "hi", "ok", null));
        var wrongAgentErr = assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-agent", List.of("wrong-agent")), "owner"));
        assertTrue(wrongAgentErr.getMessage().contains("wrong-agent"));

        var running = completedRun("not-done", "agent-1", "hi", "ok", null);
        running.status = RunStatus.RUNNING;
        fixture.putRun(running);
        var statusErr = assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-status", List.of("not-done")), "owner"));
        assertTrue(statusErr.getMessage().contains("not-done"));

        fixture.putRun(completedRun("blank-in", "agent-1", "   ", "ok", null));
        var inputErr = assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-blank", List.of("blank-in")), "owner"));
        assertTrue(inputErr.getMessage().contains("blank-in"));

        assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft(" ", List.of("r1")), "owner"));
        assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k".repeat(201), List.of("r1")), "owner"));
        assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-empty", List.of()), "owner"));
        assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-blank-id", List.of("r1", " ")), "owner"));

        var tooMany = new ArrayList<String>(201);
        for (int i = 0; i < 201; i++) tooMany.add("run-" + i);
        assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-201", tooMany), "owner"));

        assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation,
            new EvalFromRunsImporter.ImportFromRunsDraft("k-split", List.of("r1"), null, "INVALID", null, null, null, null),
            "owner"));
        assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation,
            new EvalFromRunsImporter.ImportFromRunsDraft("k-mode", List.of("r1"), null, "DEV", "REGEX", null, null, null),
            "owner"));
    }

    @Test
    void rejectsOversizedTurnsAndLinesWithRunId() {
        var fixture = new Fixture();

        var sixteenUsers = new ArrayList<TranscriptEntry>();
        for (int i = 0; i < 16; i++) sixteenUsers.add(userEntry("turn " + i));
        fixture.putRun(completedRun("too-many-turns", "agent-1", "turn 0", "ok", sixteenUsers));
        var turnsErr = assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-16turns", List.of("too-many-turns")), "owner"));
        assertTrue(turnsErr.getMessage().contains("too-many-turns"));

        fixture.putRun(completedRun("too-long-turn", "agent-1", "hi", "ok", List.of(
            userEntry("short"),
            userEntry("x".repeat(8001))
        )));
        var longTurnErr = assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-longturn", List.of("too-long-turn")), "owner"));
        assertTrue(longTurnErr.getMessage().contains("too-long-turn"));

        fixture.putRun(completedRun("too-big-line", "agent-1", "x".repeat(EvalDatasetParser.MAX_LINE_BYTES + 100), "ok", null));
        var bigLineErr = assertThrows(BadRequestException.class, () -> fixture.importer.importFromRuns(
            fixture.evaluation, simpleDraft("k-bigline", List.of("too-big-line")), "owner"));
        assertTrue(bigLineErr.getMessage().contains("too-big-line"));
    }

    @Test
    void handlesBatchDuplicatesManifestAndIdempotency() {
        var fixture = new Fixture();
        fixture.putRun(completedRun("r1", "agent-1", "q1", "a1", null));
        fixture.putRun(completedRun("r2", "agent-1", "q2", "a2", null));

        var firstDraft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-idem", List.of("r2", "r1", "r2", "r1"), null, "DEV", "SUBSET", Boolean.TRUE, Boolean.FALSE, List.of("batch-1"));
        var first = fixture.importer.importFromRuns(fixture.evaluation, firstDraft, "owner");

        assertTrue(first.created());
        assertEquals(2, first.importedCount());
        assertEquals(List.of("r2", "r1"), first.skippedDuplicateRunIds());
        assertTrue(first.alreadyInPreviousRevisionRunIds().isEmpty());
        assertEquals("req-idem", first.revision().requestKey);
        assertNotNull(first.revision().requestHash);

        var manifest = JsonUtil.toMap(first.revision().manifestJson);
        assertEquals("from-runs", manifest.get("source"));
        assertEquals(List.of("r2", "r1"), manifest.get("source_agent_run_ids"));
        assertEquals("req-idem", manifest.get("request_key"));
        assertEquals("owner", manifest.get("imported_by"));
        assertEquals(2, ((Number) manifest.get("case_count")).intValue());
        assertNotNull(manifest.get("splits"));
        assertTrue(manifest.get("name").toString().startsWith("from-runs-"));

        var replay = fixture.importer.importFromRuns(fixture.evaluation, firstDraft, "owner");
        assertFalse(replay.created());
        assertEquals(first.revision().id, replay.revision().id);
        assertEquals(2, replay.importedCount());
        assertEquals(List.of("r2", "r1"), replay.skippedDuplicateRunIds());
        assertEquals(1, fixture.revisions.size());

        var conflictDraft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-idem", List.of("r1", "r2"), null, "DEV", "SUBSET", Boolean.TRUE, Boolean.FALSE, List.of("batch-1"));
        assertThrows(ConflictException.class, () -> fixture.importer.importFromRuns(fixture.evaluation, conflictDraft, "owner"));
    }

    @Test
    void reportsCrossRevisionOverlapAndIgnoresJsonlPreviousRevision() {
        var fixture = new Fixture();
        fixture.putRun(completedRun("r1", "agent-1", "q1", "a1", null));
        fixture.putRun(completedRun("r2", "agent-1", "q2", "a2", null));
        fixture.putRun(completedRun("r3", "agent-1", "q3", "a3", null));

        var first = fixture.importer.importFromRuns(fixture.evaluation, simpleDraft("req-first", List.of("r2", "r1")), "owner");
        var secondDraft = new EvalFromRunsImporter.ImportFromRunsDraft(
            "req-second", List.of("r3", "r1", "r2"), "second-rev", "HOLDOUT", "EXACT", Boolean.TRUE, Boolean.FALSE, null);
        var second = fixture.importer.importFromRuns(fixture.evaluation, secondDraft, "owner");

        assertTrue(second.created());
        assertEquals(2, second.revision().revision);
        assertEquals(List.of("r1", "r2"), second.alreadyInPreviousRevisionRunIds());
        assertNotEquals(first.revision().requestHash, second.revision().requestHash);

        var secondReplay = fixture.importer.importFromRuns(fixture.evaluation, secondDraft, "owner");
        assertFalse(secondReplay.created());
        assertEquals(second.revision().id, secondReplay.revision().id);
        assertEquals(List.of("r1", "r2"), secondReplay.alreadyInPreviousRevisionRunIds());

        var jsonlPrevious = new DatasetRevisionEntity();
        jsonlPrevious.id = "rev-jsonl";
        jsonlPrevious.evaluationId = fixture.evaluation.id;
        jsonlPrevious.revision = 3;
        jsonlPrevious.status = "READY";
        jsonlPrevious.caseCount = 1;
        jsonlPrevious.manifestJson = "{\"schema_version\":\"core-ai-eval/v1\",\"name\":\"upload.jsonl\"}";
        fixture.revisions.add(0, jsonlPrevious);

        var third = fixture.importer.importFromRuns(fixture.evaluation, simpleDraft("req-after-jsonl", List.of("r1")), "owner");
        assertTrue(third.alreadyInPreviousRevisionRunIds().isEmpty());
    }

    @Test
    void handlesConcurrentInsertRaceByReturningExistingRevision() {
        var evaluationStore = mock(EvaluationStore.class);
        var agentRunService = mock(AgentRunService.class);
        var importer = new EvalFromRunsImporter();
        importer.evaluationStore = evaluationStore;
        importer.parser = new EvalDatasetParser();
        importer.agentRunService = agentRunService;

        var evaluation = new EvaluationEntity();
        evaluation.id = "eval-race";
        evaluation.agentId = "agent-1";
        evaluation.ownerId = "owner";

        var run = completedRun("r1", "agent-1", "hi", "hello", null);
        when(agentRunService.requireReadable("r1", "owner")).thenReturn(run);
        when(evaluationStore.listDatasetRevisions("eval-race")).thenReturn(List.of());
        when(evaluationStore.nextDatasetRevision("eval-race")).thenReturn(1);

        var draft = simpleDraft("race-key", List.of("r1"));
        var racedRevision = new DatasetRevisionEntity();
        racedRevision.id = "rev-winner";
        racedRevision.evaluationId = "eval-race";
        racedRevision.revision = 1;
        racedRevision.caseCount = 1;
        racedRevision.requestKey = "race-key";

        var lookupCount = new AtomicInteger(0);
        when(evaluationStore.findDatasetRevisionByRequestKey("eval-race", "owner", "race-key")).thenAnswer(inv -> {
            if (lookupCount.getAndIncrement() == 0) return Optional.empty();
            return Optional.of(racedRevision);
        });
        doAnswer(inv -> {
            DatasetRevisionEntity attempted = inv.getArgument(0);
            racedRevision.requestHash = attempted.requestHash;
            throw new IllegalStateException("duplicate key value violates unique constraint");
        }).when(evaluationStore).insertDatasetRevision(any());

        var result = importer.importFromRuns(evaluation, draft, "owner");
        assertFalse(result.created());
        assertEquals("rev-winner", result.revision().id);
        verify(evaluationStore, never()).insertCases(any());
    }

    @Test
    void evaluationServiceChecksManageBeforeSourceRunsAndAuditsOnlyOnCreate() {
        var evaluationStore = mock(EvaluationStore.class);
        var permissionService = mock(PermissionService.class);
        var fromRunsImporter = mock(EvalFromRunsImporter.class);
        var auditStore = mock(EvalAuditStore.class);

        var service = new EvaluationService();
        service.evaluationStore = evaluationStore;
        service.permissionService = permissionService;
        service.fromRunsImporter = fromRunsImporter;
        service.auditStore = auditStore;

        var evaluation = new EvaluationEntity();
        evaluation.id = "eval-1";
        evaluation.ownerId = "owner";
        evaluation.agentId = "agent-1";

        when(permissionService.isApiUser("attacker")).thenReturn(Boolean.FALSE);
        doThrow(new ForbiddenException("missing permission"))
            .when(permissionService).check("attacker", PermissionCodes.EVALUATION_MANAGE);

        var draft = simpleDraft("k1", List.of("r1"));
        assertThrows(ForbiddenException.class, () -> service.importFromRuns("eval-1", draft, "attacker"));
        verifyNoInteractions(fromRunsImporter);
        verifyNoInteractions(auditStore);

        when(permissionService.isApiUser("owner")).thenReturn(Boolean.FALSE);
        when(evaluationStore.getEvaluation("eval-1")).thenReturn(Optional.of(evaluation));

        var rev = new DatasetRevisionEntity();
        rev.id = "rev-1";
        when(fromRunsImporter.importFromRuns(evaluation, draft, "owner"))
            .thenReturn(new EvalFromRunsImporter.ImportFromRunsResult(rev, 1, List.of(), List.of(), List.of(), true))
            .thenReturn(new EvalFromRunsImporter.ImportFromRunsResult(rev, 1, List.of(), List.of(), List.of(), false));

        service.importFromRuns("eval-1", draft, "owner");
        service.importFromRuns("eval-1", draft, "owner");

        verify(auditStore, times(1)).record(eq("eval-1"), eq(null), eq("owner"), eq("DATASET_IMPORTED"), eq("rev-1"));
    }

    private static final class Fixture {
        final EvaluationStore evaluationStore = mock(EvaluationStore.class);
        final AgentRunService agentRunService = mock(AgentRunService.class);
        final EvalFromRunsImporter importer = new EvalFromRunsImporter();
        final EvaluationEntity evaluation = new EvaluationEntity();

        final List<DatasetRevisionEntity> revisions = new ArrayList<>();
        final Map<String, List<EvalCaseEntity>> casesByRevision = new LinkedHashMap<>();
        final Map<String, AgentRun> runs = new LinkedHashMap<>();
        final AtomicInteger nextRev = new AtomicInteger(1);

        Fixture() {
            evaluation.id = "eval-1";
            evaluation.agentId = "agent-1";
            evaluation.ownerId = "owner";

            importer.evaluationStore = evaluationStore;
            importer.parser = new EvalDatasetParser();
            importer.agentRunService = agentRunService;

            when(evaluationStore.nextDatasetRevision(evaluation.id)).thenAnswer(i -> nextRev.getAndIncrement());
            when(evaluationStore.listDatasetRevisions(evaluation.id)).thenAnswer(i -> List.copyOf(revisions));
            when(evaluationStore.findDatasetRevisionByRequestKey(eq(evaluation.id), anyString(), anyString())).thenAnswer(i -> {
                String actor = i.getArgument(1);
                String key = i.getArgument(2);
                return revisions.stream()
                    .filter(r -> actor.equals(r.createdBy) && key.equals(r.requestKey))
                    .findFirst();
            });
            doAnswer(i -> {
                DatasetRevisionEntity rev = i.getArgument(0);
                revisions.add(0, rev);
                return null;
            }).when(evaluationStore).insertDatasetRevision(any());
            doAnswer(i -> {
                List<EvalCaseEntity> cases = i.getArgument(0);
                if (!cases.isEmpty()) {
                    casesByRevision.put(cases.get(0).datasetRevisionId, new ArrayList<>(cases));
                }
                return null;
            }).when(evaluationStore).insertCases(any());
            when(agentRunService.requireReadable(anyString(), anyString())).thenAnswer(i -> {
                String runId = i.getArgument(0);
                var run = runs.get(runId);
                if (run == null) throw new NotFoundException("run not found, id=" + runId);
                return run;
            });
        }

        void putRun(AgentRun run) {
            runs.put(run.id, run);
        }
    }
}
