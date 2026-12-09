package ai.core.server.knowledge.store;

import core.framework.db.Column;

import java.time.LocalDate;
import java.time.ZonedDateTime;

/**
 * Row projection of {@code knowledge.proposals}.
 *
 * @author xander
 */
public class PgKnowledgeProposalRow {
    @Column(name = "id")
    public String id;

    @Column(name = "kb_id")
    public String kbId;

    @Column(name = "patch_mode")
    public String patchMode;

    @Column(name = "target_document_id")
    public String targetDocumentId;

    @Column(name = "target_path")
    public String targetPath;

    @Column(name = "base_version")
    public Integer baseVersion;

    @Column(name = "heading_path")
    public String headingPath;

    @Column(name = "old_text")
    public String oldText;

    @Column(name = "new_text")
    public String newText;

    @Column(name = "doc_type")
    public String docType;

    @Column(name = "title")
    public String title;

    @Column(name = "reason")
    public String reason;

    @Column(name = "evidence_ref")
    public String evidenceRef;

    @Column(name = "stale_after")
    public LocalDate staleAfter;

    @Column(name = "status")
    public String status;

    @Column(name = "proposed_by_user_id")
    public String proposedByUserId;

    @Column(name = "session_id")
    public String sessionId;

    @Column(name = "reviewed_by")
    public String reviewedBy;

    @Column(name = "reviewed_at")
    public ZonedDateTime reviewedAt;

    @Column(name = "review_note")
    public String reviewNote;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
