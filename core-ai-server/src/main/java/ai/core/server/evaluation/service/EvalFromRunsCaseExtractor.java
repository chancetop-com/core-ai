package ai.core.server.evaluation.service;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.BadRequestException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Extracts and redacts snake_case JSONL case definitions from completed production AgentRun records.
 *
 * @author stephen
 */
final class EvalFromRunsCaseExtractor {
    private static final int MAX_MOCK_RESPONSE_CHARS = 10_240;
    private static final String MOCK_ARG_MATCH_MODE = "SUBSET";

    static String buildJsonl(List<AgentRun> runs, ExtractionOptions options, List<String> warnings) {
        var lines = new ArrayList<String>(runs.size());
        for (var run : runs) {
            lines.add(JsonUtil.toJson(extractCaseMap(run, options, warnings)));
        }
        return String.join("\n", lines);
    }

    private static Map<String, Object> extractCaseMap(AgentRun run, ExtractionOptions options, List<String> warnings) {
        var tracker = new RedactionTracker();
        var trajectory = EvalTrajectoryExtractor.fromAgentRun(run);
        var caseMap = new LinkedHashMap<String, Object>();
        caseMap.put("case_id", "run-" + run.id);
        caseMap.put("input", extractInput(run, tracker));

        var reference = extractReference(run, trajectory, options, tracker, warnings);
        if (!reference.isEmpty()) {
            caseMap.put("reference", reference);
        }

        if (options.includeMockResponses()) {
            var mockRules = extractMockResponses(run, trajectory, tracker, warnings);
            if (!mockRules.isEmpty()) {
                var environment = new LinkedHashMap<String, Object>();
                environment.put("mock_responses", mockRules);
                caseMap.put("environment", environment);
            }
        }

        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("split", options.split());
        metadata.put("tags", options.tags());
        caseMap.put("metadata", metadata);

        if (tracker.redacted) {
            warnings.add("run " + run.id + ": redacted credential-like text");
        }
        return caseMap;
    }

    private static Map<String, Object> extractInput(AgentRun run, RedactionTracker tracker) {
        var userMessages = collectUserMessages(run.transcript);
        var input = new LinkedHashMap<String, Object>();
        if (userMessages.size() <= 1) {
            input.put("mode", "SINGLE_TURN");
            input.put("text", redactText(run.input, tracker));
            return input;
        }
        if (userMessages.size() > EvalDatasetExtensionParser.MAX_USER_TURNS) {
            throw new BadRequestException("agent run " + run.id + " has " + userMessages.size()
                + " user turns, exceeding maximum " + EvalDatasetExtensionParser.MAX_USER_TURNS);
        }
        var turns = new ArrayList<String>(userMessages.size());
        for (int i = 0; i < userMessages.size(); i++) {
            var redacted = redactText(userMessages.get(i), tracker);
            if (redacted.length() > EvalDatasetExtensionParser.MAX_PROMPT_CHARS) {
                throw new BadRequestException("agent run " + run.id + " user turn[" + i + "] exceeds "
                    + EvalDatasetExtensionParser.MAX_PROMPT_CHARS + " characters");
            }
            turns.add(redacted);
        }
        input.put("mode", "SCRIPTED_TURNS");
        input.put("turns", turns);
        return input;
    }

    private static List<String> collectUserMessages(List<TranscriptEntry> transcript) {
        if (transcript == null || transcript.isEmpty()) return List.of();
        var messages = new ArrayList<String>();
        for (var entry : transcript) {
            if (entry != null && "user".equalsIgnoreCase(entry.role)
                && entry.content != null && !entry.content.isBlank()) {
                messages.add(entry.content);
            }
        }
        return messages;
    }

    private static Map<String, Object> extractReference(AgentRun run, EvalBodies.EvalTrajectory trajectory,
                                                        ExtractionOptions options, RedactionTracker tracker,
                                                        List<String> warnings) {
        var reference = new LinkedHashMap<String, Object>();
        if (run.output != null && !run.output.isBlank()) {
            reference.put("output", redactText(run.output, tracker));
        }
        if (trajectory != null && trajectory.toolCalls != null && options.includeTrajectory()) {
            var expectedCalls = extractExpectedTrajectory(run, trajectory.toolCalls, options.defaultArgMatchMode(), tracker, warnings);
            if (!expectedCalls.isEmpty()) {
                reference.put("trajectory", expectedCalls);
            }
        }
        return reference;
    }

