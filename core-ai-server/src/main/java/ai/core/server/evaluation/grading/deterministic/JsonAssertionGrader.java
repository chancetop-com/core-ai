package ai.core.server.evaluation.grading.deterministic;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.EvalGrader;
import ai.core.server.evaluation.grading.GraderInputException;
import ai.core.server.evaluation.grading.GradingContext;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.List;

/**
 * Deterministic JSON-pointer assertion grader for structured agent outputs.
 *
 * @author stephen
 */
public class JsonAssertionGrader implements EvalGrader {
    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.JSON_ASSERTION;
    }

    @Override
    public void validateDefinition(EvalBodies.GraderDefinition grader) {
        DeterministicGraderSupport.validateConfigJson(grader);
    }

    @Override
    public List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        var reference = caseBody == null ? null : caseBody.reference;
        if (reference == null || reference.assertions == null || reference.assertions.isEmpty()) {
            return List.of("grader " + grader.id + " requires reference.assertions");
        }
        return List.of();
    }

    @Override
    public Double grade(EvalBodies.GraderDefinition grader, GradingContext context, EvalBodies.GraderResult result) {
        var output = DeterministicGraderSupport.requireOutput(context);
        var evalCase = context.evalCase();
        var assertions = evalCase == null || evalCase.reference == null ? null : evalCase.reference.assertions;
        if (assertions == null || assertions.isEmpty()) {
            throw new GraderInputException("reference.assertions is required for JSON_ASSERTION");
        }
        JsonNode actual;
        try {
            actual = JsonUtil.OBJECT_MAPPER.readTree(output);
        } catch (IOException e) {
            result.feedback = "actual output is not valid JSON";
            return 0.0;
        }
        for (var assertion : assertions) {
            if (!checkAssertion(assertion, actual, result)) return 0.0;
        }
        return 1.0;
    }

    private boolean checkAssertion(EvalBodies.EvalAssertion assertion, JsonNode actual, EvalBodies.GraderResult result) {
        if (assertion.kind == null) throw new GraderInputException("assertion.kind is required");
        var evidence = new EvalBodies.Evidence();
        evidence.kind = "ACTUAL_JSON";
        evidence.jsonPointer = assertion.jsonPointer;
        var matched = switch (assertion.kind) {
            case "JSON_EXISTS" -> checkExists(assertion, actual, evidence);
            case "JSON_NUMBER_EQUALS" -> checkNumber(assertion, actual, evidence);
            case "JSON_STRING_EQUALS" -> checkString(assertion, actual, evidence);
            case "JSON_BOOLEAN_EQUALS" -> checkBoolean(assertion, actual, evidence);
            default -> throw new GraderInputException("unsupported assertion kind: " + assertion.kind);
        };
        if (!matched) result.evidence.add(evidence);
        return matched;
    }

    private boolean checkExists(EvalBodies.EvalAssertion assertion, JsonNode actual, EvalBodies.Evidence evidence) {
        var node = pointer(actual, assertion.jsonPointer);
        evidence.actual = node == null ? "absent" : node.toString();
        evidence.expected = "present";
        return node != null && !node.isNull();
    }

    private boolean checkNumber(EvalBodies.EvalAssertion assertion, JsonNode actual, EvalBodies.Evidence evidence) {
        var node = pointer(actual, assertion.jsonPointer);
        var expected = assertion.expectedNumber == null ? 0.0 : assertion.expectedNumber;
        var tolerance = assertion.tolerance == null ? 0.0 : Math.abs(assertion.tolerance);
        evidence.expected = String.valueOf(expected);
        evidence.actual = node == null ? "absent" : node.toString();
        return node != null && node.isNumber() && Math.abs(node.doubleValue() - expected) <= tolerance;
    }

    private boolean checkString(EvalBodies.EvalAssertion assertion, JsonNode actual, EvalBodies.Evidence evidence) {
        var node = pointer(actual, assertion.jsonPointer);
        evidence.expected = assertion.expectedString;
        evidence.actual = node == null ? "absent" : node.toString();
        return node != null && node.isTextual() && node.textValue().equals(assertion.expectedString);
    }

    private boolean checkBoolean(EvalBodies.EvalAssertion assertion, JsonNode actual, EvalBodies.Evidence evidence) {
        var node = pointer(actual, assertion.jsonPointer);
        evidence.expected = String.valueOf(assertion.expectedBoolean);
        evidence.actual = node == null ? "absent" : node.toString();
        return node != null && node.isBoolean()
            && node.booleanValue() == Boolean.TRUE.equals(assertion.expectedBoolean);
    }

    private JsonNode pointer(JsonNode root, String jsonPointer) {
        if (jsonPointer == null || jsonPointer.isEmpty()) return root;
        if (!jsonPointer.startsWith("/")) throw new GraderInputException("json_pointer must start with /");
        JsonNode node = root;
        for (var token : jsonPointer.substring(1).split("/", -1)) {
            var name = token.replace("~1", "/").replace("~0", "~");
            if (node == null) return null;
            node = stepNode(node, name);
        }
        return node;
    }

    private JsonNode stepNode(JsonNode node, String name) {
        if (node.isArray()) {
            try {
                return node.get(Integer.parseInt(name));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return node.get(name);
    }
}
