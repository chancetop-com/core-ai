package ai.core.server.agent;

import ai.core.api.server.agent.AgentDefinitionView;
import ai.core.api.server.agent.AgentHealthView;
import ai.core.api.server.agent.CreateAgentRequest;
import ai.core.api.server.agent.ListAgentsRequest;
import ai.core.api.server.agent.UpdateAgentRequest;
import ai.core.server.agenthealth.AgentHealthService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentKnowledgeConfig;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolSourceType;
import ai.core.server.domain.User;
import ai.core.server.skill.SkillService;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.user.UserStore;
import ai.core.skill.SkillMetadata;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class AgentDefinitionServiceTest {
    private UserStore userStore;

    @Test
    void createRejectsUnknownSkillBeforeInsert() {
        assertCreateSkillUnavailable("unknown-skill");
    }

    @Test
    void createNormalizesAndPersistsDisplayName() {
        var store = agentStore();
        var service = service(store);
        var request = new CreateAgentRequest();
        request.name = "biz-bot";
        request.description = "does things";
        request.displayName = "  智能顾问  ";

        var view = service.create(request, "owner");

        assertEquals("biz-bot", view.name);
        assertEquals("智能顾问", view.displayName);
        var captor = ArgumentCaptor.forClass(AgentDefinition.class);
        verify(store).insert(captor.capture());
        assertEquals("智能顾问", captor.getValue().displayName);
        assertEquals("biz-bot", captor.getValue().nameKey);
    }

    @Test
    void createRejectsGloballyReservedNameWithGenericConflict() {
        var store = agentStore();
        var service = service(store);
        var existing = definition("other-id", "other-user", DefinitionType.AGENT, AgentStatus.DRAFT);
        existing.name = "biz-bot";
        when(store.findNameConflicts(eq("biz-bot"), isNull(), eq(true), isNull())).thenReturn(List.of(existing));
        var request = new CreateAgentRequest();
        request.name = "biz-bot";

        var error = assertThrows(core.framework.web.exception.ConflictException.class,
            () -> service.create(request, "owner"));

        assertEquals("AGENT_NAME_CONFLICT", error.errorCode());
        assertEquals("agent name is already in use: biz-bot", error.getMessage());
        verify(store, never()).insert(any());
    }

    @Test
    void createRejectsBlankNameAndInvalidDisplayName() {
        var service = service(agentStore());
        var blank = new CreateAgentRequest();
        blank.name = "   ";
        var nameError = assertThrows(BadRequestException.class, () -> service.create(blank, "owner"));
        assertEquals("INVALID_AGENT_NAME", nameError.errorCode());

        var invalid = new CreateAgentRequest();
        invalid.name = "biz-bot";
        invalid.displayName = "bad\nname";
        var displayError = assertThrows(BadRequestException.class, () -> service.create(invalid, "owner"));
        assertEquals("INVALID_DISPLAY_NAME", displayError.errorCode());
    }

    @Test
    void updateDraftDisplayNameLeavesPublishedSnapshotVisibleInCatalogFields() {
        var store = agentStore();
        var entity = definition("agent-1", "owner", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        entity.name = "bot";
        entity.description = "desc";
        entity.systemPrompt = "prompt";
        entity.displayName = "Old Title";
        entity.publishedName = "bot";
        entity.publishedDescription = "desc";
        entity.publishedDisplayName = "Old Title";
        entity.publishedConfig = AgentExecutableConfigFactory.fromEditableDefinition(entity);
        entity.definitionRevision = 2;
        var receipt = new ai.core.server.domain.AgentQualityReceipt();
        receipt.definitionRevision = 1;
        entity.qualityReceipt = receipt;
        when(store.get(entity.id)).thenReturn(Optional.of(entity));
        var request = new UpdateAgentRequest();
        request.displayName = "  New Title  ";

        var view = service(store).update(entity.id, request, "owner");

        assertEquals("New Title", view.displayName);
        assertEquals("Old Title", view.publishedDisplayName);
        assertTrue(view.hasUnpublishedChanges);
        assertTrue(view.unpublishedFields.contains("displayName"));
        assertEquals("New Title", entity.displayName);
    }

    @Test
    void updateClearsDisplayNameWithBlankString() {
        var store = agentStore();
        var entity = definition("agent-1", "owner", DefinitionType.AGENT, AgentStatus.DRAFT);
        entity.displayName = "Old Title";
        when(store.get(entity.id)).thenReturn(Optional.of(entity));
        var request = new UpdateAgentRequest();
        request.displayName = "   ";

        var view = service(store).update(entity.id, request, "owner");

        assertNull(entity.displayName);
        assertNull(view.displayName);
    }

    @Test
    void updateRenameChecksGlobalNamespaceButSameKeyDoesNot() {
        var store = agentStore();
        var entity = definition("agent-1", "owner", DefinitionType.AGENT, AgentStatus.DRAFT);
        entity.name = "biz-bot";
        when(store.get(entity.id)).thenReturn(Optional.of(entity));
        var service = service(store);

        var sameKey = new UpdateAgentRequest();
        sameKey.name = " BIZ-BOT ";
        service.update(entity.id, sameKey, "owner");
        verify(store, never()).findNameConflicts(any(), any(), anyBoolean(), any());

        var taken = definition("other-id", "other", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        taken.name = "taken-bot";
        when(store.findNameConflicts(eq("taken-bot"), eq("agent-1"), eq(true), isNull()))
            .thenReturn(List.of(taken));
        var rename = new UpdateAgentRequest();
        rename.name = "taken-bot";

        var error = assertThrows(core.framework.web.exception.ConflictException.class,
            () -> service.update(entity.id, rename, "owner"));
        assertEquals("AGENT_NAME_CONFLICT", error.errorCode());
        assertNotEquals("taken-bot", AgentNameKey.normalize(entity.name));
    }

    @Test
    void publishRejectsNameReservedByAnotherRow() {
        var store = agentStore();
        var entity = definition("agent-1", "publisher", DefinitionType.AGENT, AgentStatus.DRAFT);
        when(store.get(entity.id)).thenReturn(Optional.of(entity));
        var existing = definition("other-id", "other", DefinitionType.AGENT, AgentStatus.DRAFT);
        existing.name = "agent-1";
        when(store.findNameConflicts(eq("agent-1"), eq("agent-1"), eq(true), isNull()))
            .thenReturn(List.of(existing));

        var error = assertThrows(core.framework.web.exception.ConflictException.class,
            () -> service(store).publish(entity.id, "publisher"));
        assertEquals("AGENT_NAME_CONFLICT", error.errorCode());
        verify(store, never()).replaceIfRevision(any(), anyInt());
    }

    @Test
    void updateRejectsUnknownSkillBeforeChangingDefinition() {
        assertUpdateSkillUnavailable("unknown-skill");
    }

    @Test
    void publishRejectsUnknownSkillBeforeFreezingDefinition() {
        assertPublishSkillUnavailable("unknown-skill");
    }

    @Test
    void publishAcceptsCallerOwnedSkillAndFreezesExactIds() {
        var store = agentStore();
        var agent = definition("agent-under-publish", "publisher", DefinitionType.AGENT, AgentStatus.DRAFT);
        agent.skillIds = List.of("owner-skill");
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        var service = service(store);
        when(service.skillService.resolveAccessibleSkills(List.of("owner-skill"), "publisher"))
                .thenReturn(List.of(SkillMetadata.builder(
                        "owner-skill", "Owner skill", "owner/owner-skill").build()));

        service.publish(agent.id, "publisher");

        assertEquals(List.of("owner-skill"), agent.publishedConfig.skillIds);
        assertEquals(1, agent.publishedConfig.skillValidationVersion);
        verify(store).replaceIfRevision(agent, 0);
    }

    @Test
    void rejectsLegacyPublishedLlmCallWithUnvalidatedSkills() {
        var store = agentStore();
        var target = definition("legacy-llm", "other-user", DefinitionType.LLM_CALL, AgentStatus.PUBLISHED);
        target.publishedConfig = config("legacy published prompt");
        target.publishedConfig.skillIds = List.of("historical-skill");
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertRuntimeDependencyUnavailable(service(store), target.id, "caller-1", "historical-skill");
    }

    @Test
    void resolvesValidatedPublishedLlmCallSkillsWithoutViewerReauthorization() {
        var store = agentStore();
        var target = definition("shared-llm", "other-user", DefinitionType.LLM_CALL, AgentStatus.PUBLISHED);
        target.publishedConfig = config("published prompt");
        target.publishedConfig.skillIds = List.of("frozen-skill");
        target.publishedConfig.skillValidationVersion = 1;
        when(store.get(target.id)).thenReturn(Optional.of(target));
        var service = service(store);

        AgentDefinition executable = service.resolveLlmCallToolDefinition(target.id, "viewer");

        assertEquals(List.of("frozen-skill"), executable.publishedConfig.skillIds);
        verifyNoMoreInteractions(service.skillService);
    }

    @Test
    void toViewIgnoresInvalidSkillIds() {
        var service = new AgentDefinitionService();
        service.skillService = mock(SkillService.class);

        when(service.skillService.batchResolve(Set.of("skill-1"))).thenReturn(Map.of("skill-1", "Skill One"));

        var entity = new AgentDefinition();
        entity.id = "agent-1";
        entity.name = "Agent One";
        entity.type = DefinitionType.AGENT;
        entity.status = AgentStatus.DRAFT;
        entity.skillIds = Arrays.asList(null, "", " ", "skill-1", "skill-1");
        entity.createdAt = ZonedDateTime.now();
        entity.updatedAt = entity.createdAt;

        var view = service.toView(entity);

        assertEquals(List.of("skill-1"), view.skillIds);
        assertEquals(1, view.skills.size());
        assertEquals("skill-1", view.skills.get(0).id);
        assertEquals("Skill One", view.skills.get(0).name);
        verify(service.skillService).batchResolve(Set.of("skill-1"));
        verifyNoMoreInteractions(service.skillService);
    }

    @Test
    void toViewMapsEnableMemory() {
        var service = new AgentDefinitionService();
        service.skillService = mock(SkillService.class);

        var entity = new AgentDefinition();
        entity.id = "agent-1";
        entity.name = "Agent One";
        entity.type = DefinitionType.AGENT;
        entity.status = AgentStatus.DRAFT;
        entity.enableMemory = Boolean.FALSE;
        entity.createdAt = ZonedDateTime.now();
        entity.updatedAt = entity.createdAt;

        var view = service.toView(entity);

        assertEquals(Boolean.FALSE, view.enableMemory);
    }

    @Test
    void prioritizeAssistantMovesPersonalCopyToFirst() {
        var recent = agent("recent-agent");
        var assistant = agent("assistant:user-1");
        var old = agent("old-agent");
        var agents = new ArrayList<>(List.of(recent, assistant, old));

        AgentListHelper.prioritizeAssistant(agents, assistant.id);

        assertSame(assistant, agents.get(0));
        assertEquals(List.of(assistant, recent, old), agents);
    }

    @Test
    void prioritizeAssistantKeepsOrderWithoutAssistant() {
        var recent = agent("recent-agent");
        var old = agent("old-agent");
        var agents = new ArrayList<>(List.of(recent, old));

        AgentListHelper.prioritizeAssistant(agents, "assistant:user-1");

        assertEquals(List.of(recent, old), agents);
    }

    @Test
    void listWithQueryMatchesNameAndDescriptionCaseInsensitively() {
        var store = agentStore();
        var nameMatch = definition("hr-agent", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        nameMatch.name = "HR Policy Agent";
        var descriptionMatch = definition("onboarding-agent", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        descriptionMatch.name = "Onboarding";
        descriptionMatch.description = "handles HR onboarding";
        var noMatch = definition("sales-agent", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        noMatch.name = "Sales Bot";
        when(store.find(any(AgentDefinitionQuery.class))).thenReturn(List.of(nameMatch, descriptionMatch, noMatch));
        var service = service(store);
        when(userStore.listByIds(any())).thenReturn(List.of());

        var request = new ListAgentsRequest();
        request.query = "hr";
        var response = service.list("user-1", request);

        assertEquals(2, response.total);
        assertEquals(List.of("HR Policy Agent", "Onboarding"), response.agents.stream().map(a -> a.name).toList());
    }

    @Test
    void listWithQueryPaginatesFilteredMatches() {
        var store = agentStore();
        var agents = new ArrayList<AgentDefinition>();
        for (int i = 1; i <= 5; i++) {
            var entity = definition("agent-" + i, "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
            entity.name = "HR Agent " + entity.id;
            agents.add(entity);
        }
        when(store.find(any(AgentDefinitionQuery.class))).thenReturn(agents);
        var service = service(store);
        when(userStore.listByIds(any())).thenReturn(List.of());

        var request = new ListAgentsRequest();
        request.query = "hr";
        request.page = 2;
        request.limit = 2;
        var response = service.list("user-1", request);

        assertEquals(5, response.total);
        assertEquals(2, response.agents.size());
        assertEquals(List.of("HR Agent agent-3", "HR Agent agent-4"), response.agents.stream().map(a -> a.name).toList());
        assertEquals(2, response.page);
        assertEquals(2, response.limit);
    }

    @Test
    void listPrioritizesTheCallersPersonalAssistantCopy() {
        var store = agentStore();
        var recent = definition("recent-agent", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        recent.name = "Recent Agent";
        recent.updatedAt = ZonedDateTime.parse("2026-08-06T10:00:00Z");
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.name = "Alice's Assistant";
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        assistant.updatedAt = ZonedDateTime.parse("2026-08-01T10:00:00Z");
        when(store.find(any(AgentDefinitionQuery.class))).thenReturn(new ArrayList<>(List.of(recent, assistant)));
        when(store.count(any(AgentDefinitionQuery.class))).thenReturn(2L);
        when(store.findOne(any(AgentDefinitionQuery.class))).thenReturn(Optional.of(assistant));
        var service = service(store);
        when(service.personalAssistantService.findOrFork(any(), eq("user-1"))).thenReturn(assistant);

        var response = service.list("user-1", new ListAgentsRequest());

        assertEquals(List.of("assistant:user-1", "recent-agent"), response.agents.stream().map(a -> a.id).toList());
        assertEquals("assistant:user-1", response.agents.get(0).id);
        assertEquals(2, response.total);
    }

    @Test
    void sharedListingDoesNotForkOrPinTheCallersPersonalAssistant() {
        var store = agentStore();
        var shared = definition("shared-agent", "user-2", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        when(store.find(any(AgentDefinitionQuery.class))).thenReturn(new ArrayList<>(List.of(shared)));
        when(store.count(any(AgentDefinitionQuery.class))).thenReturn(1L);
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.findOne(any(AgentDefinitionQuery.class))).thenReturn(Optional.of(assistant));
        var service = service(store);
        when(service.personalAssistantService.findOrFork(any(), eq("user-1"))).thenReturn(assistant);
        var request = new ListAgentsRequest();
        request.myAgents = "false";
        request.page = 1;
        request.limit = 10;

        var response = service.list("user-1", request);

        assertEquals(List.of("shared-agent"), response.agents.stream().map(a -> a.id).toList(),
            "the shared tab lists other users' agents only, never the caller's own personal assistant");
        assertEquals(1, response.total);
        verify(service.personalAssistantService, never()).findOrFork(any(), any());
    }

    @Test
    void listWithUnpaginatedRequestAcceptsReadOnlyStoreResults() {
        var service = new AgentDefinitionService();
        service.agentDefinitionStore = mock(AgentDefinitionStore.class);
        service.userStore = mock(UserStore.class);
        service.skillService = mock(SkillService.class);
        service.systemPromptService = mock(SystemPromptService.class);
        service.personalAssistantService = mock(PersonalAssistantService.class);
        var recent = definition("recent-agent", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(service.agentDefinitionStore.find(any(AgentDefinitionQuery.class))).thenReturn(List.of(recent, assistant));
        when(service.agentDefinitionStore.count(any(AgentDefinitionQuery.class))).thenReturn(2L);
        when(service.userStore.get("user-1")).thenReturn(Optional.empty());
        when(service.userStore.listByIds(any())).thenReturn(List.of());
        when(service.personalAssistantService.findOrFork(any(), eq("user-1"))).thenReturn(assistant);

        var response = service.list("user-1", new ListAgentsRequest());

        assertEquals(List.of("assistant:user-1", "recent-agent"), response.agents.stream().map(a -> a.id).toList());
    }

    @Test
    void listLooksUpTheAssistantTemplateWithAFilterThatCanMatchIt() {
        var store = agentStore();
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.find(any(AgentDefinitionQuery.class))).thenReturn(new ArrayList<>(List.of(assistant)));
        when(store.count(any(AgentDefinitionQuery.class))).thenReturn(1L);
        var service = service(store);
        when(service.personalAssistantService.findOrFork(any(), eq("user-1"))).thenReturn(assistant);
        var request = new ListAgentsRequest();
        request.myAgents = "true";

        service.list("user-1", request);

        var queries = ArgumentCaptor.forClass(AgentDefinitionQuery.class);
        verify(store, atLeastOnce()).findOne(queries.capture());
        var lookupQuery = queries.getAllValues().stream()
            .filter(query -> query.ids != null && query.ids.contains(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID))
            .findFirst().orElseThrow();
        assertTrue(lookupQuery.excludeIds == null || !lookupQuery.excludeIds.contains(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID),
            "the chat selector hides the shared template, so the fork lookup must not re-apply that exclusion");
    }

    @Test
    void deleteRejectsPersonalAssistantForItsOwner() {
        var store = agentStore();
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.get(assistant.id)).thenReturn(Optional.of(assistant));
        var service = service(store);

        var error = assertThrows(ForbiddenException.class, () -> service.delete(assistant.id, "user-1"));

        assertEquals("personal assistant cannot be deleted", error.getMessage());
        verify(store, never()).delete(assistant.id);
    }

    @Test
    void deleteAllowsPersonalAssistantForAdmin() {
        var store = agentStore();
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.get(assistant.id)).thenReturn(Optional.of(assistant));
        var service = service(store);
        var admin = new User();
        admin.id = "admin-1";
        admin.role = "admin";
        when(userStore.get("admin-1")).thenReturn(Optional.of(admin));

        service.delete(assistant.id, "admin-1");

        verify(store).delete(assistant.id);
    }

    @Test
    void updateRejectsPersonalAssistantForNonOwner() {
        var store = agentStore();
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.get(assistant.id)).thenReturn(Optional.of(assistant));
        var request = new UpdateAgentRequest();
        request.systemPrompt = "hijacked";

        var error = assertThrows(ForbiddenException.class,
                () -> service(store).update(assistant.id, request, "user-2"));

        assertEquals("personal assistant can only be changed by its owner or an admin", error.getMessage());
        assertNull(assistant.systemPrompt);
        verify(store, never()).replaceIfRevision(any(), anyInt());
    }

    @Test
    void updateAllowsPersonalAssistantForItsOwner() {
        var store = agentStore();
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.get(assistant.id)).thenReturn(Optional.of(assistant));
        var request = new UpdateAgentRequest();
        request.description = "my own assistant";

        service(store).update(assistant.id, request, "user-1");

        assertEquals("my own assistant", assistant.description);
        verify(store).replaceIfRevision(assistant, 0);
    }

    @Test
    void updateAllowsPersonalAssistantForAdmin() {
        var store = agentStore();
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.get(assistant.id)).thenReturn(Optional.of(assistant));
        var service = service(store);
        var admin = new User();
        admin.id = "admin-1";
        admin.role = "admin";
        when(userStore.get("admin-1")).thenReturn(Optional.of(admin));
        var request = new UpdateAgentRequest();
        request.description = "support fix";

        service.update(assistant.id, request, "admin-1");

        assertEquals("support fix", assistant.description);
        verify(store).replaceIfRevision(assistant, 0);
    }

    @Test
    void publishRejectsPersonalAssistantForNonOwner() {
        var store = agentStore();
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.DRAFT);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.get(assistant.id)).thenReturn(Optional.of(assistant));

        var error = assertThrows(ForbiddenException.class,
                () -> service(store).publish(assistant.id, "user-2"));

        assertEquals("personal assistant can only be changed by its owner or an admin", error.getMessage());
        assertEquals(AgentStatus.DRAFT, assistant.status);
        assertNull(assistant.publishedConfig);
        verify(store, never()).replaceIfRevision(any(), anyInt());
    }

    @Test
    void publishAllowsPersonalAssistantForItsOwner() {
        var store = agentStore();
        var assistant = definition("assistant:user-1", "user-1", DefinitionType.AGENT, AgentStatus.DRAFT);
        assistant.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        when(store.get(assistant.id)).thenReturn(Optional.of(assistant));

        service(store).publish(assistant.id, "user-1");

        assertEquals(AgentStatus.PUBLISHED, assistant.status);
        verify(store).replaceIfRevision(assistant, 0);
    }

    @Test
    void deleteRejectsOrdinaryAgentForNonOwner() {
        var store = agentStore();
        var agent = definition("team-agent", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        when(store.get(agent.id)).thenReturn(Optional.of(agent));

        var error = assertThrows(ForbiddenException.class, () -> service(store).delete(agent.id, "user-2"));

        assertEquals("only the owner or an admin can delete this agent", error.getMessage());
        verify(store, never()).delete(agent.id);
    }

    @Test
    void deleteAllowsOrdinaryAgentForItsOwner() {
        var store = agentStore();
        var agent = definition("my-agent", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        when(store.get(agent.id)).thenReturn(Optional.of(agent));

        service(store).delete(agent.id, "user-1");

        verify(store).delete(agent.id);
    }

    @Test
    void favoriteAddsAgentIdToUser() {
        var store = agentStore();
        var agent = definition("agent-1", "owner", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        var service = service(store);
        var user = new User();
        user.id = "user-1";
        when(userStore.update(eq("user-1"), any())).thenAnswer(invocation -> {
            Consumer<User> mutator = invocation.getArgument(1);
            mutator.accept(user);
            return Boolean.TRUE;
        });

        service.favorite(agent.id, "user-1");

        verify(userStore).update(eq("user-1"), any());
        assertEquals(List.of("agent-1"), user.favoriteAgentIds);
    }

    @Test
    void favoriteRejectsMissingAgent() {
        var store = agentStore();
        when(store.get("missing")).thenReturn(Optional.empty());
        var service = service(store);

        assertThrows(RuntimeException.class, () -> service.favorite("missing", "user-1"));

        verifyNoMoreInteractions(userStore);
    }

    @Test
    void unfavoriteRemovesAgentIdFromUser() {
        var service = service(agentStore());
        var user = new User();
        user.id = "user-1";
        user.favoriteAgentIds = new ArrayList<>(List.of("agent-1"));
        when(userStore.update(eq("user-1"), any())).thenAnswer(invocation -> {
            Consumer<User> mutator = invocation.getArgument(1);
            mutator.accept(user);
            return Boolean.TRUE;
        });

        service.unfavorite("agent-1", "user-1");

        verify(userStore).update(eq("user-1"), any());
        assertTrue(user.favoriteAgentIds.isEmpty());
    }

    @Test
    void favoritesReturnsFavoritedAgentsNewestFirstWithFlag() {
        var store = agentStore();
        var first = definition("agent-first", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        var second = definition("agent-second", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        when(store.find(any(AgentDefinitionQuery.class))).thenReturn(List.of(first, second));
        var service = service(store);
        var user = new User();
        user.id = "user-1";
        user.favoriteAgentIds = List.of("agent-first", "agent-second");
        when(userStore.get("user-1")).thenReturn(Optional.of(user));

        var response = service.favorites("user-1");

        assertEquals(2, response.total);
        assertEquals(List.of("agent-second", "agent-first"), response.agents.stream().map(a -> a.id).toList());
        assertTrue(response.agents.stream().allMatch(a -> Boolean.TRUE.equals(a.favorite)));
    }

    @Test
    void favoritesLookupExcludesOtherUsersPersonalAssistantForks() {
        var store = agentStore();
        when(store.find(any(AgentDefinitionQuery.class))).thenReturn(List.of());
        var service = service(store);
        var user = new User();
        user.id = "user-1";
        user.favoriteAgentIds = List.of("assistant:user-1", "assistant:user-2");
        when(userStore.get("user-1")).thenReturn(Optional.of(user));

        service.favorites("user-1");

        var queries = ArgumentCaptor.forClass(AgentDefinitionQuery.class);
        verify(store).find(queries.capture());
        assertEquals(List.of("assistant:user-1", "assistant:user-2"), queries.getValue().ids);
        assertEquals("user-1", queries.getValue().forkVisibilityUserId);
    }

    @Test
    void favoritesReturnsEmptyWhenUserHasNone() {
        var service = service(agentStore());
        var user = new User();
        user.id = "user-1";
        when(userStore.get("user-1")).thenReturn(Optional.of(user));

        var response = service.favorites("user-1");

        assertEquals(0, response.total);
        assertTrue(response.agents.isEmpty());
    }

    @Test
    void listMarksFavoritedAgents() {
        var store = agentStore();
        var agent = definition("agent-1", "user-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        when(store.find(any(AgentDefinitionQuery.class))).thenReturn(List.of(agent));
        var service = service(store);
        when(userStore.listByIds(any())).thenReturn(List.of());
        var user = new User();
        user.id = "user-1";
        user.favoriteAgentIds = List.of("agent-1");
        when(userStore.get("user-1")).thenReturn(Optional.of(user));

        var response = service.list("user-1", new ListAgentsRequest());

        assertEquals(Boolean.TRUE, response.agents.get(0).favorite);
    }

    @Test
    void resolvesCallerOwnedEditableLlmCallAsIsolatedExecutableConfig() {
        var store = agentStore();
        var target = definition("llm-own", "caller-1", DefinitionType.LLM_CALL, AgentStatus.PUBLISHED);
        target.systemPrompt = "current editable prompt";
        target.timeoutSeconds = 42;
        target.publishedConfig = config("stale published prompt");
        when(store.get(target.id)).thenReturn(Optional.of(target));

        AgentDefinition executable = service(store).resolveLlmCallToolDefinition(target.id, "caller-1");

        assertEquals("current editable prompt", executable.publishedConfig.systemPrompt);
        assertEquals(42, executable.publishedConfig.timeoutSeconds);
        assertNull(executable.systemPrompt);
        assertNull(executable.timeoutSeconds);
    }

    @Test
    void resolvesOtherTenantPublishedLlmCallWithoutEditableFieldFallback() {
        var store = agentStore();
        var target = definition("llm-shared", "other-user", DefinitionType.LLM_CALL, AgentStatus.PUBLISHED);
        target.systemPrompt = "private editable prompt";
        target.timeoutSeconds = 999;
        target.publishedConfig = config("published prompt");
        target.publishedConfig.timeoutSeconds = 30;
        when(store.get(target.id)).thenReturn(Optional.of(target));

        AgentDefinition executable = service(store).resolveLlmCallToolDefinition(target.id, "caller-1");

        assertEquals("published prompt", executable.publishedConfig.systemPrompt);
        assertEquals(30, executable.publishedConfig.timeoutSeconds);
        assertNull(executable.systemPrompt);
        assertNull(executable.timeoutSeconds);
        assertFalse(executable.publishedConfig.systemPrompt.contains("private"));
    }

    @Test
    void rejectsOtherTenantPublishedLlmCallWithLiveSystemPromptReference() {
        var store = agentStore();
        var target = definition("llm-shared", "other-user", DefinitionType.LLM_CALL, AgentStatus.PUBLISHED);
        target.publishedConfig = new AgentPublishedConfig();
        target.publishedConfig.systemPromptId = "mutable-prompt";
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertRuntimeDependencyUnavailable(service(store), target.id, "caller-1", "mutable-prompt");
    }

    @Test
    void rejectsOtherTenantDraftLlmCallAtRuntime() {
        var store = agentStore();
        var target = definition("llm-private", "other-user", DefinitionType.LLM_CALL, AgentStatus.DRAFT);
        target.systemPrompt = "private target prompt";
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertRuntimeDependencyUnavailable(service(store), target.id, "caller-1", "private target prompt");
    }

    @Test
    void rejectsMissingLlmCallAtRuntime() {
        var store = agentStore();
        when(store.get("missing")).thenReturn(Optional.empty());

        assertRuntimeDependencyUnavailable(service(store), "missing", "caller-1", "missing");
    }

    @Test
    void rejectsWrongTypeLlmCallTargetAtRuntime() {
        var store = agentStore();
        var target = definition("agent-target", "caller-1", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        target.publishedConfig = config("public agent config");
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertRuntimeDependencyUnavailable(service(store), target.id, "caller-1", target.id);
    }

    @Test
    void rejectsSystemDraftLlmCallAtRuntimeEvenForRecordedOwner() {
        var store = agentStore();
        var target = definition("system-llm", "caller-1", DefinitionType.LLM_CALL, AgentStatus.DRAFT);
        target.systemDefault = Boolean.TRUE;
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertRuntimeDependencyUnavailable(service(store), target.id, "caller-1", target.id);
    }

    @Test
    void rejectsLlmCallRuntimeLookupWithoutCaller() {
        var store = agentStore();
        var target = definition("llm-own", "caller-1", DefinitionType.LLM_CALL, AgentStatus.DRAFT);
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertRuntimeDependencyUnavailable(service(store), target.id, null, target.id);
    }

    @Test
    void agentPublishRejectsOwnDraftLlmCallDependencyBeforeMutation() {
        var store = agentStore();
        var agent = publishingAgent(ToolRef.fromLegacyToolId("llm-call:own-draft"));
        var target = definition("own-draft", "publisher", DefinitionType.LLM_CALL, AgentStatus.DRAFT);
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertPublishDependencyUnavailable(service(store), store, agent);
    }

    @Test
    void agentPublishRejectsOtherTenantDraftLlmCallDependencyBeforeMutation() {
        var store = agentStore();
        var agent = publishingAgent(ToolRef.fromLegacyToolId("llm-call:other-draft"));
        var target = definition("other-draft", "other-user", DefinitionType.LLM_CALL, AgentStatus.DRAFT);
        target.systemPrompt = "tenant secret";
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertPublishDependencyUnavailable(service(store), store, agent);
    }

    @Test
    void agentPublishRejectsMissingLlmCallDependencyBeforeMutation() {
        var store = agentStore();
        var agent = publishingAgent(ToolRef.fromLegacyToolId("llm-call:missing"));
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        when(store.get("missing")).thenReturn(Optional.empty());

        assertPublishDependencyUnavailable(service(store), store, agent);
    }

    @Test
    void agentPublishRejectsMalformedLlmCallRefBeforeLookupOrMutation() {
        var store = agentStore();
        var agent = publishingAgent(ToolRef.of("forged-target", ToolSourceType.LLM_CALL));
        when(store.get(agent.id)).thenReturn(Optional.of(agent));

        assertPublishDependencyUnavailable(service(store), store, agent);
        verify(store, never()).get("forged-target");
    }

    @Test
    void agentPublishRejectsWrongTypeLlmCallDependencyBeforeMutation() {
        var store = agentStore();
        var agent = publishingAgent(ToolRef.fromLegacyToolId("llm-call:not-an-llm"));
        var target = definition("not-an-llm", "other-user", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        target.publishedConfig = config("published agent config");
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        when(store.get(target.id)).thenReturn(Optional.of(target));

        assertPublishDependencyUnavailable(service(store), store, agent);
    }

    @Test
    void agentPublishAcceptsUsablePublishedLlmCallDependency() {
        var store = agentStore();
        var agent = publishingAgent(ToolRef.fromLegacyToolId("llm-call:shared-llm"));
        var target = definition("shared-llm", "other-user", DefinitionType.LLM_CALL, AgentStatus.PUBLISHED);
        target.publishedConfig = config("published llm config");
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        when(store.get(target.id)).thenReturn(Optional.of(target));

        service(store).publish(agent.id, "publisher");

        assertEquals(AgentStatus.PUBLISHED, agent.status);
        assertEquals(agent.tools, agent.publishedConfig.tools);
        verify(store).replaceIfRevision(agent, 0);
    }

    @Test
    void agentPublishRejectsDraftSubAgentDependencyBeforeMutation() {
        var store = agentStore();
        var agent = definition("agent-under-publish", "publisher", DefinitionType.AGENT, AgentStatus.DRAFT);
        agent.subAgentIds = List.of("draft-sub");
        var subAgent = definition("draft-sub", "publisher", DefinitionType.AGENT, AgentStatus.DRAFT);
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        when(store.get(subAgent.id)).thenReturn(Optional.of(subAgent));

        assertPublishSubAgentUnavailable(service(store), store, agent);
    }

    @Test
    void agentPublishRejectsPublishedLlmCallDefinitionAsSubAgentBeforeMutation() {
        var store = agentStore();
        var agent = definition("agent-under-publish", "publisher", DefinitionType.AGENT, AgentStatus.DRAFT);
        agent.subAgentIds = List.of("published-llm");
        var subAgent = definition("published-llm", "other", DefinitionType.LLM_CALL, AgentStatus.PUBLISHED);
        subAgent.publishedConfig = config("public llm");
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        when(store.get(subAgent.id)).thenReturn(Optional.of(subAgent));

        assertPublishSubAgentUnavailable(service(store), store, agent);
    }

    @Test
    void agentPublishAcceptsUsablePublishedAgentDependency() {
        var store = agentStore();
        var agent = definition("agent-under-publish", "publisher", DefinitionType.AGENT, AgentStatus.DRAFT);
        agent.subAgentIds = List.of("published-sub");
        var subAgent = definition("published-sub", "other", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        subAgent.publishedConfig = config("public sub-agent");
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        when(store.get(subAgent.id)).thenReturn(Optional.of(subAgent));

        service(store).publish(agent.id, "publisher");

        assertEquals(List.of("published-sub"), agent.publishedConfig.subAgentIds);
        verify(store).replaceIfRevision(agent, 0);
    }

    @Test
    void publishMaterializesSystemPromptContentIntoImmutableConfig() {
        var store = agentStore();
        var agent = definition("llm-under-publish", "publisher", DefinitionType.LLM_CALL, AgentStatus.DRAFT);
        agent.systemPromptId = "prompt-1";
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        var service = service(store);
        when(service.systemPromptService.resolveContent("prompt-1")).thenReturn("frozen prompt content");

        service.publish(agent.id, "publisher");

        assertEquals("frozen prompt content", agent.publishedConfig.systemPrompt);
        assertNull(agent.publishedConfig.systemPromptId);
        verify(service.systemPromptService).resolveContent("prompt-1");
        verify(store).replaceIfRevision(agent, 0);
    }

    @Test
    void publishAllowsNonOwnerAndRecordsLastModifier() {
        var store = agentStore();
        var agent = definition("shared-agent", "owner", DefinitionType.AGENT, AgentStatus.DRAFT);
        when(store.get(agent.id)).thenReturn(Optional.of(agent));

        service(store).publish(agent.id, "collaborator");

        assertEquals(AgentStatus.PUBLISHED, agent.status);
        assertEquals("collaborator", agent.updatedBy);
        verify(store).replaceIfRevision(agent, 0);
    }

    @Test
    void publishedConfigWithNoDatasetsDoesNotFallBackToEditableDatasetConfig() {
        var editableDataset = new AgentDatasetConfig();
        editableDataset.datasetId = "private-editable-dataset";
        var definition = new AgentDefinition();
        definition.datasetConfig = List.of(editableDataset);
        definition.publishedConfig = new AgentPublishedConfig();

        assertNull(AgentDefinitionService.resolveDatasetConfig(definition));
        assertNull(AgentDefinitionService.resolveOutputDatasetId(definition));
    }

    @Test
    void updateNormalizesBlankSystemPromptIdToNull() {
        var store = agentStore();
        var agent = definition("agent-1", "owner", DefinitionType.AGENT, AgentStatus.DRAFT);
        agent.systemPromptId = "prompt-1";
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        var service = service(store);

        var clearRequest = new UpdateAgentRequest();
        clearRequest.systemPromptId = "";
        service.update(agent.id, clearRequest, "owner");
        assertNull(agent.systemPromptId);

        agent.systemPromptId = "prompt-1";
        var whitespaceRequest = new UpdateAgentRequest();
        whitespaceRequest.systemPromptId = "   ";
        service.update(agent.id, whitespaceRequest, "owner");
        assertNull(agent.systemPromptId);

        var setRequest = new UpdateAgentRequest();
        setRequest.systemPromptId = "prompt-2";
        service.update(agent.id, setRequest, "owner");
        assertEquals("prompt-2", agent.systemPromptId);

        var omitRequest = new UpdateAgentRequest();
        omitRequest.description = "updated description";
        service.update(agent.id, omitRequest, "owner");
        assertEquals("prompt-2", agent.systemPromptId);
    }

    @Test
    void executableConfigFactoryNormalizesBlankSystemPromptIdToNull() {
        var definition = definition("agent-1", "owner", DefinitionType.AGENT, AgentStatus.DRAFT);
        definition.systemPromptId = "";
        definition.systemPrompt = "inline prompt";

        var fromEditable = AgentExecutableConfigFactory.fromEditableDefinition(definition);
        assertNull(fromEditable.systemPromptId);
        assertEquals("inline prompt", fromEditable.systemPrompt);

        var published = new AgentPublishedConfig();
        published.systemPromptId = "   ";
        published.systemPrompt = "published inline prompt";

        var fromPublished = AgentExecutableConfigFactory.fromPublishedConfig(published);
        assertNull(fromPublished.systemPromptId);
        assertEquals("published inline prompt", fromPublished.systemPrompt);
    }

    private AgentDefinition agent(String id) {
        var agent = new AgentDefinition();
        agent.id = id;
        return agent;
    }

    @Test
    void getByNameReturnsPublishedViewWithoutDraftOrSensitiveFieldsForNonOwner() {
        var store = agentStore();
        var entity = publishedMarketingStudio();
        var subAgent = definition("sub-1", "stephen-id", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        subAgent.name = "sub-draft-name";
        subAgent.publishedName = "sub-published-name";
        when(store.get("sub-1")).thenReturn(Optional.of(subAgent));
        when(store.findNameConflicts("influencer-agent-marketing-studio", null, false, "api-manager"))
            .thenReturn(List.of(entity));

        var service = service(store);
        var owner = new User();
        owner.id = "stephen-id";
        owner.name = "Stephen";
        when(userStore.get("stephen-id")).thenReturn(Optional.of(owner));
        when(service.skillService.batchResolve(Set.of("skill-1"))).thenReturn(Map.of("skill-1", "SEO Skill"));
        var healthService = mock(AgentHealthService.class);
        when(healthService.snapshot(any(AgentDefinition.class), any())).thenReturn(new AgentHealthView());
        service.setHealthService(healthService);

        var view = service.getByName("influencer-agent-marketing-studio", "api-manager");

        assertPublishedCardMetadata(view);
        assertSensitiveFieldsRedacted(view);
        verify(healthService, never()).snapshot(any(AgentDefinition.class), any());
    }

    private AgentDefinition publishedMarketingStudio() {
        var entity = definition("agent-1", "stephen-id", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        entity.name = "renamed-draft-studio";
        entity.description = "unpublished draft description";
        entity.displayName = "Draft Display";
        entity.systemPrompt = "secret draft prompt";
        entity.systemPromptId = "prompt-1";
        entity.tools = List.of(ToolRef.of("secret-tool", ToolSourceType.MCP));
        entity.sandboxConfig = new AgentSandboxConfig();
        entity.sandboxConfig.enabled = Boolean.TRUE;
        entity.sandboxConfig.environmentVariables = Map.of("API_TOKEN", "super-secret");
        entity.datasetConfig = List.of(new AgentDatasetConfig());
        entity.knowledgeConfig = List.of(new AgentKnowledgeConfig());
        entity.publishedName = "influencer-agent-marketing-studio";
        entity.publishedDescription = "published marketing studio";
        entity.publishedDisplayName = "Marketing Studio";
        var published = config("secret published prompt");
        published.model = "gpt-5";
        published.inputTemplate = "Analyze {{brand}}";
        published.variables = Map.of("brand", "acme");
        published.responseSchema = "{\"type\":\"object\"}";
        published.responseSchemaStrict = Boolean.TRUE;
        published.skillIds = List.of("skill-1");
        published.subAgentIds = List.of("sub-1");
        published.tools = List.of(ToolRef.of("published-tool", ToolSourceType.MCP));
        published.sandboxConfig = entity.sandboxConfig;
        entity.publishedConfig = published;
        return entity;
    }

    private void assertPublishedCardMetadata(AgentDefinitionView view) {
        assertEquals("agent-1", view.id);
        assertEquals("influencer-agent-marketing-studio", view.name);
        assertEquals("published marketing studio", view.description);
        assertEquals("Marketing Studio", view.displayName);
        assertEquals("influencer-agent-marketing-studio", view.publishedName);
        assertEquals("published marketing studio", view.publishedDescription);
        assertEquals("Marketing Studio", view.publishedDisplayName);
        assertEquals("Stephen", view.createdBy);
        assertEquals("gpt-5", view.model);
        assertEquals("Analyze {{brand}}", view.inputTemplate);
        assertEquals(Map.of("brand", "acme"), view.variables);
        assertEquals("{\"type\":\"object\"}", view.responseSchema);
        assertEquals(Boolean.TRUE, view.responseSchemaStrict);
        assertEquals(List.of("skill-1"), view.skillIds);
        assertEquals("SEO Skill", view.skills.get(0).name);
        assertEquals("sub-published-name", view.subAgents.get(0).name);
    }

    private void assertSensitiveFieldsRedacted(AgentDefinitionView view) {
        assertNull(view.systemPrompt);
        assertNull(view.systemPromptId);
        assertNull(view.tools);
        assertNull(view.sandboxConfig);
        assertNull(view.datasetConfig);
        assertNull(view.knowledgeConfig);
        assertNull(view.health);
        assertNull(view.unpublishedFields);
        assertNull(view.quality);
    }

    @Test
    void getByNameDoesNotLeakDraftDescriptionWhenPublishedWithBlankDescription() {
        var store = agentStore();
        var entity = definition("agent-1", "stephen-id", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        entity.name = "studio";
        entity.description = "newly added draft description";
        entity.publishedName = "studio";
        entity.publishedDescription = null;
        when(store.findNameConflicts("studio", null, false, "api-manager")).thenReturn(List.of(entity));

        var view = service(store).getByName("studio", "api-manager");

        assertEquals("studio", view.name);
        assertNull(view.description);
        assertNull(view.systemPrompt);
        assertNull(view.tools);
        assertNull(view.sandboxConfig);
    }

    @Test
    void getByNameReturnsFullDraftViewAndHealthForOwner() {
        var store = agentStore();
        var entity = definition("agent-1", "owner", DefinitionType.AGENT, AgentStatus.DRAFT);
        entity.name = "my-agent";
        entity.systemPrompt = "owner prompt";
        when(store.findNameConflicts("my-agent", null, false, "owner")).thenReturn(List.of(entity));
        var service = service(store);
        var health = new AgentHealthView();
        var healthService = mock(AgentHealthService.class);
        when(healthService.snapshot(entity, "owner")).thenReturn(health);
        service.setHealthService(healthService);

        var view = service.getByName("my-agent", "owner");

        assertEquals("my-agent", view.name);
        assertEquals("owner prompt", view.systemPrompt);
        assertSame(health, view.health);
    }

    @Test
    void getByNameThrowsNotFoundForMissingOrHiddenAgent() {
        var store = agentStore();
        when(store.findNameConflicts("missing", null, false, "api-manager")).thenReturn(List.of());

        var error = assertThrows(NotFoundException.class, () -> service(store).getByName("missing", "api-manager"));
        assertEquals("AGENT_NOT_FOUND", error.errorCode());
    }

    private AgentDefinitionStore agentStore() {
        var store = mock(AgentDefinitionStore.class);
        when(store.replaceIfRevision(any(), anyInt())).thenReturn(Boolean.TRUE);
        return store;
    }

    private AgentDefinitionService service(AgentDefinitionStore store) {
        var service = new AgentDefinitionService();
        service.agentDefinitionStore = store;
        userStore = mock(UserStore.class);
        service.userStore = userStore;
        service.skillService = mock(SkillService.class);
        service.systemPromptService = mock(SystemPromptService.class);
        service.personalAssistantService = mock(PersonalAssistantService.class);
        var gate = new TestQualityGate(service.systemPromptService);
        service.qualityGate = gate;
        var publishService = new AgentPublishService();
        publishService.agentDefinitionStore = service.agentDefinitionStore;
        publishService.qualityGate = gate;
        service.agentPublishService = publishService;
        var permissionService = mock(PermissionService.class);
        when(permissionService.checkResource(any(), eq(PermissionService.RESOURCE_TYPE_AGENT), any()))
            .thenReturn(Boolean.TRUE);
        var nameResolutionService = new AgentNameResolutionService();
        nameResolutionService.agentDefinitionStore = service.agentDefinitionStore;
        nameResolutionService.permissionService = permissionService;
        service.agentNameResolutionService = nameResolutionService;
        return service;
    }

    private AgentDefinition definition(String id, String userId, DefinitionType type, AgentStatus status) {
        var definition = new AgentDefinition();
        definition.id = id;
        definition.userId = userId;
        definition.name = id;
        definition.type = type;
        definition.status = status;
        definition.createdAt = ZonedDateTime.parse("2026-08-05T10:00:00Z");
        definition.updatedAt = definition.createdAt;
        return definition;
    }

    private AgentPublishedConfig config(String systemPrompt) {
        var config = new AgentPublishedConfig();
        config.systemPrompt = systemPrompt;
        return config;
    }

    private AgentDefinition publishingAgent(ToolRef tool) {
        var agent = definition("agent-under-publish", "publisher", DefinitionType.AGENT, AgentStatus.DRAFT);
        agent.tools = List.of(tool);
        return agent;
    }

    private void assertCreateSkillUnavailable(String skillId) {
        var store = agentStore();
        when(store.findOne(any(AgentDefinitionQuery.class))).thenReturn(Optional.empty());
        var service = service(store);
        when(service.skillService.resolveAccessibleSkills(List.of(skillId), "owner"))
                .thenThrow(new ForbiddenException("skill is unavailable"));
        var request = new CreateAgentRequest();
        request.name = "agent";
        request.skillIds = List.of(skillId);

        var error = assertThrows(ForbiddenException.class, () -> service.create(request, "owner"));

        assertEquals("skill is unavailable", error.getMessage());
        verify(store, never()).insert(any());
    }

    private void assertUpdateSkillUnavailable(String skillId) {
        var store = agentStore();
        var agent = definition("agent", "owner", DefinitionType.AGENT, AgentStatus.DRAFT);
        agent.skillIds = List.of("existing-owner-skill");
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        var service = service(store);
        when(service.skillService.resolveAccessibleSkills(List.of(skillId), "owner"))
                .thenThrow(new ForbiddenException("skill is unavailable"));
        var request = new UpdateAgentRequest();
        request.skillIds = List.of(skillId);

        var error = assertThrows(ForbiddenException.class,
                () -> service.update(agent.id, request, "owner"));

        assertEquals("skill is unavailable", error.getMessage());
        assertEquals(List.of("existing-owner-skill"), agent.skillIds);
        verify(store, never()).replaceIfRevision(any(), anyInt());
    }

    private void assertPublishSkillUnavailable(String skillId) {
        var store = agentStore();
        var agent = definition("agent", "owner", DefinitionType.AGENT, AgentStatus.DRAFT);
        agent.skillIds = List.of(skillId);
        when(store.get(agent.id)).thenReturn(Optional.of(agent));
        var service = service(store);
        when(service.skillService.resolveAccessibleSkills(List.of(skillId), "owner"))
                .thenThrow(new ForbiddenException("skill is unavailable"));

        var error = assertThrows(ForbiddenException.class,
                () -> service.publish(agent.id, "owner"));

        assertEquals("skill is unavailable", error.getMessage());
        assertEquals(AgentStatus.DRAFT, agent.status);
        assertNull(agent.publishedConfig);
        verify(store, never()).replaceIfRevision(any(), anyInt());
    }

    private void assertRuntimeDependencyUnavailable(AgentDefinitionService service, String targetId,
                                                    String callerId, String privateValue) {
        var error = assertThrows(IllegalArgumentException.class,
            () -> service.resolveLlmCallToolDefinition(targetId, callerId));
        assertEquals("LLM call tool is unavailable", error.getMessage());
        assertFalse(error.getMessage().contains(privateValue));
    }

    private void assertPublishDependencyUnavailable(AgentDefinitionService service,
                                                    AgentDefinitionStore store,
                                                    AgentDefinition agent) {
        var error = assertThrows(BadRequestException.class, () -> service.publish(agent.id, "publisher"));
        assertEquals("agent has an unavailable LLM call dependency", error.getMessage());
        assertEquals(AgentStatus.DRAFT, agent.status);
        assertNull(agent.publishedConfig);
        assertTrue(agent.tools.stream().noneMatch(tool -> error.getMessage().contains(tool.id)));
        verify(store, never()).replaceIfRevision(any(), anyInt());
    }

    private void assertPublishSubAgentUnavailable(AgentDefinitionService service,
                                                  AgentDefinitionStore store,
                                                  AgentDefinition agent) {
        var error = assertThrows(BadRequestException.class, () -> service.publish(agent.id, "publisher"));
        assertEquals("agent has an unavailable sub-agent dependency", error.getMessage());
        assertEquals(AgentStatus.DRAFT, agent.status);
        assertNull(agent.publishedConfig);
        assertTrue(agent.subAgentIds.stream().noneMatch(error.getMessage()::contains));
        verify(store, never()).replaceIfRevision(any(), anyInt());
    }
}
