package ai.core.tool.approval;

/**
 * @author Stephen
 */
public record ApprovedCallReceipt(String approvalId, String callId, String toolName, String argsSha256) {
}
