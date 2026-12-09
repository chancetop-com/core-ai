package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * Paginated response for listing asynchronous invocations.
 *
 * @author xander
 */
public class ListAsyncRunsResponse {
    @NotNull
    @Property(name = "runs")
    public List<AsyncRunView> runs;

    @NotNull
    @Property(name = "total")
    public Long total;
}
