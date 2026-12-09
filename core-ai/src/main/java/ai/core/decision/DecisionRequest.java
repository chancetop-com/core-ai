package ai.core.decision;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A decision call: one shared context ({@code state} text/JSON or typed multimodal {@code inputs})
 * judged by one or more typed questions. {@code state} and {@code inputs} are strictly mutually exclusive.
 *
 * @author stephen
 */
public record DecisionRequest(String model, String state, List<DecisionInputBlock> inputs,
                              List<DecisionQuestion> questions) {
    public DecisionRequest {
        boolean hasState = state != null;
        boolean hasInputs = inputs != null && !inputs.isEmpty();
        if (!hasState && !hasInputs) {
            throw new IllegalArgumentException("decision state or input is required");
        }
        if (hasState && hasInputs) {
            throw new IllegalArgumentException("decision state and input are mutually exclusive");
        }
        if (questions == null || questions.isEmpty()) {
            throw new IllegalArgumentException("decision questions are required");
        }
        inputs = hasInputs ? List.copyOf(inputs) : null;
        questions = List.copyOf(questions);
    }

    public DecisionRequest(String model, String state, List<DecisionQuestion> questions) {
        this(model, state, null, questions);
    }

    public static DecisionRequest ofInputs(String model, List<DecisionInputBlock> inputs,
                                           List<DecisionQuestion> questions) {
        return new DecisionRequest(model, null, inputs, questions);
    }

    public boolean hasInputs() {
        return inputs != null && !inputs.isEmpty();
    }

    public boolean hasMediaBlocks() {
        return hasInputs() && inputs.stream().anyMatch(DecisionInputBlock::isMedia);
    }

    public Set<String> requiredModalities() {
        if (!hasInputs()) return Set.of("text");
        var modalities = new LinkedHashSet<String>();
        for (var block : inputs) {
            modalities.add(block.type());
        }
        return Collections.unmodifiableSet(modalities);
    }

    public DecisionRequest withModel(String model) {
        return new DecisionRequest(model, state, inputs, questions);
    }
}
