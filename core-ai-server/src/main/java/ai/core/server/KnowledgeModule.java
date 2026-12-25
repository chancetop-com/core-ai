package ai.core.server;

import ai.core.api.server.knowledge.KnowledgeWebService;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.knowledge.KnowledgeAccessPolicy;
import ai.core.server.knowledge.KnowledgeBaseService;
import ai.core.server.knowledge.KnowledgeDocumentService;
import ai.core.server.knowledge.KnowledgeProposalService;
import ai.core.server.knowledge.KnowledgeSearchService;
import ai.core.server.knowledge.KnowledgeWebServiceImpl;
import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.knowledge.store.PgKnowledgeBaseStore;
import ai.core.server.knowledge.store.PgKnowledgeCountRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentStore;
import ai.core.server.knowledge.store.PgKnowledgeLinkedDocRow;
import ai.core.server.knowledge.store.PgKnowledgeMemberRow;
import ai.core.server.knowledge.store.PgKnowledgePinnedRow;
import ai.core.server.knowledge.store.PgKnowledgeProposalRow;
import ai.core.server.knowledge.store.PgKnowledgeProposalStore;
import ai.core.server.knowledge.store.PgKnowledgeRevisionRow;
import ai.core.server.knowledge.store.PgKnowledgeSearchStore;
import ai.core.server.knowledge.store.PgKnowledgeSectionHitRow;
import ai.core.server.knowledge.store.PgKnowledgeTextRow;
import ai.core.server.session.SessionKnowledgeHelper;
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
        db().view(PgKnowledgeSectionHitRow.class);
        db().view(PgKnowledgeTextRow.class);
        db().view(PgKnowledgePinnedRow.class);
        db().view(PgKnowledgeLinkedDocRow.class);
        db().view(PgKnowledgeProposalRow.class);
        bind(PgKnowledgeBaseStore.class);
        bind(PgKnowledgeDocumentStore.class);
        bind(PgKnowledgeSearchStore.class);
        bind(PgKnowledgeProposalStore.class);
        bind(KnowledgeAccessPolicy.class);
        bind(KnowledgeBaseService.class);
        bind(KnowledgeDocumentService.class);
        bind(KnowledgeSearchService.class);
        bind(KnowledgeProposalService.class);
        bean(KnowledgeBaseService.class).agentDefinitionStore(bean(AgentDefinitionStore.class));
        api().service(KnowledgeWebService.class, bind(KnowledgeWebServiceImpl.class));
        SessionKnowledgeHelper.install(bean(KnowledgeSearchService.class), bean(KnowledgeBaseService.class),
            bean(KnowledgeProposalService.class));
    }
}
