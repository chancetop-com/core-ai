package ai.core.server.web;

import ai.core.api.server.conversation.ConversationAttachmentCredentialRequest;
import ai.core.sandbox.SandboxConfig;
import ai.core.sandbox.SandboxProvider;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.ChatSession;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.session.SessionRegistry;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Xander
 */
class ConversationAttachmentCredentialTest {
    private static ConversationAttachmentCredentialRequest upload(String contentType, String category) {
        var request = new ConversationAttachmentCredentialRequest();
        request.contentType = contentType;
        request.category = category;
        return request;
    }

    private static AgentSandboxConfig sandbox(boolean enabled) {
        var config = new AgentSandboxConfig();
        config.enabled = enabled;
        return config;
    }

    private final AgentDefinition agent = new AgentDefinition();
    private final ChatSession session = new ChatSession();
    private ConversationWebServiceImpl service;

    @BeforeEach
    void setUp() {
        session.id = "session-1";
        session.agentId = "agent-1";
        var storage = mock(ObjectStorageService.class);
        when(storage.generateUploadCredential(any(), anyString())).thenAnswer(invocation -> new ObjectStorageService.UploadCredential(
                "https://upload", "https://blob", invocation.getArgument(0), invocation.getArgument(1), null));
        service = new ConversationWebServiceImpl();
        service.webContext = mock(WebContext.class);
        when(service.webContext.get(any())).thenReturn("user-1");
        service.sessionRegistry = mock(SessionRegistry.class);
        when(service.sessionRegistry.requireUserVisible("session-1", "user-1")).thenReturn(session);
        service.agentDefinitionStore = mock(AgentDefinitionStore.class);
        when(service.agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(agent));
        service.objectStorageResolver = mock(ObjectStorageServiceResolver.class);
        when(service.objectStorageResolver.resolve()).thenReturn(storage);
        when(service.objectStorageResolver.multimodalContainer()).thenReturn("static");
        when(service.objectStorageResolver.sandboxContainer()).thenReturn("sandbox");
        var config = new SandboxConfig();
        config.enabled = Boolean.TRUE;
        service.sandboxService = new SandboxService(mock(SandboxProvider.class), config);
    }

    @AfterEach
    void shutdownSandboxes() {
        service.sandboxService.shutdown();
    }

    @Test
    void anAgentWithoutASandboxRefusesAFileBeforeItIsUploaded() {
        agent.sandboxConfig = sandbox(false);

        assertThrows(BadRequestException.class, () -> service.attachmentCredential("session-1", upload("text/csv", "sandbox")));
        assertEquals("static", service.attachmentCredential("session-1", upload("image/png", "multimodal")).container);
    }

    @Test
    void theOwnerChatsWithTheDraftAndEverybodyElseWithThePublishedVersion() {
        agent.userId = "user-1";
        agent.sandboxConfig = sandbox(true);
        agent.publishedConfig = new AgentPublishedConfig();
        agent.publishedConfig.sandboxConfig = sandbox(false);
        assertEquals("sandbox", service.attachmentCredential("session-1", upload("text/csv", "sandbox")).container);

        agent.userId = "user-2";
        assertThrows(BadRequestException.class, () -> service.attachmentCredential("session-1", upload("text/csv", "sandbox")));
    }

    @Test
    void aConversationForkedWithoutItsAgentHasNoSandbox() {
        session.agentId = null;
        session.detachedNoTools = Boolean.TRUE;

        assertThrows(BadRequestException.class, () -> service.attachmentCredential("session-1", upload("text/csv", "sandbox")));
    }

    @Test
    void anAgentWithASandboxTakesAnyFile() {
        assertEquals("sandbox", service.attachmentCredential("session-1", upload("text/csv", "sandbox")).container);
    }
}
