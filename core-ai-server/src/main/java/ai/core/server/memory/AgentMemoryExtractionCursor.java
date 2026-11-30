package ai.core.server.memory;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author stephen
 */
public class AgentMemoryExtractionCursor {
    public String id;

    public String agentId;

    public ZonedDateTime lastProcessedAt;

    public List<String> lastTraceIds;

    public ZonedDateTime updatedAt;
}
