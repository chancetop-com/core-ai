package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

/**
 * @author xander
 */
public class BatchUpsertKnowledgeDocumentResult {
    @Property(name = "path")
    public String path;

    @Property(name = "document_id")
    public String documentId;

    @Property(name = "outcome")
    public String outcome;

    @Property(name = "version")
    public Integer version;

    @Property(name = "message")
    public String message;
}
