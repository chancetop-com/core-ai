package ai.core.api.server.share;

import core.framework.api.json.Property;

/**
 * Response returned after forking a shared session. Never exposes the sharer's user or session id.
 *
 * @author xander
 */
public class ForkSharedSessionResponse {
    @Property(name = "session_id")
    public String sessionId;

    @Property(name = "title")
    public String title;

    @Property(name = "forked_from_message_seq")
    public Long forkedFromMessageSeq;

    @Property(name = "agent_id")
    public String agentId;

    @Property(name = "detached_no_tools")
    public Boolean detachedNoTools;

    @Property(name = "imported_file_count")
    public Integer importedFileCount;
}
