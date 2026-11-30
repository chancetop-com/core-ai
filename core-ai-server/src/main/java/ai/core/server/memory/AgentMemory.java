package ai.core.server.memory;

import ai.core.server.memory.experiment.MemoryLayer;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author stephen
 */
public class AgentMemory {
    public String id;

    public String agentId;

    public String type;

    public MemoryLayer layer;

    public String content;

    public List<String> sourceTraceIds;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
