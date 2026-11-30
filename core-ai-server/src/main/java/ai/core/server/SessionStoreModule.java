package ai.core.server;

import ai.core.server.session.ChatMessageStore;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.session.PgChatMessageStore;
import ai.core.server.session.PgChatSessionStore;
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
    }
}
