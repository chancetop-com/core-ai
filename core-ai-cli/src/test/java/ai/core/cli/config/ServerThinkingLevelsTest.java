package ai.core.cli.config;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The same cases as GatewayReasoningEffortTest in core-ai-server: a level the user sees has to be the one
 * the server makes of what it is sent.
 *
 * @author xander
 */
class ServerThinkingLevelsTest {
    private static void check(List<String> declared, Map<String, String> expected) {
        assertEquals(expected, ServerThinkingLevels.offered(declared), declared::toString);
        expected.forEach((shown, sent) -> assertEquals(shown, ServerThinkingLevels.shown(sent, declared), declared::toString));
    }

    @Test
    void offersTheLevelTheServerMakesOfEachValue() {
        check(List.of("low", "medium", "high", "xhigh"), Map.of("low", "low", "high", "high", "xhigh", "max"));
        check(List.of("none", "low", "medium", "high"), Map.of("low", "low", "high", "high"));
        check(List.of("low", "medium"), Map.of("low", "low", "medium", "high"));
        check(List.of("minimal", "high"), Map.of("high", "low"));
        check(List.of("high"), Map.of("high", "low"));
        check(List.of("xhigh", "low", "max"), Map.of("low", "low", "xhigh", "high", "max", "max"));
        check(List.of("none"), Map.of());
    }
}
