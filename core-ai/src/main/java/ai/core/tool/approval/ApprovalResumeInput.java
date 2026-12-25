package ai.core.tool.approval;

import ai.core.llm.domain.FunctionCall;

import java.util.List;

/**
 * @author Stephen
 */
public record ApprovalResumeInput(String approvalId, boolean approved, String rejectionReason,
                                  FunctionCall pendingCall, ApprovedCallReceipt approvedReceipt,
                                  List<FunctionCall> remainingCalls, AgentHarnessSnapshot harnessSnapshot,
                                  Runnable beforeApprovedToolExecute, Runnable afterApprovedToolExecute) {
    public ApprovalResumeInput {
        remainingCalls = remainingCalls == null ? List.of() : List.copyOf(remainingCalls);
    }
}
