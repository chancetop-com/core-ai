package ai.core.tool.approval;

/**
 * @author Stephen
 */
public record ToolApprovalRule(String matchedRefId, Integer waitTimeoutSeconds, Integer tokenTtlSeconds,
                               String onWaitTimeout, String businessGuideUrl) {
}
