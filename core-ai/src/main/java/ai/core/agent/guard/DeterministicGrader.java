package ai.core.agent.guard;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;

/**
 * @author Lim Chen
 */
public final class DeterministicGrader implements OutcomeGrader {
    @Override
    public GradingResult grade(GradingInput input) {
        var failures = new ArrayList<String>();
        Boolean schemaValid = null;
        if (input.responseSchema() != null && !input.responseSchema().isBlank()) {
            var state = RunHarnessState.of(input.executionContext());
            var validation = new JsonSchemaValidator(input.responseSchema())
                .validate(input.candidateOutput(), state != null && state.nativeResponseFormatDegraded());
            schemaValid = validation.valid();
            failures.addAll(validation.errors());
        }
        var tools = new HashSet<String>();
        for (var result : input.runToolResults()) {
            if (!result.failed()) tools.add(result.toolName());
        }
        for (var tool : input.requiredEvidenceTools()) {
            if (!tools.contains(tool)) failures.add("Missing successful tool evidence: " + tool);
        }
        var status = failures.isEmpty() ? GuardStatus.SATISFIED : GuardStatus.NEEDS_REVISION;
        var feedback = failures.isEmpty() ? null : String.join("; ", failures);
        return new GradingResult(status, schemaValid, false, Map.of(), failures, feedback, null, false, false, null);
    }
}
