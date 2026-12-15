package ai.core.server.evaluation.grading;

import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.deterministic.ContainsGrader;
import ai.core.server.evaluation.grading.deterministic.ExactGrader;
import ai.core.server.evaluation.grading.deterministic.JsonAssertionGrader;
import ai.core.server.evaluation.grading.deterministic.RegexGrader;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * Registry mapping built-in and extension grader kinds to their SPI implementations.
 *
 * @author stephen
 */
public class EvalGraderRegistry {
    private final Map<EvalEnums.GraderKind, EvalGrader> graders = new EnumMap<>(EvalEnums.GraderKind.class);

    public EvalGraderRegistry() {
        register(new ExactGrader());
        register(new ContainsGrader());
        register(new RegexGrader());
        register(new JsonAssertionGrader());
    }

    public final void register(EvalGrader grader) {
        graders.put(grader.kind(), grader);
    }

    public EvalGrader get(EvalEnums.GraderKind kind) {
        var grader = graders.get(kind);
        if (grader == null) {
            throw new IllegalArgumentException("unsupported grader kind: " + kind);
        }
        return grader;
    }

    public Optional<EvalGrader> find(EvalEnums.GraderKind kind) {
        return Optional.ofNullable(graders.get(kind));
    }
}
