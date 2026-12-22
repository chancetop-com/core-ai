package ai.core.server;

import ai.core.server.run.AgentRunIdempotencyStore;
import ai.core.server.run.AgentRunStore;
import ai.core.server.run.PgAgentRunIdempotencyRow;
import ai.core.server.run.PgAgentRunIdempotencyStore;
import ai.core.server.run.PgAgentRunStatusRow;
import ai.core.server.run.PgAgentRunStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class AgentRunStoreModule extends Module {
    @Override
    protected void initialize() {
        db().view(PgAgentRunStatusRow.class);
        db().view(PgAgentRunIdempotencyRow.class);
        bind(AgentRunIdempotencyStore.class, bind(PgAgentRunIdempotencyStore.class));
        bind(AgentRunStore.class, bind(PgAgentRunStore.class));
    }
}
