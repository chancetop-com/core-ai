package ai.core.server.approval;

import ai.core.server.web.TypedWebError;
import ai.core.utils.JsonUtil;
import core.framework.api.http.HTTPStatus;
import core.framework.log.ErrorCode;
import core.framework.log.Severity;

import java.util.LinkedHashMap;

/**
 * Typed HTTP errors for tool call user approval workflows.
 *
 * @author Stephen
 */
public final class ToolApprovalException extends RuntimeException implements ErrorCode, TypedWebError {
    public static final String TOKEN_EXPIRED = "TOKEN_EXPIRED";
    public static final String TOKEN_INVALID = "TOKEN_INVALID";
    public static final String TOKEN_LIMIT_EXCEEDED = "TOKEN_LIMIT_EXCEEDED";
    public static final String ALREADY_DECIDED = "ALREADY_DECIDED";
    public static final String ARGS_DIGEST_MISMATCH = "ARGS_DIGEST_MISMATCH";
    public static final String APPROVAL_APPROVER_MISMATCH = "APPROVAL_APPROVER_MISMATCH";
    private static final long serialVersionUID = 1L;

    public static ToolApprovalException tokenExpired(String approvalStatus, String approvalPageUrl, boolean canApproveLoggedIn) {
        var extra = new LinkedHashMap<String, Object>();
        extra.put("approval_status", approvalStatus);
        extra.put("approval_page_url", approvalPageUrl);
        extra.put("can_approve_logged_in", canApproveLoggedIn);
        return new ToolApprovalException(TOKEN_EXPIRED, HTTPStatus.GONE,
                "Approval capability token has expired; the approval is still " + approvalStatus,
                JsonUtil.toJson(extra));
    }

    public static ToolApprovalException tokenInvalid(String message) {
        return new ToolApprovalException(TOKEN_INVALID, HTTPStatus.GONE, message, null);
    }

    public static ToolApprovalException tokenLimitExceeded(int limit) {
        return new ToolApprovalException(TOKEN_LIMIT_EXCEEDED, HTTPStatus.TOO_MANY_REQUESTS,
                "Active capability token limit (" + limit + ") reached; pass rotate=true to revoke old tokens", null);
    }

    public static ToolApprovalException alreadyDecided(String status) {
        return new ToolApprovalException(ALREADY_DECIDED, HTTPStatus.CONFLICT,
                "Approval is already decided with status=" + status, null);
    }

    public static ToolApprovalException argsDigestMismatch() {
        return new ToolApprovalException(ARGS_DIGEST_MISMATCH, HTTPStatus.CONFLICT,
                "expected_args_sha256 does not match frozen tool arguments", null);
    }

    public static ToolApprovalException approverMismatch() {
        return new ToolApprovalException(APPROVAL_APPROVER_MISMATCH, HTTPStatus.FORBIDDEN,
                "Only the expected approver can perform this action", null);
    }

    private final String code;
    private final HTTPStatus httpStatus;
    private final String extra;

    private ToolApprovalException(String code, HTTPStatus httpStatus, String message, String extra) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
        this.extra = extra;
    }

    @Override
    public String errorCode() {
        return code;
    }

    @Override
    public Severity severity() {
        return Severity.WARN;
    }

    @Override
    public HTTPStatus status() {
        return httpStatus;
    }

    @Override
    public String extraJson() {
        return extra;
    }
}
