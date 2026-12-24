package ai.core.server;

import ai.core.server.session.ChatMessageStore;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.session.PgChatMessageStore;
import ai.core.server.session.PgChatSessionStore;
import ai.core.server.session.context.PgSessionContextViewStore;
import ai.core.server.session.context.PgSessionLlmMessageStore;
import ai.core.server.session.context.PgSessionTurnStore;
import ai.core.server.session.context.SessionContextViewStore;
import ai.core.server.session.context.SessionLlmMessageStore;
import ai.core.server.session.context.SessionTurnStore;
import ai.core.server.session.fork.PgSessionForkIdempotencyStore;
import ai.core.server.session.fork.SessionForkIdempotencyStore;
import core.framework.module.Module;

/**
 * Binds the chat session store before any module that injects it. ProjectAttributionModule builds
 * ProjectArtifactBinder during platform startup, earlier than the session runtime module.
 *
 * @author stephen
 */
public class SessionStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(ChatSessionStore.class, bind(PgChatSessionStore.class));
        bind(ChatMessageStore.class, bind(PgChatMessageStore.class));
        bind(SessionTurnStore.class, bind(PgSessionTurnStore.class));
        bind(SessionLlmMessageStore.class, bind(PgSessionLlmMessageStore.class));
        bind(SessionContextViewStore.class, bind(PgSessionContextViewStore.class));
        bind(SessionForkIdempotencyStore.class, bind(PgSessionForkIdempotencyStore.class));
    }
}
