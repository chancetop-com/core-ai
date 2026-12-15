package ai.core.server.evaluation.grading.model;

import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionException;
import ai.core.decision.DecisionOptions;
import ai.core.decision.DecisionProvider;
import ai.core.decision.DecisionQuestion;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionRoute;
import ai.core.decision.DecisionUsage;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.grading.GraderInputException;
import ai.core.server.gateway.GatewayEndpointType;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.trace.service.ModelPricingService;
import core.framework.inject.Inject;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict fail-closed adapter over {@link DecisionProvider} for model-based evaluation graders.
 * Validates answer schema, probability distributions, and gateway route fingerprints so route
 * drift or provider faults always surface as {@code ERROR} rather than synthetic low scores.
 *
 * @author stephen
 */
public class EvalDecisionJudgeGateway {
    private static final double DISTRIBUTION_TOLERANCE = 0.01;

    @Inject
    DecisionProvider decisionProvider;
    @Inject
    GatewayRoutingEngine routingEngine;
    @Inject
    ModelPricingService modelPricingService;

    public void setDecisionProvider(DecisionProvider decisionProvider) {
        this.decisionProvider = decisionProvider;
    }

    public void setRoutingEngine(GatewayRoutingEngine routingEngine) {
        this.routingEngine = routingEngine;
    }

    public void setModelPricingService(ModelPricingService modelPricingService) {
        this.modelPricingService = modelPricingService;
    }

    public boolean isAvailable() {
        return decisionProvider != null;
    }

