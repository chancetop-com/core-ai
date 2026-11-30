package ai.core.server.domain;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author core-ai
 */
public class SessionFeedback {
    public String id;

    public String sessionId;

    public String userId;

    public String agentId;

    // === Layer 1: Outcome ===
    // COMPLETED | PARTIAL | FAILED
    public String outcome;

    // === Layer 2: Failure Reasons (taxonomy) ===
    // UNDERSTANDING | PLANNING | EXECUTION | TOOL_USAGE | OUTPUT | EFFICIENCY | COLLABORATION | RELIABILITY | OTHER
    public List<String> failureReasons;

    public String failureDetail;

    // === Layer 3: Agent Capability Ratings (1-5) ===
    public Integer understandingRating;

    public Integer problemSolvingRating;

    public Integer toolUsageRating;

    public Integer communicationRating;

    public Integer outcomeRating;

    // === Layer 4: Agent Work-style Fit ===
    // TOO_ACTIVE | JUST_RIGHT | TOO_CONSERVATIVE
    public String proactivityFit;

    // SHOULD_DECIDE | SHOULD_ASK | JUST_RIGHT
    public String decisionFit;

    // === Layer 5: Trust ===
    // FULLY_TRUST | MOSTLY_TRUST | NEED_CONFIRM | WOULD_NOT_USE
    public String trustLevel;

    // === Free Text ===
    public String comment;

    // === Auto-collected Session Data ===
    public String modelId;

    public Long tokenCount;

    public Long sessionDurationMs;

    public Integer toolCallCount;

    public Integer toolErrorCount;

    public Integer messageCount;

    public String source;

    public ZonedDateTime createdAt;
}
