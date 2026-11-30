package ai.core.server.quality.domain;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * One quality evaluation. Runs are independent of the Agent's DRAFT/PUBLISHED status: a green light is
 * identified by the candidate hashes, not by "the agent is published".
 *
 * @author core-ai
 */
public class AgentQualityRun {
    public String id;

    public String agentId;

    public String actor;

    public QualityGateMode mode;

    public String idempotencyKey;

    public String operationKeyHash;

    public Integer definitionRevision;

    public String executionCandidateHash;

    public String metadataHash;

    public String dependencyFingerprint;

    public Integer policyRevision;

    public QualityRunStatus runStatus;

    public QualityGateResult gateResult;

    public Boolean checksComplete;

    /** Summary counts for list/health consumers; null on runs written before these columns existed. */
    public Integer warnCount;

    public Integer blockFailCount;

    public Integer incompleteCount;

    /** True when the subject skipped rule evaluation because it is built-in or whitelisted. */
    public Boolean exempted;

    public String exemptionReason;

    public List<StoredQualityIssue> issues;

    public List<StoredRuleResult> ruleResults;

    public String routeFingerprint;

    public String ruleResultDigest;

    public Map<String, String> modelUsage;

    public String shadowExecutionError;

    public ZonedDateTime createdAt;

    public ZonedDateTime finishedAt;

    public ZonedDateTime expiresAt;
}
