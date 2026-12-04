package ai.core.server.gateway;

import ai.core.llm.domain.ReasoningEffort;

import java.util.Comparator;
import java.util.List;

/**
 * Maps the gateway's internal reasoning levels onto the levels a routed model declares.
 *
 * @author stephen
 */
final class GatewayReasoningEffort {
    private static final List<String> ORDER = List.of("minimal", "low", "medium", "high", "xhigh", "max");

    static String resolve(ReasoningEffort effort, List<String> supported) {
        if (supported == null || supported.isEmpty()) return null;
        var ranked = supported.stream()
                .filter(value -> value != null && !"none".equalsIgnoreCase(value))
                .sorted(Comparator.comparingInt(GatewayReasoningEffort::rank))
                .toList();
        // a none-only declaration is sent explicitly: some upstreams (e.g. Azure gpt-6-luna on
        // chat completions) reject function tools unless reasoning_effort is literally "none",
        // while an omitted field falls back to the model's default reasoning instead
        if (ranked.isEmpty()) return "none";
        if (effort == null || effort == ReasoningEffort.NONE) return null;
        if (effort == ReasoningEffort.MAX) return ranked.getLast();
        var target = rank(effort);
        return ranked.stream().filter(value -> rank(value) >= target).findFirst().orElse(ranked.getLast());
    }

    static boolean declaresLevel(List<String> efforts) {
        if (efforts == null) return false;
        return efforts.stream().anyMatch(value -> value != null && !"none".equalsIgnoreCase(value));
    }

    private static int rank(ReasoningEffort effort) {
        return switch (effort) {
            case NONE -> -1;
            case LOW -> ORDER.indexOf("low");
            case HIGH -> ORDER.indexOf("high");
            case MAX -> ORDER.size();
        };
    }

    private static int rank(String value) {
        var index = ORDER.indexOf(value);
        return index < 0 ? ORDER.size() : index;
    }

    private GatewayReasoningEffort() {
    }
}
