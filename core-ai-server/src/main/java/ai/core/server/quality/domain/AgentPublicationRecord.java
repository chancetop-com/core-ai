package ai.core.server.quality.domain;

import java.time.ZonedDateTime;

/**
 * Append-only publish audit. Quality reports may expire; this record must still prove which gate decision
 * allowed each publish.
 *
 * @author core-ai
 */
public class AgentPublicationRecord {
    public String id;

    public String agentId;

    public Integer definitionRevision;

    public String runId;

    public String executionCandidateHash;

    public String metadataHash;

    public Integer policyRevision;

    public String routeFingerprint;

    public QualityGateResult gateResult;

    public String ruleResultDigest;

    public Integer warnCount;

    public String operationKeyHash;

    public String publishedBy;

    public ZonedDateTime publishedAt;
}
