package ai.core.agent.guard;

import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionOptions;
import ai.core.decision.DecisionQuestion;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.llm.domain.Usage;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * @author Lim Chen
 */
public final class DecisionGrader implements OutcomeGrader {
    private static final String VERDICT = "rubric_verdict";
    private static final String FAIL = "FAIL";
    private static final OutcomeProbe RUBRIC_PROBE = new OutcomeProbe(VERDICT, OutcomeProbeType.CHOICE, null,
        Map.of("PASS", "Meets every requirement", FAIL, "Violates a requirement"), null, FAIL, null, null, null);

    private static DecisionQuestion question(OutcomeProbe probe, String rubric) {
        var instructions = probe.instructions() == null ? rubric : rubric + "\n" + probe.instructions();
        return switch (probe.type()) {
            case NOUL -> DecisionQuestion.noul(probe.name(), instructions, probe.criteria().isEmpty() ? null : probe.criteria());
            case CHOICE -> DecisionQuestion.choice(probe.name(), instructions, probe.criteria());
            case SCORE -> DecisionQuestion.score(probe.name(), instructions, probe.levels());
        };
    }

    private static void charge(GradingInput input, DecisionResponse response) {
        var budget = input.executionContext().getRunBudget();
        if (budget == null || response.usage() == null) return;
        var usage = new Usage();
        usage.setPromptTokens(Math.max(0, response.usage().inputTokens()));
        usage.setCompletionTokens(Math.max(0, response.usage().outputTokens()));
        usage.setTotalTokens(usage.getPromptTokens() + usage.getCompletionTokens());
        budget.recordExternalUsage("outcome-guard-decision", response.model(), usage);
    }

    private static double probability(Double value) {
        if (value == null || !(value >= 0 && value <= 1)) throw new IllegalStateException("Missing or invalid decision probability");
        return value;
    }

    private final OutcomeRubricGuardConfig config;

    public DecisionGrader(OutcomeRubricGuardConfig config) {
        this.config = config;
    }

    @Override
    public GradingResult grade(GradingInput input) {
        var envelope = GraderContextAssembler.assemble(input, config.envelopeConfig());
        var probes = input.probes().isEmpty() ? List.of(RUBRIC_PROBE) : input.probes();
        var questions = probes.stream().map(probe -> question(probe, input.rubric())).toList();
        var request = new DecisionRequest(config.decisionModel(), envelope.json(), questions);
        var response = decide(input, request);
        charge(input, response);
        var scores = new LinkedHashMap<String, Double>();
        var failed = new ArrayList<String>();
        var feedback = new ArrayList<String>();
        for (var probe : probes) {
            var answer = response.answers().get(probe.name());
            var score = assess(probe, answer);
            if (scores.put(probe.name(), score.value()) != null) throw new IllegalArgumentException("Duplicate criterion");
            if (score.revise()) {
                failed.add(probe.name());
                feedback.add(probe.remediationHint() == null ? "Review criterion " + probe.name() : probe.remediationHint());
            }
        }
        return new GradingResult(failed.isEmpty() ? GuardStatus.SATISFIED : GuardStatus.NEEDS_REVISION, null,
            envelope.evidenceTruncated(), scores, failed, failed.isEmpty() ? null : String.join("\n", feedback),
            GraderMode.DECISION_ONLY, false, false, null);
    }

    private DecisionResponse decide(GradingInput input, DecisionRequest request) {
        var context = input.executionContext();
        var provider = context.getDecisionProvider();
        if (provider == null || !provider.isAvailable()) throw new IllegalStateException("Decision provider unavailable");
        var budget = context.getRunBudget();
        long timeout = budget == null || budget.time() == null ? 5000 : Math.min(5000, budget.time().remainingMillis());
        var options = DecisionOptions.withTimeout(Duration.ofMillis(timeout));
        long started = System.nanoTime();
        try {
            return provider.decide(request, options);
        } finally {
            var state = RunHarnessState.of(context);
            if (state != null) state.stageTimings().addDecisionMs(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        }
    }

    private Assessment assess(OutcomeProbe probe, DecisionAnswer answer) {
        if (answer == null || answer.type() != DecisionType.valueOf(probe.type().name())) {
            throw new IllegalStateException("Missing or mismatched decision answer");
        }
        double low = probe.grayZoneLow() == null ? config.grayZoneLow() : probe.grayZoneLow();
        return switch (probe.type()) {
            case CHOICE -> choice(probe, answer, low);
            case NOUL -> {
                double value = probability(answer.probability());
                double threshold = probe.failThreshold() == null ? 0.5 : probe.failThreshold();
                boolean fail = "true".equalsIgnoreCase(probe.failWhen()) ? value >= threshold : value < threshold;
                yield new Assessment(value, fail || inGrayZone(value, low));
            }
            case SCORE -> {
                var value = answer.score();
                int maximum = Math.max(1, probe.levels().size() - 1);
                if (value == null || !(value >= 0 && value <= maximum)) throw new IllegalStateException("Invalid decision score");
                double threshold = probe.failThreshold() == null ? maximum * 0.5 : probe.failThreshold();
                boolean fail = ">=".equals(probe.failWhen()) ? value >= threshold : value < threshold;
                yield new Assessment(value, fail || inGrayZone(value / maximum, low));
            }
        };
    }

    private Assessment choice(OutcomeProbe probe, DecisionAnswer answer, double low) {
        if (answer.choice() == null || !probe.criteria().containsKey(answer.choice())) throw new IllegalStateException("Invalid choice");
        var failure = probe.failWhen() == null ? FAIL : probe.failWhen();
        var probabilities = answer.probabilities();
        double winning = probability(probabilities == null ? answer.probability() : probabilities.getOrDefault(answer.choice(), answer.probability()));
        boolean failed = failure.equals(answer.choice());
        double score = failed ? 1 - winning : winning;
        var failureProbability = probabilities == null ? null : probabilities.get(failure);
        if (failureProbability != null) score = 1 - probability(failureProbability);
        double threshold = probe.failThreshold() == null ? 0.5 : probe.failThreshold();
        return new Assessment(score, failed || score < threshold || inGrayZone(score, low));
    }

    private boolean inGrayZone(double score, double low) {
        return score >= low && score <= config.grayZoneHigh();
    }

    private record Assessment(double value, boolean revise) {
    }
}
