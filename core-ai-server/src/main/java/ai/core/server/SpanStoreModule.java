package ai.core.server;

import ai.core.server.trace.PgSpanStore;
import ai.core.server.trace.SpanStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class SpanStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(SpanStore.class, bind(PgSpanStore.class));
    }
}
