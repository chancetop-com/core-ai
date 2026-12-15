package ai.core.server.evaluation.grading;

import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.deterministic.ContainsGrader;
import ai.core.server.evaluation.grading.deterministic.ExactGrader;
import ai.core.server.evaluation.grading.deterministic.JsonAssertionGrader;
import ai.core.server.evaluation.grading.deterministic.RegexGrader;
import ai.core.server.evaluation.grading.model.EvalDecisionJudgeGateway;
import ai.core.server.evaluation.grading.model.GroundednessGrader;
import ai.core.server.evaluation.grading.model.IntentResolutionGrader;
import ai.core.server.evaluation.grading.model.LlmRubricGrader;
import ai.core.server.evaluation.grading.model.TaskAdherenceGrader;
import ai.core.server.evaluation.grading.model.ToolCallAccuracyGrader;
import ai.core.server.evaluation.grading.trajectory.TrajectoryMatchGrader;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * Registry mapping built-in and extension grader kinds to their SPI implementations.
 *
 * @author stephen
 */
public class EvalGraderRegistry {
    public static boolean isJudgeKind(EvalEnums.GraderKind kind) {
        return kind == EvalEnums.GraderKind.LLM_RUBRIC
            || kind == EvalEnums.GraderKind.TOOL_CALL_ACCURACY
            || kind == EvalEnums.GraderKind.INTENT_RESOLUTION
            || kind == EvalEnums.GraderKind.TASK_ADHERENCE
            || kind == EvalEnums.GraderKind.GROUNDEDNESS;
    }

    private final Map<EvalEnums.GraderKind, EvalGrader> graders = new EnumMap<>(EvalEnums.GraderKind.class);

    public EvalGraderRegistry() {
        this(new EvalDecisionJudgeGateway());
    }

    public EvalGraderRegistry(EvalDecisionJudgeGateway judgeGateway) {
        register(new ExactGrader());
        register(new ContainsGrader());
        register(new RegexGrader());
        register(new JsonAssertionGrader());
        register(new TrajectoryMatchGrader());
        register(new LlmRubricGrader(judgeGateway));
        register(new ToolCallAccuracyGrader(judgeGateway));
        register(new IntentResolutionGrader(judgeGateway));
        register(new TaskAdherenceGrader(judgeGateway));
        register(new GroundednessGrader(judgeGateway));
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
