package ai.core.server.domain;

import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public class AgentOutcomeProbeConfig {
    public String name;

    public OutcomeProbeType type;

    public String instructions;

    public Map<String, String> criteria;

    public List<String> levels;

    public String failWhen;

    public Double failThreshold;

    public Double grayZoneLow;

    public String remediationHint;
}
