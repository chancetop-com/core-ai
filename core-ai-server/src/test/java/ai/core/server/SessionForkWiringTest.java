package ai.core.server;

import ai.core.api.server.AgentSessionWebService;
import ai.core.api.server.session.ChatSessionWebService;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentDraftGenerator;
import ai.core.server.agent.AgentNameResolutionService;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.agenthub.AgentHubService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.conversation.ConversationModule;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.file.FileRecordStore;
import ai.core.server.file.FileService;
import ai.core.server.media.BlobSessionMediaStore;
import ai.core.server.memory.experiment.AgentMemoryExperimentService;
import ai.core.server.messaging.CommandPublisher;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.SessionFeedbackStore;
import ai.core.server.session.SessionRegistry;
import ai.core.server.session.context.SessionContextPayloadStore;
import ai.core.server.session.context.SessionContextService;
import ai.core.server.session.fork.SessionForkService;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.share.SessionShareForkFileCopier;
import ai.core.server.share.SessionShareForkService;
import ai.core.server.skill.SkillSdkAssignmentPlanService;
import ai.core.server.skill.SkillService;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.trace.SpanStore;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.service.TraceAccessControl;
import ai.core.server.trace.service.TraceService;
import ai.core.server.trace.service.TraceVisibilityResolver;
import ai.core.server.user.UserStore;
import ai.core.server.web.AgentSessionWebServiceImpl;
import ai.core.server.web.ChatSessionWebServiceImpl;
import ai.core.server.web.ConversationWebServiceImpl;
import ai.core.server.web.SessionCreateHelper;
import ai.core.server.web.session.SessionIdentity;
import ai.core.server.web.sse.SessionChannelService;
import core.framework.db.Database;
import core.framework.internal.log.LogManager;
import core.framework.internal.module.ModuleContext;
import core.framework.module.Module;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

/**
 * Verifies real core-ng bean construction, eager dependency injection, and WebService DTO
 * validation across all modules touched by agent session fork.
 *
 * @author xander
 */
class SessionForkWiringTest {
    @Test
    void bindsAllSessionForkBeansAndWebServicesUnderCoreNg() {
        var module = new TestForkWiringModule();
        module.initialize();

        assertNotNull(module.bean(SessionContextService.class));
        assertNotNull(module.bean(SessionForkService.class));
        assertNotNull(module.bean(SessionShareForkFileCopier.class));
        assertNotNull(module.bean(SessionShareForkService.class));
        assertNotNull(module.bean(AgentSessionWebServiceImpl.class));
        assertNotNull(module.bean(ChatSessionWebServiceImpl.class));
        assertNotNull(module.bean(ConversationWebServiceImpl.class));
    }

    private static final class TestForkWiringModule extends Module {
        TestForkWiringModule() {
            context = new ModuleContext(new LogManager());
            context.bind(Database.class, null, mock(Database.class));
            context.bind(ObjectStorageServiceResolver.class, null, mock(ObjectStorageServiceResolver.class));
            context.bind(SessionRegistry.class, null, mock(SessionRegistry.class));
            context.bind(ChatMessageService.class, null, mock(ChatMessageService.class));
            context.bind(BlobSessionMediaStore.class, null, mock(BlobSessionMediaStore.class));
            context.bind(TurnStateRegistry.class, null, mock(TurnStateRegistry.class));
            context.bind(AgentDefinitionStore.class, null, mock(AgentDefinitionStore.class));
            context.bind(AgentDefinitionService.class, null, mock(AgentDefinitionService.class));
            context.bind(AgentDraftGenerator.class, null, mock(AgentDraftGenerator.class));
            context.bind(AgentNameResolutionService.class, null, mock(AgentNameResolutionService.class));
            context.bind(PersonalAssistantService.class, null, mock(PersonalAssistantService.class));
            context.bind(PermissionService.class, null, mock(PermissionService.class));
            context.bind(ApiUserQuotaService.class, null, mock(ApiUserQuotaService.class));
            context.bind(AgentSessionManager.class, null, mock(AgentSessionManager.class));
            context.bind(ToolRegistryService.class, null, mock(ToolRegistryService.class));
            context.bind(SkillService.class, null, mock(SkillService.class));
            context.bind(SkillSdkAssignmentPlanService.class, null, mock(SkillSdkAssignmentPlanService.class));
            context.bind(SessionChannelService.class, null, mock(SessionChannelService.class));
            context.bind(CommandPublisher.class, null, mock(CommandPublisher.class));
            context.bind(SessionOwnershipRegistry.class, null, mock(SessionOwnershipRegistry.class));
            context.bind(RpcClient.class, null, mock(RpcClient.class));
            context.bind(SessionCreateHelper.class, null, mock(SessionCreateHelper.class));
            context.bind(SandboxSnapshotService.class, null, mock(SandboxSnapshotService.class));
            context.bind(SandboxService.class, null, mock(SandboxService.class));
            context.bind(SessionFeedbackStore.class, null, mock(SessionFeedbackStore.class));
            context.bind(AgentMemoryExperimentService.class, null, mock(AgentMemoryExperimentService.class));
            context.bind(UserStore.class, null, mock(UserStore.class));
            context.bind(SessionIdentity.class, null, mock(SessionIdentity.class));
            context.bind(FileService.class, null, mock(FileService.class));
            context.bind(PublicUrlConfiguration.class, null, mock(PublicUrlConfiguration.class));
            context.bind(FileRecordStore.class, null, mock(FileRecordStore.class));
            context.bind(SessionAttachmentRefRepository.class, null, mock(SessionAttachmentRefRepository.class));
            context.bind(TraceStore.class, null, mock(TraceStore.class));
            context.bind(SpanStore.class, null, mock(SpanStore.class));
            context.bind(TraceVisibilityResolver.class, null, mock(TraceVisibilityResolver.class));
            context.bind(TraceAccessControl.class, null, mock(TraceAccessControl.class));
            context.bind(TraceService.class, null, mock(TraceService.class));
            context.bind(AgentHubService.class, null, mock(AgentHubService.class));
            context.bind(SystemSettingsService.class, null, mock(SystemSettingsService.class));
        }

        @Override
        protected void initialize() {
            load(new SessionStoreModule());
            bind(new SessionContextPayloadStore(bean(ObjectStorageServiceResolver.class)));
            bind(SessionContextService.class);
            bind(PgCommandQueue.class);
            bind(SessionForkService.class);
            load(new SessionShareModule());
            api().service(AgentSessionWebService.class, bind(AgentSessionWebServiceImpl.class));
            api().service(ChatSessionWebService.class, bind(ChatSessionWebServiceImpl.class));
            load(new ConversationModule());
        }
    }
}
