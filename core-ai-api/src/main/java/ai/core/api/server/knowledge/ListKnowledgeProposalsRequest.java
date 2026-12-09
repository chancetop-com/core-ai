package ai.core.api.server.knowledge;

import core.framework.api.web.service.QueryParam;

/**
 * Query parameters for listing proposals in a knowledge space.
 *
 * @author xander
 */
public class ListKnowledgeProposalsRequest {
    @QueryParam(name = "status")
    public String status;

    @QueryParam(name = "limit")
    public Integer limit;
}
