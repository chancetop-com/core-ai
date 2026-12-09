package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * Synchronizes read-only EXTERNAL mirrors (Git docs, site snapshots); used by {@code core-ai-cli knowledge sync}.
 *
 * @author xander
 */
public class BatchUpsertKnowledgeDocumentsRequest {
    @NotNull
    @Property(name = "items")
    public List<BatchUpsertKnowledgeDocumentItem> items;

    @Property(name = "source_ref")
    public String sourceRef;
}
