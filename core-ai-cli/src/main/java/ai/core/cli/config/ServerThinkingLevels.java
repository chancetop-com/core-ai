package ai.core.cli.config;

import ai.core.llm.domain.ReasoningEffort;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A core-ai server takes none, low, high and max, and turns them into the closest level the model declares.
 * This names each of them after the level the model ends up with, so that nobody picks "medium" and gets
 * "high". It has to agree with {@code GatewayReasoningEffort} in core-ai-server.
 *
 * @author xander
 */
final class ServerThinkingLevels {
    static final List<String> STANDARD = List.of("none", "low", "high", "max");
    private static final List<String> ORDER = List.of("minimal", "low", "medium", "high", "xhigh", "max");

    /** What the user sees to what the server is sent. Empty when the model leaves no choice. */
    static Map<String, String> offered(List<String> declared) {
        var offered = new LinkedHashMap<String, String>();
        if (declared == null || declared.isEmpty()) {
            STANDARD.forEach(level -> offered.put(level, level));
            return offered;
        }
        var levels = ranked(declared);
        if (levels.isEmpty()) return offered;
        for (var sent : List.of(ReasoningEffort.LOW, ReasoningEffort.HIGH, ReasoningEffort.MAX)) {
            offered.putIfAbsent(resolve(sent, levels), sent.name().toLowerCase(Locale.ROOT));
        }
        return offered;
    }

    /** What the user sees for a value that was sent, also for one another picker has saved. */
    static String shown(String sent, List<String> declared) {
        if (declared == null || declared.isEmpty()) return sent;
        var effort = ReasoningEffort.fromString(sent);
        var levels = ranked(declared);
        if (effort == null || effort == ReasoningEffort.NONE || levels.isEmpty()) return ModelThinking.DEFAULT;
        return resolve(effort, levels);
    }

    /** The server treats "none" like no level at all for these models, so it is not among them. */
    private static List<String> ranked(List<String> declared) {
        return declared.stream()
                .filter(level -> level != null && !"none".equalsIgnoreCase(level))
                .map(level -> level.toLowerCase(Locale.ROOT))
                .sorted(Comparator.comparingInt(ServerThinkingLevels::rank))
                .toList();
    }

    private static String resolve(ReasoningEffort effort, List<String> levels) {
        if (effort == ReasoningEffort.MAX) return levels.getLast();
        int target = ORDER.indexOf(effort.name().toLowerCase(Locale.ROOT));
        return levels.stream().filter(level -> rank(level) >= target).findFirst().orElse(levels.getLast());
    }

    private static int rank(String level) {
        int index = ORDER.indexOf(level);
        return index < 0 ? ORDER.size() : index;
    }

    private ServerThinkingLevels() {
    }
}
