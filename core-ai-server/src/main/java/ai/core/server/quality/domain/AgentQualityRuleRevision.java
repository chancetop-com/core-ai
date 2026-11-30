package ai.core.server.quality.domain;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * Immutable rule definition. A report or receipt records the revision it ran, so later edits never change
 * the meaning of history.
 *
 * @author core-ai
 */
public class AgentQualityRuleRevision {
    public String id;

    public String ruleId;

    /** Stable public rule key used in reports; {@link #ruleId} is the internal document identity. */
    public String ruleKey;

    public Integer revision;

    public String name;

    public String category;

    public String description;

    public String rationale;

    public QualityRuleKind kind;

    public String evaluatorKey;

    public Integer evaluatorVersion;

    public Map<String, String> parameters;

    public List<String> inputSelector;

    public String decisionType;

    public String decisionQuestion;

    public String decisionInstruction;

    public Map<String, String> decisionCriteria;

    public List<String> decisionLevels;

    public String decisionPolarity;

    public Double affirmativeThreshold;

    public Double negativeThreshold;

    public String modelAlias;

    public String expectedRouteFingerprint;

    public String messageTemplate;

    public String remediationTemplate;

    public Boolean tested;

    public ZonedDateTime testedAt;

    public String testSummary;

    public String changeReason;

    public String createdBy;

    public ZonedDateTime createdAt;
}
