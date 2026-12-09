package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotBlank;
import core.framework.api.validate.NotNull;

import java.time.LocalDate;

/**
 * Request to propose creating, appending to, or patching a native document in a knowledge space.
 *
 * @author xander
 */
public class CreateKnowledgeProposalRequest {
    @NotNull
    @NotBlank
    @Property(name = "patch_mode")
    public String patchMode;

    @Property(name = "target_document_id")
    public String targetDocumentId;

    @Property(name = "target_path")
    public String targetPath;

    @Property(name = "base_version")
    public Integer baseVersion;

    @Property(name = "heading_path")
    public String headingPath;

    @Property(name = "old_text")
    public String oldText;

    @NotNull
    @NotBlank
    @Property(name = "new_text")
    public String newText;

    @Property(name = "doc_type")
    public String docType;

    @Property(name = "title")
    public String title;

    @NotNull
    @NotBlank
    @Property(name = "reason")
    public String reason;

    @Property(name = "evidence_ref")
    public String evidenceRef;

    @Property(name = "stale_after")
    public LocalDate staleAfter;

    @Property(name = "session_id")
    public String sessionId;
}
