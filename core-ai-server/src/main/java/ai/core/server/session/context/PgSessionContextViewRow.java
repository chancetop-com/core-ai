package ai.core.server.session.context;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class PgSessionContextViewRow {
    @Column(name = "id")
    public String id;

    @Column(name = "session_id")
    public String sessionId;

    @Column(name = "view_seq")
    public Long viewSeq;

    @Column(name = "after_turn_id")
    public String afterTurnId;

    @Column(name = "after_llm_seq")
    public Long afterLlmSeq;

    @Column(name = "view_type")
    public String viewType;

    @Column(name = "synthetic_messages_json")
    public String syntheticMessagesJson;

    @Column(name = "kept_message_ids_json")
    public String keptMessageIdsJson;

    @Column(name = "invalidated_by_rewind")
    public Boolean invalidatedByRewind;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
