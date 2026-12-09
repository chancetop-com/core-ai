package ai.core.server.knowledge;

import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ApproveToolCallRequest;
import ai.core.api.server.session.SendMessageRequest;
import ai.core.api.server.share.CreateSessionShareRequest;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.AgentPortService;
import ai.core.server.agent.AgentPublishService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentKnowledgeConfig;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentSnapshotSource;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.WorkflowPublishedVersion;
import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.knowledge.store.PgKnowledgeBaseStore;
import ai.core.server.knowledge.tool.KnowledgePinnedLifecycle;
import ai.core.server.knowledge.tool.KnowledgeToolProvider;
import ai.core.server.knowledge.tool.KnowledgeToolScope;
import ai.core.server.messaging.CommandPublisher;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.session.SessionKnowledgeHelper;
import ai.core.server.share.SessionShareService;
import ai.core.server.web.AgentSessionWebServiceImpl;
import ai.core.server.web.auth.AuthContext;
import ai.core.server.workflow.WorkflowPrivateAgentSafetyValidator;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.tools.TaskTool;
import core.framework.json.JSON;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies Phase 3 fail-closed security boundaries across publish, visibility downgrade, session sealing,
 * non-interactive runs, workflows, sub-agents, session sharing, agent export, and TaskTool child stripping.
 *
 * @author xander
 */
@SuppressFBWarnings("RFI_SET_ACCESSIBLE")
class KnowledgeFailClosedSecurityTest {
    private KnowledgeBaseService baseService;
    private KnowledgeSearchService searchService;

    @BeforeEach
    void setUp() {
        baseService = mock(KnowledgeBaseService.class);
        searchService = mock(KnowledgeSearchService.class);
        SessionKnowledgeHelper.install(searchService, baseService, null);
    }

    @AfterEach
    void tearDown() {
        SessionKnowledgeHelper.install(null, null, null);
    }

    @Test
    void publishRejectsPrivateSpaceOnSharedAgentAndAllowsPersonalFork() {
        var privateBase = baseRow("kb-priv", KnowledgeValues.VISIBILITY_PRIVATE, KnowledgeValues.BASE_ACTIVE);
        var publicBase = baseRow("kb-pub", KnowledgeValues.VISIBILITY_PUBLIC, KnowledgeValues.BASE_ACTIVE);
        when(baseService.get("u-1", "kb-priv", KnowledgeRole.VIEWER, KnowledgeChannel.WEB))
            .thenReturn(new KnowledgeBaseService.Access(privateBase, KnowledgeRole.OWNER));
        when(baseService.get("u-1", "kb-pub", KnowledgeRole.VIEWER, KnowledgeChannel.WEB))
            .thenReturn(new KnowledgeBaseService.Access(publicBase, KnowledgeRole.VIEWER));

        var sharedWithPrivate = agentWithKnowledge("agent-1", "kb-priv", null);
        assertThrows(BadRequestException.class, () -> SessionKnowledgeHelper.requireAllPublicForPublish(sharedWithPrivate, "u-1"));

        var publishService = new AgentPublishService();
        assertThrows(BadRequestException.class, () -> publishService.publish(sharedWithPrivate, "u-1", null));

        var sharedWithPublic = agentWithKnowledge("agent-2", "kb-pub", null);
        assertDoesNotThrow(() -> SessionKnowledgeHelper.requireAllPublicForPublish(sharedWithPublic, "u-1"));

        var personalFork = agentWithKnowledge("agent-fork", "kb-priv", "template-1");
        assertDoesNotThrow(() -> SessionKnowledgeHelper.requireAllPublicForPublish(personalFork, "u-1"));
    }

    @Test
    void visibilityDowngradeBlockedWhenPublishedAgentReferencesSpace() {
        var realBaseService = new KnowledgeBaseService();
        var baseStore = mock(PgKnowledgeBaseStore.class);
        var policy = mock(KnowledgeAccessPolicy.class);
        var agentStore = mock(AgentDefinitionStore.class);
        realBaseService.baseStore = baseStore;
        realBaseService.accessPolicy = policy;
        realBaseService.agentDefinitionStore(agentStore);

        var row = baseRow("kb-pub", KnowledgeValues.VISIBILITY_PUBLIC, KnowledgeValues.BASE_ACTIVE);
        when(baseStore.get("kb-pub", "u-1")).thenReturn(Optional.of(row));
        when(policy.require(row, "u-1", KnowledgeRole.ADMIN, KnowledgeChannel.WEB)).thenReturn(KnowledgeRole.OWNER);

        var publishedAgent = agentWithKnowledge("agent-pub", "kb-pub", null);
        publishedAgent.status = AgentStatus.PUBLISHED;
        publishedAgent.publishedConfig = new AgentPublishedConfig();
        publishedAgent.publishedConfig.knowledgeConfig = publishedAgent.knowledgeConfig;
        when(agentStore.find(any())).thenReturn(List.of(publishedAgent));

        assertThrows(ConflictException.class, () -> realBaseService.update("u-1", "kb-pub",
            new KnowledgeBaseService.UpdateBase(null, null, KnowledgeValues.VISIBILITY_PRIVATE, null, null, null),
            KnowledgeChannel.WEB));
        verify(baseStore, never()).update(any());
    }

