package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * Publish receipt stored inside the Agent document, written by the same conditional update that changes
 * the published config. Its presence with a matching candidate hash is what makes the publish auditable.
 *
 * @author core-ai
 */
public class AgentQualityReceipt {
    public String runId;

    public Integer policyRevision;

    public Integer definitionRevision;

    public String executionCandidateHash;

    public String metadataHash;

    public String gateResult;

    public Boolean exempted;

    public String exemptionReason;

    public String ruleResultDigest;

    public String routeFingerprint;

    public Integer warnCount;

    public ZonedDateTime publishedAt;
}
