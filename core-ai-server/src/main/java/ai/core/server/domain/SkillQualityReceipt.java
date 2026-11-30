package ai.core.server.domain;

import ai.core.server.quality.domain.QualityGateResult;

import java.time.ZonedDateTime;

/**
 * The gate result pinned to the exact package digest that was written. A later report may expire; this
 * receipt stays with the skill so "this revision was checked" remains provable.
 *
 * @author core-ai
 */
public class SkillQualityReceipt {
    public String runId;

    public Integer policyRevision;

    public Integer revision;

    public String packageDigest;

    public String metadataHash;

    public QualityGateResult gateResult;

    public Boolean exempted;

    public String exemptionReason;

    public Boolean checksComplete;

    public Integer warnCount;

    public String ruleResultDigest;

    public ZonedDateTime checkedAt;
}
