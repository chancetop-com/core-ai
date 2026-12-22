package ai.core.agent.guard;

import java.util.HashSet;
import java.util.List;

/**
 * @author Lim Chen
 */
public record OutcomeRubricGuardConfig(String rubric, List<OutcomeProbe> probes, String responseSchema,
                                       List<String> requiredEvidenceTools, GraderMode graderMode,
                                       Double grayZoneLow, Double grayZoneHigh, String decisionModel, String llmGraderModel,
                                       Integer maxIterations, OnGraderError onGraderError, List<String> escalationTriggerJsonPaths,
                                       GraderEnvelopeConfig envelopeConfig) {
    public static OutcomeRubricGuardConfig defaults(String rubric) {
        return new OutcomeRubricGuardConfig(rubric, List.of(), null, List.of(), null, null, null, null, null, null, null, List.of(), null);
    }

    public OutcomeRubricGuardConfig {
        if (rubric == null || rubric.isBlank()) throw new IllegalArgumentException("A resolved rubric is required");
        probes = probes == null ? List.of() : List.copyOf(probes);
        requiredEvidenceTools = requiredEvidenceTools == null ? List.of() : List.copyOf(requiredEvidenceTools);
        graderMode = graderMode == null ? GraderMode.DECISION_WITH_LLM_FALLBACK : graderMode;
        if (grayZoneLow == null) grayZoneLow = 0.25;
        if (grayZoneHigh == null) grayZoneHigh = 0.65;
        if (maxIterations == null) maxIterations = 2;
        onGraderError = onGraderError == null ? OnGraderError.FAIL_CLOSED : onGraderError;
        escalationTriggerJsonPaths = escalationTriggerJsonPaths == null ? List.of() : List.copyOf(escalationTriggerJsonPaths);
        envelopeConfig = envelopeConfig == null ? GraderEnvelopeConfig.defaults() : envelopeConfig;
        if (maxIterations < 1 || maxIterations > 5) throw new IllegalArgumentException("maxIterations must be between 1 and 5");
        if (!(grayZoneLow >= 0 && grayZoneLow < grayZoneHigh && grayZoneHigh <= 1)) throw new IllegalArgumentException("Invalid gray zone");
        validateProbes(probes, grayZoneHigh);
    }

    private static void validateProbes(List<OutcomeProbe> probes, double high) {
        var names = new HashSet<String>();
        for (var probe : probes) {
            if (probe.name() == null || probe.name().isBlank() || !names.add(probe.name()) || probe.type() == null) {
                throw new IllegalArgumentException("Probes require a unique name and type");
            }
            if (probe.type() == OutcomeProbeType.CHOICE && probe.criteria().isEmpty()) throw new IllegalArgumentException("Missing probe criteria");
            if (probe.type() == OutcomeProbeType.SCORE && probe.levels().isEmpty()) throw new IllegalArgumentException("Missing probe levels");
            if (probe.grayZoneLow() != null && !(probe.grayZoneLow() >= 0 && probe.grayZoneLow() < high)) {
                throw new IllegalArgumentException("Invalid probe gray zone");
            }
            if (probe.failThreshold() != null && !Double.isFinite(probe.failThreshold())) throw new IllegalArgumentException("Invalid probe threshold");
        }
    }
}
