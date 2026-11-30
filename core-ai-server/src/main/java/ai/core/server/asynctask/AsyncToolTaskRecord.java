package ai.core.server.asynctask;

import java.time.ZonedDateTime;

/**
 * Persisted long-running tool call (see {@link ai.core.tool.ToolCallAsyncTaskManager}): the manager's
 * serialized task under its own key, so pending work survives a restart and a server tick can list it.
 *
 * @author stephen
 */
public class AsyncToolTaskRecord {
    public String id;

    public String data;

    public ZonedDateTime updatedAt;
}
