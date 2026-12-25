package ai.core.server.approval;

import java.time.ZonedDateTime;

/**
 * Domain model for {@code app.tool_approval_tokens}.
 *
 * @author Stephen
 */
public class ToolApprovalTokenRecord {
    public String tokenId;
    public String approvalId;
    public String tokenHash;
    public String issuedBy;
    public String issuedChannel;
    public ZonedDateTime expiresAt;
    public ZonedDateTime consumedAt;
    public ZonedDateTime revokedAt;
    public ZonedDateTime createdAt;

    public boolean isExpired(ZonedDateTime now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }

    public boolean isActive(ZonedDateTime now) {
        return consumedAt == null && revokedAt == null && !isExpired(now);
    }
}