    @Test
    void revokedOrArchivedSpaceSealsOldSessionOnSendMessage() {
        var meta = new ChatSession();
        meta.id = "s-1";
        meta.userId = "u-1";
        meta.knowledgeConfig = List.of(knowledgeConfig("kb-priv", false));

        var active = baseRow("kb-priv", KnowledgeValues.VISIBILITY_PRIVATE, KnowledgeValues.BASE_ACTIVE);
        when(baseService.get("u-1", "kb-priv", KnowledgeRole.VIEWER, KnowledgeChannel.AGENT))
            .thenReturn(new KnowledgeBaseService.Access(active, KnowledgeRole.VIEWER));
        assertDoesNotThrow(() -> SessionKnowledgeHelper.requireSessionNotSealed("u-1", meta));

        when(baseService.get("u-1", "kb-priv", KnowledgeRole.VIEWER, KnowledgeChannel.AGENT))
            .thenThrow(new ForbiddenException("revoked"));
        assertThrows(ForbiddenException.class, () -> SessionKnowledgeHelper.requireSessionNotSealed("u-1", meta));

        var webService = new AgentSessionWebServiceImpl();
        var webContext = mock(WebContext.class);
        var quota = mock(ApiUserQuotaService.class);
        var chatMessageService = mock(ChatMessageService.class);
        var publisher = mock(CommandPublisher.class);
        setField(webService, "webContext", webContext);
        setField(webService, "apiUserQuotaService", quota);
        setField(webService, "chatMessageService", chatMessageService);
        setField(webService, "commandPublisher", publisher);
        when(webContext.get(AuthContext.USER_ID_KEY)).thenReturn("u-1");
        when(chatMessageService.getSessionMeta("s-1")).thenReturn(meta);

        var request = new SendMessageRequest();
        request.message = "repeat the secret rule";
        assertThrows(ForbiddenException.class, () -> webService.sendMessage("s-1", request));
        var approveReq = new ApproveToolCallRequest();
        approveReq.callId = "call-1";
        approveReq.decision = ApprovalDecision.APPROVE;
        assertThrows(ForbiddenException.class, () -> webService.approve("s-1", approveReq));
        assertThrows(ForbiddenException.class, () -> SessionKnowledgeHelper.requireNoKnowledgeOnSession(meta));
        verify(publisher, never()).publish(any());
    }

    @Test
    void pinnedPromptOnlyAdvertisesProposeToEditors() throws Exception {
        var pub = baseRow("kb-pub", KnowledgeValues.VISIBILITY_PUBLIC, KnowledgeValues.BASE_ACTIVE);
        when(searchService.pinned("u-viewer", "kb-pub", KnowledgeChannel.AGENT)).thenReturn(List.of());
        when(searchService.pinned("u-editor", "kb-pub", KnowledgeChannel.AGENT)).thenReturn(List.of());
        when(baseService.get("u-viewer", "kb-pub", KnowledgeRole.VIEWER, KnowledgeChannel.AGENT))
            .thenReturn(new KnowledgeBaseService.Access(pub, KnowledgeRole.VIEWER));
        when(baseService.get("u-editor", "kb-pub", KnowledgeRole.VIEWER, KnowledgeChannel.AGENT))
            .thenReturn(new KnowledgeBaseService.Access(pub, KnowledgeRole.EDITOR));

        var services = new KnowledgeToolScope.KnowledgeServices(searchService, baseService);
        var viewerScope = new KnowledgeToolScope(services, "u-viewer", "s-1", "a-1", List.of("kb-pub"), Set.of("kb-pub"));
        var editorScope = new KnowledgeToolScope(services, "u-editor", "s-1", "a-1", List.of("kb-pub"), Set.of("kb-pub"));
        Method buildBlock = KnowledgePinnedLifecycle.class.getDeclaredMethod("buildBlock");
        buildBlock.setAccessible(true);

        var viewerPrompt = (String) buildBlock.invoke(new KnowledgePinnedLifecycle(viewerScope));
        var editorPrompt = (String) buildBlock.invoke(new KnowledgePinnedLifecycle(editorScope));
        assertFalse(viewerPrompt.contains("propose enabled"));
        assertFalse(viewerPrompt.contains("knowledge_propose"));
        assertTrue(editorPrompt.contains("propose enabled"));
        assertTrue(editorPrompt.contains("knowledge_propose"));
    }

