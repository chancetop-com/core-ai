package ai.core.server.evaluation.service;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.evaluation.EvalHashing;
import ai.core.server.evaluation.domain.DatasetRevisionEntity;
import ai.core.server.evaluation.domain.EvalCaseEntity;
import ai.core.server.evaluation.domain.EvaluationEntity;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.server.run.AgentRunService;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;

import java.io.IOException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Imports completed production AgentRun records into an immutable evaluation dataset revision.
 *
 * @author stephen
 */
public class EvalFromRunsImporter {
    private static final int MAX_REQUEST_KEY_LENGTH = 200;
    private static final int MAX_RUN_IDS = 200;
    private static final String DEFAULT_SPLIT = "DEV";
    private static final String DEFAULT_ARG_MATCH_MODE = "SUBSET";
    private static final String SOURCE_FROM_RUNS = "from-runs";
    private static final String IMPORTED_TAG = "imported:from-runs";
    private static final Set<String> ALLOWED_SPLITS = Set.of("DEV", "VALIDATION", "HOLDOUT");
    private static final Set<String> ALLOWED_ARG_MATCH_MODES = Set.of("EXACT", "SUBSET", "IGNORE");
    private static final DateTimeFormatter DEFAULT_NAME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    @Inject
    EvaluationStore evaluationStore;
    @Inject
    EvalDatasetParser parser;
    @Inject
    AgentRunService agentRunService;

    public ImportFromRunsResult importFromRuns(EvaluationEntity evaluation, ImportFromRunsDraft draft, String actorId) {
        var normalized = validateAndNormalize(draft);
        var requestHash = requestHash(evaluation.id, actorId, normalized);
        var existing = evaluationStore.findDatasetRevisionByRequestKey(evaluation.id, actorId, normalized.requestKey).orElse(null);
        if (existing != null) {
            return replayResult(evaluation.id, existing, requestHash, normalized);
        }

        var runs = loadAndValidateRuns(evaluation, normalized.uniqueRunIds, actorId);
        var warnings = new ArrayList<String>();
        var extractionOptions = new EvalFromRunsCaseExtractor.ExtractionOptions(
            normalized.split, normalized.defaultArgMatchMode, normalized.includeTrajectory,
            normalized.includeMockResponses, normalized.tags);
        var jsonl = EvalFromRunsCaseExtractor.buildJsonl(runs, extractionOptions, warnings);
        var parsed = parseJsonl(jsonl, normalized.uniqueRunIds);
        var alreadyInPrevious = findPreviousRevisionOverlap(evaluation.id, null, normalized.uniqueRunIds);

        var revision = buildRevision(evaluation.id, normalized, requestHash, parsed.cases, actorId);
        var cases = buildCaseEntities(revision.id, parsed.cases);
        try {
            evaluationStore.insertDatasetRevision(revision);
        } catch (RuntimeException e) {
            var raced = evaluationStore.findDatasetRevisionByRequestKey(evaluation.id, actorId, normalized.requestKey).orElse(null);
            if (raced != null) {
                return replayResult(evaluation.id, raced, requestHash, normalized);
            }
            throw e;
        }
        evaluationStore.insertCases(cases);
        return new ImportFromRunsResult(revision, parsed.cases.size(),
            List.copyOf(normalized.skippedDuplicateRunIds), List.copyOf(alreadyInPrevious), List.copyOf(warnings), true);
    }

    private DatasetRevisionEntity buildRevision(String evaluationId, NormalizedRequest normalized, String requestHash,
                                                List<EvalDatasetParser.ParsedCase> parsedCases, String actorId) {
        var now = ZonedDateTime.now();
        var effectiveName = normalized.requestedName.isEmpty()
            ? SOURCE_FROM_RUNS + "-" + now.format(DEFAULT_NAME_FORMATTER)
            : normalized.requestedName;
        var manifest = buildManifest(effectiveName, normalized, parsedCases, actorId, now);
        var revision = new DatasetRevisionEntity();
        revision.id = UUID.randomUUID().toString();
        revision.evaluationId = evaluationId;
        revision.revision = evaluationStore.nextDatasetRevision(evaluationId);
        revision.status = "READY";
        revision.caseCount = parsedCases.size();
        revision.createdBy = actorId;
        revision.createdAt = now;
        revision.requestKey = normalized.requestKey;
        revision.requestHash = requestHash;
        revision.manifestJson = JsonUtil.toJson(manifest);
        revision.contentHash = contentHash(effectiveName, normalized.uniqueRunIds, parsedCases);
        return revision;
    }

