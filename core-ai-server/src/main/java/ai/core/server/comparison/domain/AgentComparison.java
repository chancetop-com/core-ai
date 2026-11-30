package ai.core.server.comparison.domain;

import ai.core.server.domain.AgentPublishedConfig;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * One agent version comparison test: two frozen config variants plus governance fields.
 *
 * @author stephen
 */
public class AgentComparison {
    public String id;

    public String agentId;

    public String agentName;

    /** forkedFrom of the live agent at freeze time — variant sessions keep identity-injection semantics. */
    public String agentForkedFrom;

    /**
     * publishedAt of the live agent when the test started. A mismatch at adopt time means the agent was
     * edited mid-test and adopting a variant would overwrite newer changes.
     */
    public ZonedDateTime agentPublishedAt;

    public ComparisonStatus status;

    public ComparisonVariant variantA;

    public ComparisonVariant variantB;

    /** Saved version feeding variant A; null = the agent's current published config (resolved at start). */
    public String versionAId;

    /** Saved version feeding variant B; null = a copy of variant A's source. */
    public String versionBId;

    public List<String> participantUserIds;

    public String createdBy;

    public ZonedDateTime startedAt;

    public ZonedDateTime endedAt;

    /** "a" | "b" | null (nothing adopted by this comparison so far). */
    public String adoptedVariant;

    /**
     * Editable config of the live agent right before the last adoption, so an accidental adopt can be
     * reverted without guessing which side was live. Cleared when the adoption is reverted.
     */
    public AgentPublishedConfig preAdoptConfig;

    /**
     * updatedAt of the live agent right after the adopting publish. A mismatch means somebody touched
     * the agent since (edited or republished), which invalidates the revert snapshot.
     */
    public ZonedDateTime adoptAgentUpdatedAt;

    public Double budgetUsd;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
