package ai.core.server.approval;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.tool_approval_tokens}.
 *
 * @author Stephen
 */
public class PgToolApprovalTokenRow {
    @Column(name = "token_id")
    public String tokenId;

    @Column(name = "approval_id")
    public String approvalId;

    @Column(name = "token_hash")
    public String tokenHash;

    @Column(name = "issued_by")
    public String issuedBy;

    @Column(name = "issued_channel")
    public String issuedChannel;

    @Column(name = "expires_at")
    public ZonedDateTime expiresAt;

    @Column(name = "consumed_at")
    public ZonedDateTime consumedAt;

    @Column(name = "revoked_at")
    public ZonedDateTime revokedAt;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