    private NormalizedRequest validateAndNormalize(ImportFromRunsDraft draft) {
        if (draft == null) throw new BadRequestException("request is required");
        var requestKey = validateRequestKey(draft.requestKey());
        var runIdPartition = validateAndDeduplicateRunIds(draft.agentRunIds());
        var split = validateSplit(draft.split());
        var argMatchMode = validateArgMatchMode(draft.defaultArgMatchMode());
        var includeTrajectory = draft.includeTrajectory() == null || draft.includeTrajectory();
        var includeMockResponses = Boolean.TRUE.equals(draft.includeMockResponses());
        var requestedName = draft.name() == null || draft.name().isBlank() ? "" : draft.name().trim();
        var tags = normalizeTags(draft.tags());
        return new NormalizedRequest(
            requestKey,
            runIdPartition.uniqueRunIds(),
            runIdPartition.skippedDuplicateRunIds(),
            requestedName,
            split,
            argMatchMode,
            includeTrajectory,
            includeMockResponses,
            tags);
    }

    private String validateRequestKey(String requestKey) {
        if (requestKey == null || requestKey.isBlank()) throw new BadRequestException("request_key is required");
        var trimmed = requestKey.trim();
        if (trimmed.length() > MAX_REQUEST_KEY_LENGTH) {
            throw new BadRequestException("request_key must not exceed " + MAX_REQUEST_KEY_LENGTH + " characters");
        }
        return trimmed;
    }

    private RunIdPartition validateAndDeduplicateRunIds(List<String> agentRunIds) {
        if (agentRunIds == null || agentRunIds.isEmpty()) {
            throw new BadRequestException("agent_run_ids is required");
        }
        var seen = new LinkedHashSet<String>(agentRunIds.size());
        var duplicates = new LinkedHashSet<String>();
        for (var rawId : agentRunIds) {
            if (rawId == null || rawId.isBlank()) {
                throw new BadRequestException("agent_run_ids must not contain blank id");
            }
            var trimmed = rawId.trim();
            if (!seen.add(trimmed)) {
                duplicates.add(trimmed);
            }
        }
        if (seen.size() > MAX_RUN_IDS) {
            throw new BadRequestException("agent_run_ids must contain at most " + MAX_RUN_IDS + " unique runs");
        }
        return new RunIdPartition(new ArrayList<>(seen), new ArrayList<>(duplicates));
    }

    private String validateSplit(String split) {
        if (split == null || split.isBlank()) return DEFAULT_SPLIT;
        var trimmed = split.trim();
        if (!ALLOWED_SPLITS.contains(trimmed)) {
            throw new BadRequestException("split must be one of DEV, VALIDATION, HOLDOUT");
        }
        return trimmed;
    }

    private String validateArgMatchMode(String mode) {
        if (mode == null || mode.isBlank()) return DEFAULT_ARG_MATCH_MODE;
        var trimmed = mode.trim();
        if (!ALLOWED_ARG_MATCH_MODES.contains(trimmed)) {
            throw new BadRequestException("default_arg_match_mode must be one of EXACT, SUBSET, IGNORE");
        }
        return trimmed;
    }

    private List<String> normalizeTags(List<String> rawTags) {
        var tags = new LinkedHashSet<String>();
        if (rawTags != null) {
            for (var tag : rawTags) {
                if (tag != null && !tag.isBlank()) {
                    tags.add(tag.trim());
                }
            }
        }
        tags.add(IMPORTED_TAG);
        return new ArrayList<>(tags);
    }

