package ai.core.api.server.knowledge;

import core.framework.api.web.service.QueryParam;

/**
 * Line-addressed read of one document by id or path, optionally of a historical version.
 *
 * @author xander
 */
public class ReadKnowledgeRequest {
    @QueryParam(name = "doc_id")
    public String docId;

    @QueryParam(name = "path")
    public String path;

    @QueryParam(name = "version")
    public Integer version;

    @QueryParam(name = "start_line")
    public Integer startLine;

    @QueryParam(name = "max_lines")
    public Integer maxLines;
}
