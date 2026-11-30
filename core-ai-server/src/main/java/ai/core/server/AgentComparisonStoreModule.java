package ai.core.server;

import ai.core.server.comparison.AgentComparisonStore;
import ai.core.server.comparison.ComparisonVoteStore;
import ai.core.server.comparison.PgAgentComparisonStore;
import ai.core.server.comparison.PgComparisonVoteStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class AgentComparisonStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(AgentComparisonStore.class, bind(PgAgentComparisonStore.class));
        bind(ComparisonVoteStore.class, bind(PgComparisonVoteStore.class));
    }
}