    private List<AgentRun> loadAndValidateRuns(EvaluationEntity evaluation, List<String> runIds, String actorId) {
        var runs = new ArrayList<AgentRun>(runIds.size());
        for (var runId : runIds) {
            var run = agentRunService.requireReadable(runId, actorId);
            if (!Objects.equals(evaluation.agentId, run.agentId)) {
                throw new BadRequestException("agent run " + runId + " does not belong to evaluation agent " + evaluation.agentId);
            }
            if (run.status != RunStatus.COMPLETED) {
                throw new BadRequestException("agent run " + runId + " must be COMPLETED, actual status=" + run.status);
            }
            if (run.input == null || run.input.isBlank()) {
                throw new BadRequestException("agent run " + runId + " has blank input");
            }
            runs.add(run);
        }
        return runs;
    }

    private EvalDatasetParser.ParsedDataset parseJsonl(String jsonl, List<String> runIds) {
        try {
            return parser.parse(jsonl);
        } catch (EvalValidationException e) {
            var runId = extractLineRunId(e.field, runIds);
            var message = runId != null
                ? "imported dataset validation failed for run " + runId + ": " + e.getMessage()
                : "imported dataset validation failed: " + e.getMessage();
            throw new BadRequestException(message, "BAD_REQUEST", e);
        }
    }

    private String extractLineRunId(String field, List<String> runIds) {
        if (field == null || !field.startsWith("line ")) return null;
        int start = "line ".length();
        int end = start;
        while (end < field.length() && Character.isDigit(field.charAt(end))) {
            end++;
        }
        if (end == start) return null;
        int lineNumber = Integer.parseInt(field.substring(start, end));
        if (lineNumber < 1 || lineNumber > runIds.size()) return null;
        return runIds.get(lineNumber - 1);
    }

    private ImportFromRunsResult replayResult(String evaluationId, DatasetRevisionEntity existing,
                                              String requestHash, NormalizedRequest normalized) {
        if (!Objects.equals(existing.requestHash, requestHash)) {
            throw new ConflictException("idempotency key was already used with a different request");
        }
        var alreadyInPrevious = findPreviousRevisionOverlap(evaluationId, existing.revision, normalized.uniqueRunIds);
        int importedCount = existing.caseCount == null ? normalized.uniqueRunIds.size() : existing.caseCount;
        return new ImportFromRunsResult(
            existing,
            importedCount,
            List.copyOf(normalized.skippedDuplicateRunIds),
            List.copyOf(alreadyInPrevious),
            List.of(),
            false);
    }

    private List<String> findPreviousRevisionOverlap(String evaluationId, Integer beforeRevision, List<String> runIds) {
        var revisions = evaluationStore.listDatasetRevisions(evaluationId);
        if (revisions == null || revisions.isEmpty()) return List.of();
        DatasetRevisionEntity previous = null;
        for (var rev : revisions) {
            if (beforeRevision == null || rev.revision != null && rev.revision < beforeRevision) {
                previous = rev;
                break;
            }
        }
        if (previous == null || previous.manifestJson == null || previous.manifestJson.isBlank()) return List.of();
        var previousRunIds = readSourceAgentRunIds(previous.manifestJson);
        if (previousRunIds.isEmpty()) return List.of();
        var overlap = new ArrayList<String>();
        for (var runId : runIds) {
            if (previousRunIds.contains(runId)) overlap.add(runId);
        }
        return overlap;
    }

    private Set<String> readSourceAgentRunIds(String manifestJson) {
        try {
            var root = JsonUtil.OBJECT_MAPPER.readTree(manifestJson);
            if (root == null || !root.isObject()) return Set.of();
            var idsNode = root.get("source_agent_run_ids");
            if (idsNode == null || !idsNode.isArray()) return Set.of();
            var ids = new LinkedHashSet<String>(idsNode.size());
            for (var item : idsNode) {
                if (item.isTextual() && !item.textValue().isBlank()) {
                    ids.add(item.textValue());
                }
            }
            return ids;
        } catch (IOException e) {
            return Set.of();
        }
    }