    private static List<Map<String, Object>> extractExpectedTrajectory(AgentRun run, List<EvalBodies.ToolCallRecord> toolCalls,
                                                                       String defaultArgMatchMode, RedactionTracker tracker,
                                                                       List<String> warnings) {
        var expected = new ArrayList<Map<String, Object>>();
        for (var call : toolCalls) {
            if (call == null || call.toolName == null || call.toolName.isBlank()) continue;
            expected.add(buildExpectedCall(run.id, call, defaultArgMatchMode, tracker, warnings));
        }
        return expected;
    }

    private static Map<String, Object> buildExpectedCall(String runId, EvalBodies.ToolCallRecord call,
                                                         String defaultArgMatchMode, RedactionTracker tracker,
                                                         List<String> warnings) {
        var item = new LinkedHashMap<String, Object>();
        item.put("tool_name", call.toolName);
        if (call.argsJson == null || call.argsJson.isBlank()) {
            item.put("arg_match_mode", defaultArgMatchMode);
            return item;
        }
        var cleaned = EvalCredentialRedactor.redactAndCanonicalizeJson(call.argsJson);
        if (!cleaned.validJson()) {
            item.put("arg_match_mode", "IGNORE");
            warnings.add("run " + runId + ": tool '" + call.toolName
                + "' has non-JSON arguments; downgraded trajectory arg_match_mode to IGNORE");
            return item;
        }
        if (cleaned.redacted()) tracker.redacted = true;
        if (cleaned.canonicalJson() != null) {
            item.put("args_json", cleaned.canonicalJson());
        }
        item.put("arg_match_mode", defaultArgMatchMode);
        return item;
    }

    private static List<Map<String, Object>> extractMockResponses(AgentRun run, EvalBodies.EvalTrajectory trajectory,
                                                                  RedactionTracker tracker, List<String> warnings) {
        if (trajectory == null || trajectory.toolCalls == null) return List.of();
        var rules = new ArrayList<Map<String, Object>>();
        for (var call : trajectory.toolCalls) {
            if (call == null || call.toolName == null || call.toolName.isBlank()
                || call.result == null || call.result.isBlank()) {
                continue;
            }
            rules.add(buildMockRule(run.id, call, tracker, warnings));
        }
        return rules;
    }

    private static Map<String, Object> buildMockRule(String runId, EvalBodies.ToolCallRecord call,
                                                     RedactionTracker tracker, List<String> warnings) {
        var rule = new LinkedHashMap<String, Object>();
        rule.put("tool_name", call.toolName);
        rule.put("arg_match_mode", MOCK_ARG_MATCH_MODE);
        attachMockArgs(runId, call, rule, tracker, warnings);
        rule.put("response", redactAndTruncateMockResponse(runId, call.toolName, call.result, tracker, warnings));
        return rule;
    }

    private static void attachMockArgs(String runId, EvalBodies.ToolCallRecord call, Map<String, Object> rule,
                                       RedactionTracker tracker, List<String> warnings) {
        if (call.argsJson == null || call.argsJson.isBlank()) return;
        var cleaned = EvalCredentialRedactor.redactAndCanonicalizeJson(call.argsJson);
        if (!cleaned.validJson()) {
            warnings.add("run " + runId + ": tool '" + call.toolName
                + "' has non-JSON arguments; omitted args_json on mock_response rule");
            return;
        }
        if (cleaned.redacted()) tracker.redacted = true;
        if (cleaned.canonicalJson() != null) {
            rule.put("args_json", cleaned.canonicalJson());
        }
    }

    private static String redactAndTruncateMockResponse(String runId, String toolName, String rawResult,
                                                        RedactionTracker tracker, List<String> warnings) {
        var redacted = redactText(rawResult, tracker);
        if (redacted.length() <= MAX_MOCK_RESPONSE_CHARS) return redacted;
        int removed = redacted.length() - MAX_MOCK_RESPONSE_CHARS;
        warnings.add("run " + runId + ": truncated mock response for tool '" + toolName
            + "' from " + redacted.length() + " to " + MAX_MOCK_RESPONSE_CHARS
            + " chars (" + removed + " chars removed)");
        return redacted.substring(0, MAX_MOCK_RESPONSE_CHARS);
    }

    private static String redactText(String text, RedactionTracker tracker) {
        var result = EvalCredentialRedactor.redactText(text);
        if (result.redacted()) tracker.redacted = true;
        return result.text();
    }

    private EvalFromRunsCaseExtractor() {
    }

    record ExtractionOptions(
        String split,
        String defaultArgMatchMode,
        boolean includeTrajectory,
        boolean includeMockResponses,
        List<String> tags
    ) {
    }

    private static final class RedactionTracker {
        boolean redacted;
    }
}
