package ai.core.server;

import ai.core.api.server.knowledge.KnowledgeWebService;
import ai.core.server.knowledge.KnowledgeAccessPolicy;
import ai.core.server.knowledge.KnowledgeBaseService;
import ai.core.server.knowledge.KnowledgeDocumentService;
import ai.core.server.knowledge.KnowledgeWebServiceImpl;
import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.knowledge.store.PgKnowledgeBaseStore;
import ai.core.server.knowledge.store.PgKnowledgeCountRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentStore;
import ai.core.server.knowledge.store.PgKnowledgeMemberRow;
import ai.core.server.knowledge.store.PgKnowledgeRevisionRow;
import core.framework.module.Module;

/**
 * Knowledge spaces (docs/cn/design-knowledge-base.md): PostgreSQL stores, space roles and the REST surface shared by the
 * web console and core-ai-cli. Requires PermissionService, so it loads after ApiUserModule.
 *
 * @author xander
 */
public class KnowledgeModule extends Module {
    @Override
    protected void initialize() {
        db().view(PgKnowledgeBaseRow.class);
        db().view(PgKnowledgeMemberRow.class);
        db().view(PgKnowledgeDocumentRow.class);
        db().view(PgKnowledgeRevisionRow.class);
        db().view(PgKnowledgeCountRow.class);
        bind(PgKnowledgeBaseStore.class);
        bind(PgKnowledgeDocumentStore.class);
        bind(KnowledgeAccessPolicy.class);
        bind(KnowledgeBaseService.class);
        bind(KnowledgeDocumentService.class);
        api().service(KnowledgeWebService.class, bind(KnowledgeWebServiceImpl.class));
    }
}
