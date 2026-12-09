package ai.core.decision;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Google Gemini Decisions API adapter. It answers the same typed questions as System One, but the wire
 * contract differs: the shared context is {@code input} (text or typed content blocks), a noul criteria
 * only accepts {@code true_description} / {@code false_description}, question ids are limited to
 * {@code [A-Za-z0-9_-]{1,64}}, and usage is reported as {@code total_input_tokens} /
 * {@code total_output_tokens} with optional {@code input_tokens_by_modality}. Question ids are sanitized
 * on the way out and restored on the way in, so callers keep their own names.
 *
 * @author stephen
 */
public class GeminiDecisionProvider extends SystemOneDecisionProvider {
    private static final int MAX_QUESTION_ID_LENGTH = 64;
    private static final String TRUE_DESCRIPTION = "true_description";
    private static final String FALSE_DESCRIPTION = "false_description";

    public GeminiDecisionProvider(String baseUrl, String credential, String path) {
        super(baseUrl, credential, "x-goog-api-key", path);
    }

    @Override
    public DecisionResponse decide(DecisionRequest request, DecisionOptions options) {
        var questionIds = new LinkedHashMap<String, String>();
        var response = post(body(request, questionIds), options);
        return restoreNames(response, questionIds, request.model());
    }

    @Override
    public String name() {
        return "gemini";
    }

    @Override
    DecisionUsage usage(Object value) {
        if (!(value instanceof Map<?, ?> usage)) return null;
        return new DecisionUsage(tokens(usage, "total_input_tokens", "input_tokens"),
                tokens(usage, "total_output_tokens", "output_tokens"),
                DecisionInputParser.parseInputTokensByModality(usage.get("input_tokens_by_modality")));
    }

    private Map<String, Object> body(DecisionRequest request, Map<String, String> questionIds) {
        var body = new LinkedHashMap<String, Object>();
        if (request.model() != null && !request.model().isBlank()) body.put("model", request.model().trim());
        body.put("input", request.hasInputs() ? DecisionInputParser.toWireMaps(request.inputs()) : request.state());
        body.put("questions", questions(request.questions(), questionIds));
        return body;
    }

    private Map<String, Object> questions(List<DecisionQuestion> questions, Map<String, String> questionIds) {
        var value = new LinkedHashMap<String, Object>();
        for (var question : questions) {
            if (questionIds.containsValue(question.name())) {
                throw new IllegalArgumentException("duplicate decision question name: " + question.name());
            }
            var id = questionId(question.name(), value.keySet());
            questionIds.put(id, question.name());
            value.put(id, question(question));
        }
        return value;
    }

    private Map<String, Object> question(DecisionQuestion question) {
        var value = new LinkedHashMap<String, Object>();
        value.put("type", question.type().value());
        if (question.instructions() != null && !question.instructions().isBlank()) {
            value.put("instructions", question.instructions());
        }
        if (question.type() == DecisionType.SCORE) {
            value.put("criteria", question.levels());
        } else if (question.type() == DecisionType.CHOICE) {
            value.put("criteria", question.criteria());
        } else {
            var criteria = noulCriteria(question.criteria());
            if (criteria != null) value.put("criteria", criteria);
        }
        return value;
    }

    /**
     * Google names the two noul descriptions, and rejects any other label (a bare {@code yes} / {@code no}
     * pair fails with an unknown parameter error), so the labels System One callers use are mapped onto
     * Google's names and labels that carry no such meaning are dropped.
     */
    private Map<String, String> noulCriteria(Map<String, String> criteria) {
        if (criteria == null || criteria.isEmpty()) return null;
        var mapped = new LinkedHashMap<String, String>();
        for (var entry : criteria.entrySet()) {
            var key = entry.getKey();
            if (TRUE_DESCRIPTION.equals(key) || FALSE_DESCRIPTION.equals(key)) mapped.put(key, entry.getValue());
            else if ("true".equalsIgnoreCase(key) || "yes".equalsIgnoreCase(key)) mapped.put(TRUE_DESCRIPTION, entry.getValue());
            else if ("false".equalsIgnoreCase(key) || "no".equalsIgnoreCase(key)) mapped.put(FALSE_DESCRIPTION, entry.getValue());
        }
        return mapped.isEmpty() ? null : mapped;
    }

    private String questionId(String name, Set<String> taken) {
        var sanitized = new StringBuilder();
        for (var i = 0; i < name.length() && sanitized.length() < MAX_QUESTION_ID_LENGTH; i++) {
            sanitized.append(allowed(name.charAt(i)) ? name.charAt(i) : '_');
        }
        var base = sanitized.isEmpty() ? "q" : sanitized.toString();
        var id = base;
        for (var suffix = 2; taken.contains(id); suffix++) {
            var tail = "_" + suffix;
            var head = Math.min(base.length(), MAX_QUESTION_ID_LENGTH - tail.length());
            id = base.substring(0, head) + tail;
        }
        return id;
    }

    private boolean allowed(char character) {
        if (character >= 'A' && character <= 'Z') return true;
        if (character >= 'a' && character <= 'z') return true;
        if (character >= '0' && character <= '9') return true;
        return character == '_' || character == '-';
    }

    private DecisionResponse restoreNames(DecisionResponse response, Map<String, String> questionIds, String model) {
        var answers = new LinkedHashMap<String, DecisionAnswer>();
        for (var entry : response.answers().entrySet()) {
            var name = questionIds.getOrDefault(entry.getKey(), entry.getKey());
            var answer = entry.getValue();
            answers.put(name, name.equals(answer.name()) ? answer : withName(answer, name));
        }
        // the Gemini response carries no model field; report the upstream model that answered
        var answered = response.model() == null ? model : response.model();
        return new DecisionResponse(answers, answered, response.usage(), response.route());
    }

    private DecisionAnswer withName(DecisionAnswer answer, String name) {
        return new DecisionAnswer(name, answer.type(), answer.probability(), answer.choice(), answer.score(),
                answer.probabilities(), answer.confidence(), answer.legend());
    }

    private int tokens(Map<?, ?> usage, String key, String fallbackKey) {
        var value = usage.get(key);
        if (!(value instanceof Number)) value = usage.get(fallbackKey);
        return value instanceof Number number ? number.intValue() : 0;
    }
}
