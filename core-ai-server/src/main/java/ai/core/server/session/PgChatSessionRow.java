package ai.core.server.session;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class PgChatSessionRow {
    @Column(name = "id")
    public String id;

    @Column(name = "user_id")
    public String userId;

    @Column(name = "agent_id")
    public String agentId;

    @Column(name = "source")
    public String source;

    @Column(name = "comparison_id")
    public String comparisonId;

    @Column(name = "comparison_pair_id")
    public String comparisonPairId;

    @Column(name = "comparison_variant")
    public String comparisonVariant;

    @Column(name = "title")
    public String title;

    @Column(name = "message_count")
    public Long messageCount;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "last_message_at")
    public ZonedDateTime lastMessageAt;

    @Column(name = "notify_on_complete")
    public Boolean notifyOnComplete;

    @Column(name = "workspace_id")
    public String workspaceId;

    @Column(name = "workspace_generation")
    public Long workspaceGeneration;

    @Column(name = "forked_from_session_id")
    public String forkedFromSessionId;

    @Column(name = "forked_from_turn_id")
    public String forkedFromTurnId;

    @Column(name = "forked_from_message_seq")
    public Long forkedFromMessageSeq;

    @Column(name = "fork_source")
    public String forkSource;

    @Column(name = "forked_from_share_id")
    public String forkedFromShareId;

    @Column(name = "forked_at")
    public ZonedDateTime forkedAt;

    @Column(name = "detached_no_tools")
    public Boolean detachedNoTools;

    @Column(name = "internal_access_scope")
    public String internalAccessScope;

    @Column(name = "inherited_knowledge_base_ids")
    public String inheritedKnowledgeBaseIds;

    @Column(name = "deleted_at")
    public ZonedDateTime deletedAt;

    @Column(name = "data")
    public String data;
}
