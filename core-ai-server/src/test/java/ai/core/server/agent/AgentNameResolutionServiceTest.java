package ai.core.server.agent;

import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentNameResolutionServiceTest {
    private AgentDefinitionStore store;
    private PermissionService permissionService;
    private AgentNameResolutionService service;

    @BeforeEach
    void setUp() {
        store = mock(AgentDefinitionStore.class);
        permissionService = mock(PermissionService.class);
        service = new AgentNameResolutionService();
        service.agentDefinitionStore = store;
        service.permissionService = permissionService;
        when(permissionService.checkResource(anyString(), eq(PermissionService.RESOURCE_TYPE_AGENT), anyString()))
            .thenReturn(Boolean.TRUE);
    }

    @Test
    void resolvesOwnerLiveDraftNameIgnoringCaseAndOuterSpaces() {
        var draft = published("agent-1", "owner", "draft-name");
        draft.status = AgentStatus.DRAFT;
        stub("draft-name", draft);

        assertEquals("agent-1", service.resolve("  DRAFT-NAME  ", "owner"));
        verify(store).findByCanonicalNameKey("draft-name", DefinitionType.AGENT);
    }

    @Test
    void resolvesPublishedNameForOtherCallersWhenDraftWasRenamed() {
        var agent = published("agent-1", "owner", "new-draft-name");
        agent.publishedName = "old-name";
        stub("old-name", agent);

        assertEquals("agent-1", service.resolve("OLD-NAME", "other"));
    }

    @Test
    void ownerMatchesDraftNameOnlyWhileOtherCallersMatchPublishedNameOnly() {
        var agent = published("agent-1", "owner", "new-draft-name");
        agent.publishedName = "old-name";
        stub("new-draft-name", agent);

        assertEquals("agent-1", service.resolve("new-draft-name", "owner"));
        assertThrows(NotFoundException.class, () -> service.resolve("new-draft-name", "other"));

        when(store.findByCanonicalNameKey("old-name", DefinitionType.AGENT)).thenReturn(List.of(agent));
        assertEquals("agent-1", service.resolve("old-name", "other"));
        var ownerOld = assertThrows(NotFoundException.class, () -> service.resolve("old-name", "owner"));
        assertEquals("AGENT_NOT_FOUND", ownerOld.errorCode());
    }

    @Test
    void neverResolvesByDisplayName() {
        var agent = published("agent-1", "owner", "canonical-bot");
        agent.displayName = "智能顾问";
        agent.publishedDisplayName = "智能顾问";
        when(store.findByCanonicalNameKey("智能顾问", DefinitionType.AGENT)).thenReturn(List.of(agent));

        assertThrows(NotFoundException.class, () -> service.resolve("智能顾问", "owner"));
    }

    @Test
    void rejectsBlankNameWithBadRequest() {
        var error = assertThrows(BadRequestException.class, () -> service.resolve("   ", "owner"));
        assertEquals("INVALID_AGENT_NAME", error.errorCode());
        assertThrows(BadRequestException.class, () -> service.resolve(null, "owner"));
    }

    @Test
    void excludesForeignForksButAllowsOwnFork() {
        var fork = published("assistant:owner", "owner", "alice's assistant");
        fork.forkedFrom = "template";
        stub("alice's assistant", fork);

        assertEquals("assistant:owner", service.resolve("alice's assistant", "owner"));
        assertThrows(NotFoundException.class, () -> service.resolve("alice's assistant", "other"));
    }

    @Test
    void excludesUnpublishedAgentForOtherCallers() {
        var draft = published("agent-1", "owner", "draft-only");
        draft.status = AgentStatus.DRAFT;
        stub("draft-only", draft);

        assertEquals("agent-1", service.resolve("draft-only", "owner"));
        assertThrows(NotFoundException.class, () -> service.resolve("draft-only", "other"));
    }

    @Test
    void excludesCandidateWithoutPermissionToPreventEnumeration() {
        stub("secret", published("agent-1", "owner", "secret"));
        when(permissionService.checkResource("other", PermissionService.RESOURCE_TYPE_AGENT, "agent-1"))
            .thenReturn(Boolean.FALSE);

        var error = assertThrows(NotFoundException.class, () -> service.resolve("secret", "other"));
        assertEquals("agent not found, name=secret", error.getMessage());
    }

    @Test
    void reportsAmbiguousNameWithSortedAccessibleCandidateIds() {
        stub("dup", published("b-agent", "owner-a", "dup"), published("a-agent", "owner-b", "dup"));

        var error = assertThrows(ConflictException.class, () -> service.resolve(" dup ", "caller"));
        assertEquals("AMBIGUOUS_AGENT_NAME", error.errorCode());
        assertEquals("ambiguous agent name: dup, candidates=[a-agent, b-agent]", error.getMessage());
    }

    @Test
    void filtersCandidateWhoseStoredNameKeyWasHistoricalAndDoesNotMatchCallerPerspective() {
        var stale = published("agent-1", "owner", "stale-draft");
        stale.publishedName = "current-published";
        stub("stale-draft", stale);

        assertEquals("agent-1", service.resolve("stale-draft", "owner"));
        assertThrows(NotFoundException.class, () -> service.resolve("stale-draft", "other"));
    }

    @Test
    void resolveForViewFindsOtherUsersPublishedAgentAndLlmCallAcrossOwners() {
        var agent = published("agent-1", "stephen", "influencer-agent-marketing-studio");
        var llmCall = published("llm-1", "stephen", "classifier-llm");
        llmCall.type = DefinitionType.LLM_CALL;
        stubForView("influencer-agent-marketing-studio", "api-manager", agent);
        stubForView("classifier-llm", "api-manager", llmCall);

        assertEquals("agent-1", service.resolveForView("  INFLUENCER-AGENT-MARKETING-STUDIO  ", "api-manager").id);
        assertEquals("llm-1", service.resolveForView("classifier-llm", "api-manager").id);
        verify(store).findNameConflicts("influencer-agent-marketing-studio", null, false, "api-manager");
    }

    @Test
    void resolveForViewAllowsOwnerEvenWhenWhitelistDoesNotIncludeAgent() {
        var ownDraft = published("own-1", "api-sub", "my-draft");
        ownDraft.status = AgentStatus.DRAFT;
        stubForView("my-draft", "api-sub", ownDraft);
        when(permissionService.checkResource("api-sub", PermissionService.RESOURCE_TYPE_AGENT, "own-1"))
            .thenReturn(Boolean.FALSE);

        assertEquals("own-1", service.resolveForView("my-draft", "api-sub").id);
    }

    @Test
    void resolveForViewMatchesPublishedNameForNonOwnerAndRejectsRenamedDraftName() {
        var agent = published("agent-1", "stephen", "new-draft-name");
        agent.publishedName = "old-published-name";
        stubForView("old-published-name", "api-manager", agent);
        stubForView("new-draft-name", "api-manager", agent);
        stubForView("new-draft-name", "stephen", agent);

        assertEquals("agent-1", service.resolveForView("old-published-name", "api-manager").id);
        assertThrows(NotFoundException.class, () -> service.resolveForView("new-draft-name", "api-manager"));
        assertEquals("agent-1", service.resolveForView("new-draft-name", "stephen").id);
    }

    @Test
    void resolveForViewExcludesForeignDraftSystemDefaultDraftForeignForkAndUnpermittedAgent() {
        var foreignDraft = published("draft-1", "stephen", "secret-draft");
        foreignDraft.status = AgentStatus.DRAFT;
        var systemDraft = published("sys-draft", "admin", "sys-draft");
        systemDraft.status = AgentStatus.DRAFT;
        systemDraft.systemDefault = Boolean.TRUE;
        var foreignFork = published("assistant:alice", "alice", "alice's assistant");
        foreignFork.forkedFrom = "default-assistant";
        var restricted = published("restricted-1", "stephen", "restricted-agent");
        stubForView("secret-draft", "api-manager", foreignDraft);
        stubForView("sys-draft", "api-manager", systemDraft);
        stubForView("sys-draft", "admin", systemDraft);
        stubForView("alice's assistant", "api-manager", foreignFork);
        stubForView("restricted-agent", "api-sub", restricted);
        when(permissionService.checkResource("api-sub", PermissionService.RESOURCE_TYPE_AGENT, "restricted-1"))
            .thenReturn(Boolean.FALSE);

        assertThrows(NotFoundException.class, () -> service.resolveForView("secret-draft", "api-manager"));
        assertThrows(NotFoundException.class, () -> service.resolveForView("sys-draft", "api-manager"));
        assertEquals("sys-draft", service.resolveForView("sys-draft", "admin").id);
        assertThrows(NotFoundException.class, () -> service.resolveForView("alice's assistant", "api-manager"));
        var denied = assertThrows(NotFoundException.class, () -> service.resolveForView("restricted-agent", "api-sub"));
        assertEquals("AGENT_NOT_FOUND", denied.errorCode());
    }

    @Test
    void resolveForViewRejectsBlankDisplayNameAndAmbiguousMatches() {
        var byDisplay = published("agent-1", "stephen", "canonical-name");
        byDisplay.displayName = "营销助手";
        byDisplay.publishedDisplayName = "营销助手";
        stubForView("营销助手", "api-manager", byDisplay);
        stubForView("dup", "api-manager", published("b-id", "u1", "dup"), published("a-id", "u2", "dup"));

        var blank = assertThrows(BadRequestException.class, () -> service.resolveForView("   ", "api-manager"));
        assertEquals("INVALID_AGENT_NAME", blank.errorCode());
        assertThrows(NotFoundException.class, () -> service.resolveForView("营销助手", "api-manager"));
        var conflict = assertThrows(ConflictException.class, () -> service.resolveForView("dup", "api-manager"));
        assertEquals("AMBIGUOUS_AGENT_NAME", conflict.errorCode());
        assertEquals("ambiguous agent name: dup, candidates=[a-id, b-id]", conflict.getMessage());
    }

    private void stub(String key, AgentDefinition... definitions) {
        when(store.findByCanonicalNameKey(key, DefinitionType.AGENT)).thenReturn(List.of(definitions));
    }

    private void stubForView(String key, String callerUserId, AgentDefinition... definitions) {
        when(store.findNameConflicts(key, null, false, callerUserId)).thenReturn(List.of(definitions));
    }

    private AgentDefinition published(String id, String userId, String name) {
        var definition = new AgentDefinition();
        definition.id = id;
        definition.userId = userId;
        definition.name = name;
        definition.type = DefinitionType.AGENT;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = new AgentPublishedConfig();
        return definition;
    }
}
