package ai.core.server.domain;

import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public class AgentOutcomeGuardConfig {
    public Boolean enabled;

    public String rubric;

    public String rubricRef;

    public String resolvedRubricSnapshot;

    public List<AgentOutcomeProbeConfig> probes;

    public OutcomeGraderMode graderMode;

    public Double grayZoneLow;

    public Double grayZoneHigh;

    public String llmGraderModel;

    public Integer maxIterations;

    public OnGraderError onGraderError;

    public List<String> escalationTriggerJsonPaths;

    public List<String> requiredEvidenceTools;

    public Integer toolEvidenceMaxChars;

    public List<String> evidenceIncludeTools;

    public List<String> evidenceExcludeTools;

    public Map<String, String> decisionConfig;

    public Map<String, String> llmConfig;

    public Map<String, String> agentConfig;

    public Map<String, String> externalConfig;
}
