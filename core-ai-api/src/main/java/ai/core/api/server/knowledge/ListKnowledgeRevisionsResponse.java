package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class ListKnowledgeRevisionsResponse {
    @Property(name = "revisions")
    public List<KnowledgeRevisionView> revisions;
}
