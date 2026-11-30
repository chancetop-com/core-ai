package ai.core.server.skill.quality.domain;

import ai.core.server.quality.domain.QualityRuleKind;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * Immutable skill rule definition. Reports and receipts record the revision they ran, so a later edit never
 * changes the meaning of history.
 *
 * @author core-ai
 */
public class SkillQualityRuleRevision {
    public String id;

    public String ruleId;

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
