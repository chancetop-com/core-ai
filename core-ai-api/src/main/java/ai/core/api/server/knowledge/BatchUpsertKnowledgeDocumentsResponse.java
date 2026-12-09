package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class BatchUpsertKnowledgeDocumentsResponse {
    @Property(name = "results")
    public List<BatchUpsertKnowledgeDocumentResult> results;

    @Property(name = "created")
    public Integer created;

    @Property(name = "updated")
    public Integer updated;

    @Property(name = "unchanged")
    public Integer unchanged;

    @Property(name = "skipped")
    public Integer skipped;

    @Property(name = "rejected")
    public Integer rejected;
}