    public String currentRouteFingerprint(String modelAlias) {
        if (routingEngine == null || modelAlias == null || modelAlias.isBlank()) return null;
        try {
            var route = routingEngine.routeForAgent(modelAlias, GatewayEndpointType.DECISION);
            return route.fingerprint(modelAlias);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public ValidatedDecision decide(String modelAlias, String state, List<DecisionQuestion> questions,
                                    String expectedRouteFingerprint, int timeoutSeconds) {
        if (decisionProvider == null) {
            throw new GraderInputException("judge decision provider is unavailable");
        }
        if (modelAlias == null || modelAlias.isBlank()) {
            throw new GraderInputException("judge modelAlias is required");
        }
        if (state == null || state.isBlank()) {
            throw new GraderInputException("judge evaluation state is empty");
        }
        var request = new DecisionRequest(modelAlias, state, questions);
        var options = DecisionOptions.withTimeout(Duration.ofSeconds(Math.clamp(timeoutSeconds, 5, 180)));
        DecisionResponse response;
        try {
            response = decisionProvider.decide(request, options);
        } catch (DecisionException e) {
            throw new GraderInputException("judge decision provider failed: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new GraderInputException("judge decision failed: " + e.getMessage(), e);
        }
        if (response == null) {
            throw new GraderInputException("judge decision response is null");
        }
        validate(response, questions, expectedRouteFingerprint);
        var usage = buildUsage(modelAlias, response);
        return new ValidatedDecision(response.answers(), response.route(), usage);
    }

    private void validate(DecisionResponse response, List<DecisionQuestion> questions, String expectedRouteFingerprint) {
        var allowed = new LinkedHashMap<String, DecisionQuestion>();
        for (var question : questions) allowed.put(question.name(), question);

        for (var name : response.answers().keySet()) {
            if (!allowed.containsKey(name)) {
                throw new GraderInputException("judge response contains unknown answer: " + name);
            }
        }
        for (var question : questions) {
            var answer = response.answers().get(question.name());
            if (answer == null) {
                throw new GraderInputException("judge response is missing answer: " + question.name());
            }
            validateAnswer(question, answer);
        }
        var route = response.route();
        if (route == null || !route.isComplete()) {
            throw new GraderInputException("ROUTE_DRIFT: decision route metadata is missing");
        }
        if (expectedRouteFingerprint != null && !expectedRouteFingerprint.isBlank()
            && !expectedRouteFingerprint.equals(route.routeFingerprint())) {
            throw new GraderInputException("ROUTE_DRIFT: decision route changed from "
                + expectedRouteFingerprint + " to " + route.routeFingerprint());
        }
    }

    private void validateAnswer(DecisionQuestion question, DecisionAnswer answer) {
        if (answer.type() == null || answer.type() != question.type()) {
            throw new GraderInputException("judge answer type mismatch for " + question.name());
        }
        switch (question.type()) {
            case NOUL -> requireProbability(question.name(), answer.probability());
            case CHOICE -> validateChoice(question, answer);
            case SCORE -> validateScore(question, answer);
            default -> throw new GraderInputException("unsupported judge answer type: " + question.type());
        }
        if (answer.confidence() != null && (!Double.isFinite(answer.confidence())
            || answer.confidence() < 0 || answer.confidence() > 1)) {
            throw new GraderInputException("judge answer confidence out of range: " + question.name());
        }
    }

    private void validateChoice(DecisionQuestion question, DecisionAnswer answer) {
        if (answer.choice() == null || !question.criteria().containsKey(answer.choice())) {
            throw new GraderInputException("judge answer choice is outside allowlist: " + question.name());
        }
        var winnerProb = answer.probability();
        if (winnerProb == null && answer.probabilities() != null) {
            winnerProb = answer.probabilities().get(answer.choice());
        }
        requireProbability(question.name(), winnerProb);
        validateDistribution(question, answer);
    }

    private void validateScore(DecisionQuestion question, DecisionAnswer answer) {
        if (answer.score() == null || !Double.isFinite(answer.score())) {
            throw new GraderInputException("judge answer score is missing or non-finite: " + question.name());
        }
        if (answer.score() < 0 || answer.score() > question.levels().size() - 1) {
            throw new GraderInputException("judge answer score out of range: " + question.name());
        }
    }

    private void validateDistribution(DecisionQuestion question, DecisionAnswer answer) {
        var probabilities = answer.probabilities();
        if (probabilities == null || probabilities.isEmpty()) return;
        double sum = 0;
        for (var entry : probabilities.entrySet()) {
            if (!question.criteria().containsKey(entry.getKey())) {
                throw new GraderInputException("judge answer distribution contains unknown label: " + entry.getKey());
            }
            requireProbability(question.name(), entry.getValue());
            sum += entry.getValue();
        }
        if (Math.abs(sum - 1.0) > DISTRIBUTION_TOLERANCE) {
            throw new GraderInputException("judge answer distribution does not sum to 1: " + question.name());
        }
    }

    private void requireProbability(String name, Double value) {
        if (value == null || !Double.isFinite(value) || value < 0 || value > 1) {
            throw new GraderInputException("judge answer probability out of range: " + name);
        }
    }

    private EvalBodies.JudgeUsage buildUsage(String modelAlias, DecisionResponse response) {
        var usage = new EvalBodies.JudgeUsage();
        var route = response.route();
        usage.model = route != null && route.upstreamModel() != null ? route.upstreamModel() : response.model();
        usage.routeFingerprint = route == null ? null : route.routeFingerprint();
        DecisionUsage raw = response.usage();
        if (raw != null) {
            usage.inputTokens = toInt(raw.inputTokens());
            usage.outputTokens = toInt(raw.outputTokens());
            usage.costUsd = estimateCost(modelAlias, usage.model, route == null ? null : route.provider(), raw);
        }
        return usage;
    }

    private Double estimateCost(String modelAlias, String resolvedModel, String providerId, DecisionUsage raw) {
        if (modelPricingService == null) return null;
        try {
            var price = modelPricingService.resolve(modelAlias, resolvedModel, providerId,
                Long.valueOf(raw.inputTokens()), Long.valueOf(raw.outputTokens()), 0L, ZonedDateTime.now(), null);
            return price.costUsd();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Integer toInt(long value) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, value));
    }

    public record ValidatedDecision(Map<String, DecisionAnswer> answers, DecisionRoute route,
                                    EvalBodies.JudgeUsage usage) {
    }
}
