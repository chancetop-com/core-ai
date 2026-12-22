package ai.core.api.server.agent;

import core.framework.api.json.Property;

import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public class AgentOutcomeGuardConfigView {
    @Property(name = "enabled")
    public Boolean enabled;

    @Property(name = "rubric")
    public String rubric;

    @Property(name = "rubric_ref")
    public String rubricRef;

    @Property(name = "probes")
    public List<AgentOutcomeProbeConfigView> probes;

    @Property(name = "grader_mode")
    public OutcomeGraderModeView graderMode;

    @Property(name = "gray_zone_low")
    public Double grayZoneLow;

    @Property(name = "gray_zone_high")
    public Double grayZoneHigh;

    @Property(name = "llm_grader_model")
    public String llmGraderModel;

    @Property(name = "max_iterations")
    public Integer maxIterations;

    @Property(name = "on_grader_error")
    public OnGraderErrorView onGraderError;

    @Property(name = "escalation_trigger_json_paths")
    public List<String> escalationTriggerJsonPaths;

    @Property(name = "required_evidence_tools")
    public List<String> requiredEvidenceTools;

    @Property(name = "tool_evidence_max_chars")
    public Integer toolEvidenceMaxChars;

    @Property(name = "evidence_include_tools")
    public List<String> evidenceIncludeTools;

    @Property(name = "evidence_exclude_tools")
    public List<String> evidenceExcludeTools;

    @Property(name = "decision_config")
    public Map<String, String> decisionConfig;

    @Property(name = "llm_config")
    public Map<String, String> llmConfig;

    @Property(name = "agent_config")
    public Map<String, String> agentConfig;

    @Property(name = "external_config")
    public Map<String, String> externalConfig;
}
