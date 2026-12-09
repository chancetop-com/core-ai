package ai.core.api.server.knowledge;

import core.framework.api.web.service.QueryParam;

/**
 * @author xander
 */
public class GetKnowledgeDocumentRequest {
    @QueryParam(name = "version")
    public Integer version;
}
