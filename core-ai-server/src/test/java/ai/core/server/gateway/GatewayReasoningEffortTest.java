package ai.core.server.gateway;

import ai.core.llm.domain.ReasoningEffort;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The same cases as ServerThinkingLevelsTest in core-ai-cli, which names the levels in the app after what
 * comes out here.
 *
 * @author xander
 */
class GatewayReasoningEffortTest {
    private static void check(List<String> declared, String low, String high, String max) {
        assertEquals(low, GatewayReasoningEffort.resolve(ReasoningEffort.LOW, declared), declared::toString);
        assertEquals(high, GatewayReasoningEffort.resolve(ReasoningEffort.HIGH, declared), declared::toString);
        assertEquals(max, GatewayReasoningEffort.resolve(ReasoningEffort.MAX, declared), declared::toString);
    }

    @Test
    void mapsEachValueToALevelTheModelDeclares() {
        check(List.of("low", "medium", "high", "xhigh"), "low", "high", "xhigh");
        check(List.of("none", "low", "medium", "high"), "low", "high", "high");
        check(List.of("low", "medium"), "low", "medium", "medium");
        check(List.of("minimal", "high"), "high", "high", "high");
        check(List.of("high"), "high", "high", "high");
        check(List.of("xhigh", "low", "max"), "low", "xhigh", "max");
        check(List.of("none"), "none", "none", "none");
    }
}
