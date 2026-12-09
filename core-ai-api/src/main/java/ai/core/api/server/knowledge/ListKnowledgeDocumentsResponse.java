package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class ListKnowledgeDocumentsResponse {
    @Property(name = "documents")
    public List<KnowledgeDocumentSummaryView> documents;
}