    private String requestHash(String evaluationId, String actorId, NormalizedRequest request) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("evaluation_id", evaluationId);
        payload.put("actor_id", actorId);
        payload.put("agent_run_ids", request.uniqueRunIds);
        payload.put("name", request.requestedName);
        payload.put("split", request.split);
        payload.put("default_arg_match_mode", request.defaultArgMatchMode);
        payload.put("include_trajectory", request.includeTrajectory);
        payload.put("include_mock_responses", request.includeMockResponses);
        payload.put("tags", request.tags);
        return EvalHashing.hashObject(payload);
    }

    private Map<String, Object> buildManifest(String name, NormalizedRequest request,
                                              List<EvalDatasetParser.ParsedCase> cases,
                                              String actorId, ZonedDateTime now) {
        var manifest = new LinkedHashMap<String, Object>();
        manifest.put("schema_version", "core-ai-eval/v1");
        manifest.put("name", name);
        manifest.put("source", SOURCE_FROM_RUNS);
        manifest.put("source_agent_run_ids", request.uniqueRunIds);
        manifest.put("case_count", cases.size());
        manifest.put("splits", splitCounts(cases));
        manifest.put("imported_by", actorId);
        manifest.put("imported_at", now.toString());
        manifest.put("split", request.split);
        manifest.put("default_arg_match_mode", request.defaultArgMatchMode);
        manifest.put("include_trajectory", request.includeTrajectory);
        manifest.put("include_mock_responses", request.includeMockResponses);
        manifest.put("tags", request.tags);
        manifest.put("request_key", request.requestKey);
        return manifest;
    }

    private String contentHash(String name, List<String> sourceRunIds, List<EvalDatasetParser.ParsedCase> cases) {
        var sorted = new ArrayList<>(cases);
        sorted.sort(Comparator.comparing(EvalDatasetParser.ParsedCase::caseId));
        var hashes = new ArrayList<String>(sorted.size());
        for (var item : sorted) {
            hashes.add(item.caseId() + ":" + item.caseHash());
        }
        var payload = new LinkedHashMap<String, Object>();
        payload.put("schema_version", "core-ai-eval/v1");
        payload.put("name", name);
        payload.put("source", SOURCE_FROM_RUNS);
        payload.put("source_agent_run_ids", sourceRunIds);
        payload.put("cases", hashes);
        return EvalHashing.hashObject(payload);
    }

    private Map<String, Integer> splitCounts(List<EvalDatasetParser.ParsedCase> cases) {
        var counts = new LinkedHashMap<String, Integer>();
        for (var item : cases) counts.merge(item.split(), 1, Integer::sum);
        return counts;
    }

    private List<EvalCaseEntity> buildCaseEntities(String datasetRevisionId, List<EvalDatasetParser.ParsedCase> parsedCases) {
        var cases = new ArrayList<EvalCaseEntity>(parsedCases.size());
        for (var item : parsedCases) {
            var entity = new EvalCaseEntity();
            entity.id = UUID.randomUUID().toString();
            entity.datasetRevisionId = datasetRevisionId;
            entity.caseId = item.caseId();
            entity.caseHash = item.caseHash();
            entity.split = item.split();
            entity.weight = item.weight();
            entity.bodyJson = item.bodyJson();
            cases.add(entity);
        }
        return cases;
    }

    private record RunIdPartition(List<String> uniqueRunIds, List<String> skippedDuplicateRunIds) {
    }

    private record NormalizedRequest(
        String requestKey,
        List<String> uniqueRunIds,
        List<String> skippedDuplicateRunIds,
        String requestedName,
        String split,
        String defaultArgMatchMode,
        boolean includeTrajectory,
        boolean includeMockResponses,
        List<String> tags
    ) {
    }

    public record ImportFromRunsDraft(
        String requestKey,
        List<String> agentRunIds,
        String name,
        String split,
        String defaultArgMatchMode,
        Boolean includeTrajectory,
        Boolean includeMockResponses,
        List<String> tags
    ) {
    }

    public record ImportFromRunsResult(
        DatasetRevisionEntity revision,
        int importedCount,
        List<String> skippedDuplicateRunIds,
        List<String> alreadyInPreviousRevisionRunIds,
        List<String> warnings,
        boolean created
    ) {
    }
}
