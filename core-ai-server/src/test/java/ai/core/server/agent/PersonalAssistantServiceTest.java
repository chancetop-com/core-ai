package ai.core.server.agent;

import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.ResourcePermission;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.User;
import ai.core.server.skill.SkillService;
import ai.core.server.user.UserStore;
import core.framework.db.UncheckedSQLException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PersonalAssistantServiceTest {
    private AgentDefinitionStore agentDefinitionStore;
    private UserStore userStore;

    @Test
    void onlyTheSharedTemplateIsExcludedFromMemoryExtraction() {
        assertTrue(PersonalAssistantService.isForkableTemplate(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID));
        assertFalse(PersonalAssistantService.isForkableTemplate("assistant:user-1"));
        assertFalse(PersonalAssistantService.isForkableTemplate("assistant"));
        assertFalse(PersonalAssistantService.isForkableTemplate(null));
    }

    @Test
    void personalAssistantIsRecognizedByItsForkOrigin() {
        var definition = definition("assistant:user-1");
        definition.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;

        assertTrue(PersonalAssistantService.isPersonalAssistant(definition));
        assertFalse(PersonalAssistantService.isPersonalAssistant(new AgentDefinition()));
        assertFalse(PersonalAssistantService.isPersonalAssistant(null));
    }

    @Test
    void resolvePassesThroughIdsThatAreNotTemplates() {
        var service = service();

        assertEquals("agent-1", service.resolve("agent-1", "user-1"));
        assertEquals("assistant:user-1", service.resolve("assistant:user-1", "user-1"));
        assertNull(service.resolve(null, "user-1"));
        verify(userStore, never()).get(any());
    }

    @Test
    void resolveKeepsTemplateForCallersThatCannotOwnAnAgent() {
        var service = service();
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID))
                .thenReturn(Optional.of(template()));
        when(userStore.get("system")).thenReturn(Optional.empty());
        when(userStore.get("api-1")).thenReturn(Optional.of(user("api-1", "api")));
        when(userStore.get("ghost")).thenReturn(Optional.empty());

        assertEquals(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "system"));
        assertEquals(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "api-1"));
        assertEquals(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "ghost"));
        assertEquals(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, null));
        verify(agentDefinitionStore, never()).insert(any());
    }

    @Test
    void resolveKeepsTemplateWhenTheTemplateRecordIsGone() {
        var service = service();
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));

        assertEquals(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1"));
        verify(agentDefinitionStore, never()).insert(any());
    }

    @Test
    void resolveForksOnceAndReusesTheCopyOnLaterCalls() {
        var service = service();
        var template = template();
        template.publishedConfig = published("template prompt");
        template.publishedConfig.datasetConfig = null;
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template));
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));

        var first = service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");
        var fork = capturedFork();
        when(agentDefinitionStore.get("assistant:user-1")).thenReturn(Optional.of(fork));
        var second = service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        assertEquals("assistant:user-1", first);
        assertEquals(first, second);
        assertEquals("user-1", fork.userId);
        assertEquals("Alice's Assistant", fork.name);
        assertEquals("alice's assistant", fork.nameKey);
        assertEquals(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, fork.forkedFrom);
        assertEquals(AgentStatus.PUBLISHED, fork.status);
        assertEquals(DefinitionType.AGENT, fork.type);
        assertNull(fork.systemDefault);
        assertEquals(Boolean.TRUE, fork.enableMemory);
        assertEquals(Boolean.TRUE, fork.publishedConfig.enableMemory);
        assertNull(fork.systemPromptId);
        assertNull(fork.datasetConfig);
        assertNull(fork.publishedConfig.systemPromptId);
        assertEquals("template prompt", fork.systemPrompt);
    }

    @Test
    void forkEnablesPersistentWorkspaceWhenTheTemplateDoesNotDecide() {
        var service = service();
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template()));
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        var fork = capturedFork();
        assertEquals(Boolean.TRUE, fork.sandboxConfig.workspaceEnabled);
        assertEquals(Boolean.TRUE, fork.publishedConfig.sandboxConfig.workspaceEnabled);
    }

    @Test
    void forkKeepsTheTemplateWorkspaceOptOut() {
        var service = service();
        var template = template();
        template.sandboxConfig = new ai.core.server.domain.AgentSandboxConfig();
        template.sandboxConfig.workspaceEnabled = Boolean.FALSE;
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template));
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        var fork = capturedFork();
        assertEquals(Boolean.FALSE, fork.sandboxConfig.workspaceEnabled);
        assertEquals(Boolean.FALSE, fork.publishedConfig.sandboxConfig.workspaceEnabled);
    }

    @Test
    void resolveFallsBackToEmailLocalPartWhenDisplayNameIsMissing() {
        var service = service();
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template()));
        when(userStore.get("user-1")).thenReturn(Optional.of(user("user-1", "internal")));

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        assertEquals("alice's Assistant", capturedFork().name);
    }

    @Test
    void resolveRetriesWithSuffixWhenTheNameIsAlreadyTaken() {
        var service = service();
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template()));
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));
        var existing = new AgentDefinition();
        existing.id = "agent-1";
        existing.userId = "other-user";
        existing.name = "Alice's Assistant";
        existing.status = AgentStatus.DRAFT;
        when(agentDefinitionStore.findNameConflicts(eq("alice's assistant"), isNull(), eq(false), eq("user-1")))
                .thenReturn(List.of(existing))
                .thenReturn(List.of());

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        assertEquals("Alice's Assistant 2", capturedFork().name);
    }

    @Test
    void forkGrantsAgentPermissionOnlyToWhitelistedUsers() {
        var service = service();
        var restricted = platformUser("user-1");
        restricted.permissions = new ArrayList<>(List.of(permission("skill", "skill-1")));
        when(userStore.get("user-1")).thenReturn(Optional.of(restricted));
        when(userStore.update(eq("user-1"), any())).thenAnswer(invocation -> {
            Consumer<User> mutator = invocation.getArgument(1);
            mutator.accept(restricted);
            return Boolean.TRUE;
        });
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template()));

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        verify(userStore, atLeastOnce()).update(eq("user-1"), any());
        assertTrue(restricted.permissions.stream()
                .anyMatch(p -> "agent".equals(p.resourceType) && "assistant:user-1".equals(p.resourceId)));
    }

    @Test
    void forkPinsTheCopyIntoTheCallersFavorites() {
        var service = service();
        var user = platformUser("user-1");
        when(userStore.get("user-1")).thenReturn(Optional.of(user));
        when(userStore.update(eq("user-1"), any())).thenAnswer(invocation -> {
            Consumer<User> mutator = invocation.getArgument(1);
            mutator.accept(user);
            return Boolean.TRUE;
        });
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template()));

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        verify(userStore).update(eq("user-1"), any());
        assertTrue(user.favoriteAgentIds != null && user.favoriteAgentIds.contains("assistant:user-1"));
    }

    @Test
    void forkKeepsUnrestrictedUsersPermissionless() {
        var service = service();
        var user = platformUser("user-1");
        when(userStore.get("user-1")).thenReturn(Optional.of(user));
        when(userStore.update(eq("user-1"), any())).thenAnswer(invocation -> {
            Consumer<User> mutator = invocation.getArgument(1);
            mutator.accept(user);
            return Boolean.TRUE;
        });
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template()));

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        verify(userStore).update(eq("user-1"), any());
        assertNull(user.permissions);
    }

    @Test
    void concurrentForkReturnsTheWinnersCopy() {
        var service = service();
        var template = template();
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template));
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));
        var winner = new AgentDefinition();
        winner.id = "assistant:user-1";
        doThrow(duplicateKey()).when(agentDefinitionStore).insert(any());
        when(agentDefinitionStore.get("assistant:user-1")).thenReturn(Optional.of(winner));

        assertEquals("assistant:user-1", service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1"));
        verify(userStore, never()).update(any(), any());
    }

    @Test
    void forkDropsUnreachableDependencies() {
        var service = service();
        var skills = mock(SkillService.class);
        service.skillService = skills;
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));
        var template = template();
        template.skillIds = List.of("kept-skill", "missing-skill");
        template.subAgentIds = List.of("missing-sub-agent");
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template));
        when(skills.get("kept-skill")).thenReturn(mock(SkillDefinition.class));
        when(skills.get("missing-skill")).thenThrow(new RuntimeException("skill not found"));

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        var fork = capturedFork();
        assertEquals(List.of("kept-skill"), fork.skillIds);
        assertNull(fork.subAgentIds);
        assertNull(fork.subAgentDispatchIds);
    }

    @Test
    void forkPropagatesUsableSubAgentDispatchIds() {
        var service = service();
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));
        var sub = new AgentDefinition();
        sub.id = "kept-sub";
        sub.name = "worker";
        sub.type = DefinitionType.AGENT;
        sub.status = AgentStatus.PUBLISHED;
        sub.publishedConfig = new AgentPublishedConfig();
        sub.publishedConfig.systemPrompt = "hi";
        AgentDependencyAccessPolicy.markPublishedSkillsValidated(sub.publishedConfig);
        when(agentDefinitionStore.get("kept-sub")).thenReturn(Optional.of(sub));

        var template = template();
        template.subAgentIds = List.of("kept-sub", "missing-sub");
        template.subAgentDispatchIds = List.of("kept-sub", "missing-sub");
        when(agentDefinitionStore.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template));

        service.resolve(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, "user-1");

        var fork = capturedFork();
        assertEquals(List.of("kept-sub"), fork.subAgentIds);
        assertEquals(List.of("kept-sub"), fork.subAgentDispatchIds);
        assertEquals(List.of("kept-sub"), fork.publishedConfig.subAgentDispatchIds);
    }

    @Test
    void findOrForkOnlyForksTheSharedTemplate() {
        var service = service();
        when(userStore.get("user-1")).thenReturn(Optional.of(platformUser("user-1")));

        assertNull(service.findOrFork(null, "user-1"));
        assertNull(service.findOrFork(definition("agent-1"), "user-1"));
        verify(agentDefinitionStore, never()).insert(any());
    }

    @Test
    void findPersonalAssistantSkipsForking() {
        var service = service();
        var existing = new AgentDefinition();
        existing.id = "assistant:user-1";
        when(agentDefinitionStore.get("assistant:user-1")).thenReturn(Optional.of(existing));

        assertSame(existing, service.findPersonalAssistant("user-1"));
        assertSame(existing, service.findOrFork(template(), "user-1"));
        assertNull(service.findPersonalAssistant(null));
        assertNull(service.findPersonalAssistant(" "));
        verify(agentDefinitionStore, never()).insert(any());
    }

    private AgentDefinition capturedFork() {
        var captor = ArgumentCaptor.forClass(AgentDefinition.class);
        verify(agentDefinitionStore).insert(captor.capture());
        return captor.getValue();
    }

    private PersonalAssistantService service() {
        var service = new PersonalAssistantService();
        agentDefinitionStore = mock(AgentDefinitionStore.class);
        userStore = mock(UserStore.class);
        service.agentDefinitionStore = agentDefinitionStore;
        service.userStore = userStore;
        service.skillService = mock(SkillService.class);
        service.qualityGate = new TestQualityGate(mock(ai.core.server.systemprompt.SystemPromptService.class));
        return service;
    }

    private AgentDefinition template() {
        var template = definition(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID);
        template.userId = "system";
        template.name = "Assistant";
        template.systemDefault = Boolean.TRUE;
        template.status = AgentStatus.PUBLISHED;
        template.enableMemory = Boolean.FALSE;
        template.systemPrompt = "template prompt";
        return template;
    }

    private AgentDefinition definition(String id) {
        var definition = new AgentDefinition();
        definition.id = id;
        definition.type = DefinitionType.AGENT;
        definition.status = AgentStatus.PUBLISHED;
        return definition;
    }

    private AgentPublishedConfig published(String systemPrompt) {
        var config = new AgentPublishedConfig();
        config.systemPrompt = systemPrompt;
        config.skillIds = new ArrayList<>(List.of());
        config.subAgentIds = new ArrayList<>(List.of());
        return config;
    }

    private User platformUser(String id) {
        var user = user(id, "internal");
        user.name = "Alice";
        return user;
    }

    private User user(String id, String userType) {
        var user = new User();
        user.id = id;
        user.email = "alice@example.com";
        user.userType = userType;
        return user;
    }

    private ResourcePermission permission(String resourceType, String resourceId) {
        var permission = new ResourcePermission();
        permission.resourceType = resourceType;
        permission.resourceId = resourceId;
        return permission;
    }

    private UncheckedSQLException duplicateKey() {
        return new UncheckedSQLException(new SQLException("duplicate key", "23505"));
    }
}
