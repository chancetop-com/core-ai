package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class ListKnowledgeBasesResponse {
    @Property(name = "bases")
    public List<KnowledgeBaseView> bases;
}
