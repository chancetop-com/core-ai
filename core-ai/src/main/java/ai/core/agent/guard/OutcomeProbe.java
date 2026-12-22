package ai.core.agent.guard;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public record OutcomeProbe(String name, OutcomeProbeType type, String instructions, Map<String, String> criteria,
                           List<String> levels, String failWhen, Double failThreshold, Double grayZoneLow, String remediationHint) {
    public OutcomeProbe {
        criteria = criteria == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(criteria));
        levels = levels == null ? List.of() : List.copyOf(levels);
    }
}
