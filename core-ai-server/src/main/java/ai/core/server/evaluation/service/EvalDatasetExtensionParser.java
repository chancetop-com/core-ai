package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.grading.deterministic.DeterministicGraderSupport;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Parses v2 trajectory references and mock tool rules from JSONL case nodes.
 *
 * @author stephen
 */
final class EvalDatasetExtensionParser {
    static final Set<String> INPUT_MODES = Set.of("SINGLE_TURN", "SCRIPTED_TURNS", "SIMULATED_SCENARIO");
    static final Set<String> SCENARIO_FIELDS = Set.of(
        "starting_prompt", "startingPrompt", "conversation_plan", "conversationPlan",
        "user_persona", "userPersona", "max_user_turns", "maxUserTurns");
    static final int DEFAULT_MAX_USER_TURNS = 5;
    static final int MIN_USER_TURNS = 1;
    static final int MAX_USER_TURNS = 15;
    static final int MAX_PROMPT_CHARS = 8000;
    static final int MAX_PERSONA_CHARS = 2000;

    private static final Set<String> TRAJECTORY_FIELDS = Set.of(
        "tool_name", "toolName", "args_json", "argsJson", "arg_match_mode", "argMatchMode");
    private static final Set<String> ARG_MATCH_MODES = Set.of("EXACT", "SUBSET", "IGNORE");
    private static final Set<String> MOCK_RULE_FIELDS = Set.of(
        "tool_name", "toolName", "arg_match_mode", "argMatchMode",
        "args_json", "argsJson", "args_pattern", "argsPattern", "response", "error");
    private static final Set<String> MOCK_MATCH_MODES = Set.of("EXACT", "SUBSET", "REGEX");

    static String parseInputMode(JsonNode node) {
        if (!node.has("mode") || node.get("mode").isNull()) return null;
        var modeNode = node.get("mode");
        if (!modeNode.isTextual()) {
            throw new EvalValidationException("input.mode", "must be a string");
        }
        var mode = modeNode.textValue();
        if (!INPUT_MODES.contains(mode)) {
            throw new EvalValidationException("input.mode", "expected SINGLE_TURN|SCRIPTED_TURNS|SIMULATED_SCENARIO");
        }
        return mode;
    }

    static List<String> parseScriptedTurns(JsonNode node) {
        if (node == null || node.isNull()) {
            throw new EvalValidationException("input.turns", "turns is required for SCRIPTED_TURNS mode");
        }
        if (!node.isArray()) {
            throw new EvalValidationException("input.turns", "must be an array of strings");
        }
        if (node.size() < MIN_USER_TURNS || node.size() > MAX_USER_TURNS) {
            throw new EvalValidationException("input.turns",
                "must contain between " + MIN_USER_TURNS + " and " + MAX_USER_TURNS + " turns");
        }
        var turns = new ArrayList<String>(node.size());
        for (int i = 0; i < node.size(); i++) {
            var item = node.get(i);
            if (!item.isTextual() || item.textValue().isBlank()) {
                throw new EvalValidationException("input.turns[" + i + "]", "must be a non-blank string");
            }
            var text = item.textValue();
            if (text.length() > MAX_PROMPT_CHARS) {
                throw new EvalValidationException("input.turns[" + i + "]",
                    "must not exceed " + MAX_PROMPT_CHARS + " characters");
            }
            turns.add(text);
        }
        return turns;
    }

    static EvalBodies.ConversationScenario parseScenario(JsonNode node) {
        var prefix = "input.scenario";
        if (node == null || node.isNull()) {
            throw new EvalValidationException(prefix, "scenario is required for SIMULATED_SCENARIO mode");
        }
        requireObject(node, prefix);
        rejectUnknown(node, SCENARIO_FIELDS, prefix);
        var scenario = new EvalBodies.ConversationScenario();
        scenario.startingPrompt = requiredNonBlankText(node, "starting_prompt", "startingPrompt", prefix);
        if (scenario.startingPrompt.length() > MAX_PROMPT_CHARS) {
            throw new EvalValidationException(prefix + ".starting_prompt",
                "must not exceed " + MAX_PROMPT_CHARS + " characters");
        }
        scenario.conversationPlan = requiredNonBlankText(node, "conversation_plan", "conversationPlan", prefix);
        if (scenario.conversationPlan.length() > MAX_PROMPT_CHARS) {
            throw new EvalValidationException(prefix + ".conversation_plan",
                "must not exceed " + MAX_PROMPT_CHARS + " characters");
        }
        scenario.userPersona = optionalText(node, "user_persona", "userPersona", prefix);
        if (scenario.userPersona != null && scenario.userPersona.length() > MAX_PERSONA_CHARS) {
            throw new EvalValidationException(prefix + ".user_persona",
                "must not exceed " + MAX_PERSONA_CHARS + " characters");
        }
        scenario.maxUserTurns = parseMaxUserTurns(node, prefix);
        return scenario;
    }

    private static Integer parseMaxUserTurns(JsonNode node, String prefix) {
        var child = firstPresent(node, "max_user_turns", "maxUserTurns");
        if (child == null || child.isNull()) return DEFAULT_MAX_USER_TURNS;
        if (!child.isIntegralNumber()) {
            throw new EvalValidationException(prefix + ".max_user_turns", "must be an integer");
        }
        int value = child.intValue();
        if (value < MIN_USER_TURNS || value > MAX_USER_TURNS) {
            throw new EvalValidationException(prefix + ".max_user_turns",
                "must be between " + MIN_USER_TURNS + " and " + MAX_USER_TURNS);
        }
        return value;
    }

