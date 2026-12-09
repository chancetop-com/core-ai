package ai.core.api.server.knowledge;

import core.framework.api.web.service.QueryParam;

/**
 * Keyword search inside one knowledge space; {@code q} is space-separated keywords, not a sentence.
 *
 * @author xander
 */
public class SearchKnowledgeRequest {
    @QueryParam(name = "q")
    public String query;

    @QueryParam(name = "prefix")
    public String prefix;

    @QueryParam(name = "exclude_doc_id")
    public String excludeDocId;

    @QueryParam(name = "limit")
    public Integer limit;
}