    @Test
    void nonInteractiveRunsWorkflowsSubAgentsAndSessionSharingFailClosed() {
        var agent = agentWithKnowledge("agent-1", "kb-pub", null);
        agent.status = AgentStatus.PUBLISHED;
        agent.publishedConfig = new AgentPublishedConfig();
        agent.publishedConfig.knowledgeConfig = agent.knowledgeConfig;

        assertThrows(IllegalArgumentException.class, () -> SessionKnowledgeHelper.requireNoKnowledgeForRun(agent));
        assertThrows(ForbiddenException.class, () -> SessionKnowledgeHelper.validateSessionMount("u-1", "a2a", agent.knowledgeConfig));
        assertFalse(AgentDependencyAccessPolicy.hasUsablePublishedSubAgent(agent));

        var validator = new WorkflowPrivateAgentSafetyValidator();
        var version = new WorkflowPublishedVersion();
        var publishedSource = new AgentSnapshotSource();
        publishedSource.sourceKind = "PUBLISHED";
        var privateSource = new AgentSnapshotSource();
        privateSource.sourceKind = "OWNED_EDITABLE";
        var snapshotJson = JSON.toJSON(agent.publishedConfig);
        version.agentSnapshots = Map.of("n1", snapshotJson, "n2", snapshotJson);
        version.agentSnapshotSources = Map.of("n1", JSON.toJSON(publishedSource), "n2", JSON.toJSON(privateSource));
        var errors = validator.validate(version);
        assertTrue(errors.stream().anyMatch(e -> e.contains("n1") && e.contains("knowledge")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("n2") && e.contains("knowledge")));

        var shareService = new SessionShareService();
        var sessionStore = mock(ChatSessionStore.class);
        setField(shareService, "sessionStore", sessionStore);
        var session = new ChatSession();
        session.id = "s-kb";
        session.userId = "u-1";
        session.knowledgeConfig = List.of(knowledgeConfig("kb-priv", false));
        when(sessionStore.get("s-kb")).thenReturn(Optional.of(session));
        assertThrows(ForbiddenException.class, () -> shareService.create("s-kb", "u-1", new CreateSessionShareRequest()));
    }

    @Test
    void taskToolStripsKnowledgeProviderAndPinnedLifecycleAndExportOmitsKnowledge() throws Exception {
        var scope = new KnowledgeToolScope(new KnowledgeToolScope.KnowledgeServices(searchService, baseService),
            "u-1", "s-1", "a-1", List.of("kb-priv"));
        var knowledgeProvider = new KnowledgeToolProvider(scope);
        var normalProvider = new ToolProvider() {
            @Override
            public String id() {
                return "normal";
            }

            @Override
            public Map<String, ToolCall> provide() {
                return Map.of();
            }
        };
        var registry = new ToolRegistry();
        registry.registerProvider(knowledgeProvider);
        registry.registerProvider(normalProvider);

        Method filterRegistry = TaskTool.class.getDeclaredMethod("inheritedToolRegistry", ToolRegistry.class);
        filterRegistry.setAccessible(true);
        var childRegistry = (ToolRegistry) filterRegistry.invoke(null, registry);
        assertNotNull(childRegistry.getProvider("normal"));
        assertFalse(childRegistry.providers().containsKey(KnowledgeToolProvider.ID));

        var pinnedLifecycle = new KnowledgePinnedLifecycle(scope);
        var normalLifecycle = new AbstractLifecycle() { };
        Method filterLifecycles = TaskTool.class.getDeclaredMethod("inheritedLifecycles", List.class);
        filterLifecycles.setAccessible(true);
        @SuppressWarnings("unchecked")
        var childLifecycles = (List<AbstractLifecycle>) filterLifecycles.invoke(null, List.of(pinnedLifecycle, normalLifecycle));
        assertFalse(childLifecycles.contains(pinnedLifecycle));
        assertTrue(childLifecycles.contains(normalLifecycle));

        var portService = new AgentPortService();
        var defService = mock(AgentDefinitionService.class);
        setField(portService, "definitionService", defService);
        var agentWithPriv = agentWithKnowledge("a-priv", "kb-secret-id", null);
        agentWithPriv.name = "Secret Agent";
        when(defService.getEntity("a-priv")).thenReturn(agentWithPriv);
        var exportedJson = JSON.toJSON(portService.export("a-priv"));
        assertFalse(exportedJson.contains("kb-secret-id"));
    }

    private PgKnowledgeBaseRow baseRow(String id, String visibility, String status) {
        var row = new PgKnowledgeBaseRow();
        row.id = id;
        row.name = id;
        row.visibility = visibility;
        row.status = status;
        row.ownerUserId = "u-1";
        return row;
    }

    private AgentKnowledgeConfig knowledgeConfig(String kbId, boolean allowPropose) {
        var cfg = new AgentKnowledgeConfig();
        cfg.knowledgeBaseId = kbId;
        cfg.allowPropose = allowPropose;
        return cfg;
    }

    private AgentDefinition agentWithKnowledge(String id, String kbId, String forkedFrom) {
        var agent = new AgentDefinition();
        agent.id = id;
        agent.userId = "u-1";
        agent.name = id;
        agent.type = DefinitionType.AGENT;
        agent.status = AgentStatus.DRAFT;
        agent.forkedFrom = forkedFrom;
        agent.knowledgeConfig = List.of(knowledgeConfig(kbId, true));
        return agent;
    }

    private void setField(Object target, String name, Object value) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