    static List<EvalBodies.ExpectedToolCall> parseTrajectory(JsonNode node) {
        if (!node.isArray()) {
            throw new EvalValidationException("reference.trajectory", "must be an array");
        }
        var calls = new ArrayList<EvalBodies.ExpectedToolCall>(node.size());
        for (int i = 0; i < node.size(); i++) {
            calls.add(parseExpectedToolCall(node.get(i), i));
        }
        if (calls.isEmpty()) {
            throw new EvalValidationException("reference.trajectory", "must not be empty");
        }
        return calls;
    }

    static List<EvalBodies.MockToolRule> parseMockResponses(JsonNode node) {
        if (!node.isArray()) {
            throw new EvalValidationException("environment.mock_responses", "must be an array");
        }
        var rules = new ArrayList<EvalBodies.MockToolRule>(node.size());
        for (int i = 0; i < node.size(); i++) {
            rules.add(parseMockRule(node.get(i), i));
        }
        return rules;
    }

    private static EvalBodies.ExpectedToolCall parseExpectedToolCall(JsonNode node, int index) {
        var prefix = "reference.trajectory[" + index + "]";
        requireObject(node, prefix);
        rejectUnknown(node, TRAJECTORY_FIELDS, prefix);
        var call = new EvalBodies.ExpectedToolCall();
        call.toolName = requiredNonBlankText(node, "tool_name", "toolName", prefix);
        call.argMatchMode = optionalText(node, "arg_match_mode", "argMatchMode", prefix);
        if (call.argMatchMode == null) {
            call.argMatchMode = "SUBSET";
        } else if (!ARG_MATCH_MODES.contains(call.argMatchMode)) {
            throw new EvalValidationException(prefix + ".arg_match_mode", "expected EXACT|SUBSET|IGNORE");
        }
        call.argsJson = parseOptionalJsonPayload(node, "args_json", "argsJson", prefix);
        return call;
    }

    private static EvalBodies.MockToolRule parseMockRule(JsonNode node, int index) {
        var prefix = "environment.mock_responses[" + index + "]";
        requireObject(node, prefix);
        rejectUnknown(node, MOCK_RULE_FIELDS, prefix);
        var rule = new EvalBodies.MockToolRule();
        rule.toolName = requiredNonBlankText(node, "tool_name", "toolName", prefix);
        rule.argMatchMode = optionalText(node, "arg_match_mode", "argMatchMode", prefix);
        if (rule.argMatchMode == null) {
            rule.argMatchMode = "SUBSET";
        } else if (!MOCK_MATCH_MODES.contains(rule.argMatchMode)) {
            throw new EvalValidationException(prefix + ".arg_match_mode", "expected EXACT|SUBSET|REGEX");
        }
        rule.argsJson = parseOptionalJsonPayload(node, "args_json", "argsJson", prefix);
        rule.argsPattern = optionalText(node, "args_pattern", "argsPattern", prefix);
        if ("REGEX".equals(rule.argMatchMode)) {
            if (rule.argsPattern == null || rule.argsPattern.isBlank()) {
                throw new EvalValidationException(prefix + ".args_pattern", "regex args_pattern is required for REGEX mode");
            }
            validateRegex(rule.argsPattern, prefix + ".args_pattern");
        }
        rule.response = optionalText(node, "response", "response", prefix);
        rule.error = optionalText(node, "error", "error", prefix);
        if (rule.response == null && (rule.error == null || rule.error.isBlank())) {
            throw new EvalValidationException(prefix, "mock rule requires response or error");
        }
        return rule;
    }

    private static void validateRegex(String pattern, String field) {
        try {
            DeterministicGraderSupport.validatePattern(pattern);
        } catch (IllegalArgumentException e) {
            throw new EvalValidationException(field, e.getMessage(), e);
        }
    }

    private static String parseOptionalJsonPayload(JsonNode node, String snakeKey, String camelKey, String prefix) {
        var child = firstPresent(node, snakeKey, camelKey);
        if (child == null || child.isNull()) return null;
        if (child.isTextual()) {
            var text = child.textValue();
            try {
                JsonUtil.OBJECT_MAPPER.readTree(text);
            } catch (IOException e) {
                throw new EvalValidationException(prefix + "." + snakeKey, "must be valid JSON text", e);
            }
            return text;
        }
        if (child.isObject() || child.isArray()) {
            return child.toString();
        }
        throw new EvalValidationException(prefix + "." + snakeKey, "must be a JSON string or object");
    }

    private static String requiredNonBlankText(JsonNode node, String snakeKey, String camelKey, String prefix) {
        var value = optionalText(node, snakeKey, camelKey, prefix);
        if (value == null || value.isBlank()) {
            throw new EvalValidationException(prefix + "." + snakeKey, "non-blank string is required");
        }
        return value;
    }

    private static String optionalText(JsonNode node, String snakeKey, String camelKey, String prefix) {
        var child = firstPresent(node, snakeKey, camelKey);
        if (child == null || child.isNull()) return null;
        if (!child.isTextual()) {
            throw new EvalValidationException(prefix + "." + snakeKey, "must be a string");
        }
        return child.textValue();
    }

    private static JsonNode firstPresent(JsonNode node, String snakeKey, String camelKey) {
        if (node.has(snakeKey)) return node.get(snakeKey);
        if (node.has(camelKey)) return node.get(camelKey);
        return null;
    }

    private static void requireObject(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            throw new EvalValidationException(field, "must be a JSON object");
        }
    }

    private static void rejectUnknown(JsonNode node, Set<String> allowed, String prefix) {
        var keys = node.fieldNames();
        while (keys.hasNext()) {
            var key = keys.next();
            if (!allowed.contains(key)) {
                throw new EvalValidationException(prefix + "." + key, "unknown field");
            }
        }
    }

    private EvalDatasetExtensionParser() {
    }
}
