package ai.core.api.server.agent;

import core.framework.api.json.Property;

import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public class AgentOutcomeProbeConfigView {
    @Property(name = "name")
    public String name;

    @Property(name = "type")
    public OutcomeProbeTypeView type;

    @Property(name = "instructions")
    public String instructions;

    @Property(name = "criteria")
    public Map<String, String> criteria;

    @Property(name = "levels")
    public List<String> levels;

    @Property(name = "fail_when")
    public String failWhen;

    @Property(name = "fail_threshold")
    public Double failThreshold;

    @Property(name = "gray_zone_low")
    public Double grayZoneLow;

    @Property(name = "remediation_hint")
    public String remediationHint;
}
