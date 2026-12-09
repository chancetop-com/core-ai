package ai.core.api.server.knowledge;

import core.framework.api.web.service.QueryParam;

/**
 * @author xander
 */
public class ListKnowledgeDocumentsRequest {
    @QueryParam(name = "prefix")
    public String prefix;

    @QueryParam(name = "include_archived")
    public Boolean includeArchived;
}
