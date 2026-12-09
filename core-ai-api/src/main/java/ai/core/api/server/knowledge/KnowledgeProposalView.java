package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.LocalDate;
import java.time.ZonedDateTime;

/**
 * Pending or reviewed change proposal against a native document in a knowledge space.
 *
 * @author xander
 */
public class KnowledgeProposalView {
    @NotNull
    @Property(name = "id")
    public String id;

    @NotNull
    @Property(name = "kb_id")
    public String kbId;

    @NotNull
    @Property(name = "patch_mode")
    public String patchMode;

    @Property(name = "target_document_id")
    public String targetDocumentId;

    @NotNull
    @Property(name = "target_path")
    public String targetPath;

    @Property(name = "base_version")
    public Integer baseVersion;

    @Property(name = "heading_path")
    public String headingPath;

    @Property(name = "old_text")
    public String oldText;

    @NotNull
    @Property(name = "new_text")
    public String newText;

    @NotNull
    @Property(name = "doc_type")
    public String docType;

    @Property(name = "title")
    public String title;

    @NotNull
    @Property(name = "reason")
    public String reason;

    @Property(name = "evidence_ref")
    public String evidenceRef;

    @Property(name = "stale_after")
    public LocalDate staleAfter;

    @NotNull
    @Property(name = "status")
    public String status;

    @NotNull
    @Property(name = "proposed_by_user_id")
    public String proposedByUserId;

    @Property(name = "session_id")
    public String sessionId;

    @Property(name = "reviewed_by")
    public String reviewedBy;

    @Property(name = "reviewed_at")
    public ZonedDateTime reviewedAt;

    @Property(name = "review_note")
    public String reviewNote;

    @NotNull
    @Property(name = "created_at")
    public ZonedDateTime createdAt;
}
