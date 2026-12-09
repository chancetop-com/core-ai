package ai.core.server.session;

import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.DatasetPermission;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolSourceType;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionRegistryTest {
    @Test
    void flippingTheCompletionSwitchToItsCurrentValueIsNotAnError() {
        var registry = registry();
        var session = new ChatSession();
        session.id = "s-1";
        session.userId = "user-1";
        session.notifyOnComplete = Boolean.TRUE;
        when(store(registry).get("s-1")).thenReturn(Optional.of(session));

        registry.updateNotifyOnComplete("user-1", "s-1", true);

        verify(store(registry)).updateNotifyOnComplete("s-1", true);
    }

    @Test
    void createPersistsCompleteSessionIdentityBeforeReturning() {
        var registry = registry();
        when(store(registry).insertIfAbsent(any(ChatSession.class))).thenReturn(Boolean.TRUE);
        var datasetConfig = new AgentDatasetConfig();
        datasetConfig.datasetId = "dataset-1";
        datasetConfig.permission = DatasetPermission.WRITE;
        datasetConfig.isOutput = Boolean.TRUE;
        var registration = new SessionRegistry.SessionRegistration(
                "s-1", "user-1", "agent-1", "a2a", "schedule-1", "key-1", List.of(datasetConfig), null);

        var created = registry.create(registration);

        var captor = ArgumentCaptor.forClass(ChatSession.class);
        verify(store(registry)).insertIfAbsent(captor.capture());
        var persisted = captor.getValue();
        assertSame(persisted, created);
        assertEquals("s-1", persisted.id);
        assertEquals("user-1", persisted.userId);
        assertEquals("agent-1", persisted.agentId);
        assertEquals("a2a", persisted.source);
        assertEquals("schedule-1", persisted.scheduleId);
        assertEquals("key-1", persisted.apiKeyId);
        assertEquals(0L, persisted.messageCount);
        assertNotNull(persisted.createdAt);
        assertEquals(List.of(), persisted.loadedTools);
        assertEquals(List.of(), persisted.loadedSkillIds);
        assertEquals(List.of(), persisted.loadedSubAgentIds);
        assertEquals(List.of(datasetConfig), persisted.datasetConfig);
    }

    @Test
    void createAcceptsDuplicateOnlyWhenPersistedIdentityMatches() {
        var registry = registry();
        var registration = new SessionRegistry.SessionRegistration(
                "s-1", "user-1", "agent-1", "chat", null, null, null, null);
        var existing = session("s-1", "user-1", "agent-1");
        existing.source = "chat";
        when(store(registry).insertIfAbsent(any(ChatSession.class))).thenReturn(Boolean.FALSE);
        when(store(registry).get("s-1")).thenReturn(Optional.of(existing));

        assertSame(existing, registry.create(registration));
    }

    @Test
    void createRejectsDuplicateWithDifferentIdentity() {
        var registry = registry();
        var registration = new SessionRegistry.SessionRegistration(
                "s-1", "user-1", "agent-1", "chat", null, null, null, null);
        when(store(registry).insertIfAbsent(any(ChatSession.class))).thenReturn(Boolean.FALSE);
        when(store(registry).get("s-1"))
                .thenReturn(Optional.of(session("s-1", "another-user", "agent-1")));

        assertThrows(IllegalStateException.class, () -> registry.create(registration));
    }

    @Test
    void createPropagatesNonDuplicateStoreFailure() {
        var registry = registry();
        doThrow(new IllegalStateException("store unavailable"))
                .when(store(registry)).insertIfAbsent(any(ChatSession.class));

        assertThrows(IllegalStateException.class, () -> registry.create(
                new SessionRegistry.SessionRegistration("s-1", "user-1", null, "chat", null, null, null, null)));
    }

    @Test
    void requireAccessibleEnforcesExistenceDeletionAndOwner() {
        var registry = registry();
        var active = session("active", "user-1", "agent-1");
        var deleted = session("deleted", "user-1", "agent-1");
        deleted.deletedAt = ZonedDateTime.now();
        when(store(registry).get("active")).thenReturn(Optional.of(active));
        when(store(registry).get("deleted")).thenReturn(Optional.of(deleted));
        when(store(registry).get("missing")).thenReturn(Optional.empty());

        assertSame(active, registry.requireAccessible("active", "user-1"));
        assertThrows(ForbiddenException.class, () -> registry.requireAccessible("active", "user-2"));
        assertThrows(ForbiddenException.class, () -> registry.requireAccessible("active", " "));
        assertThrows(NotFoundException.class, () -> registry.requireAccessible("deleted", "user-1"));
        assertThrows(NotFoundException.class, () -> registry.requireAccessible("missing", "user-1"));
    }

    @Test
    void recordUserMessageUpdatesExistingRowWithoutCreatingStub() {
        var registry = registry();

        registry.recordUserMessage("s-1", "  hello   registry  ");

        verify(store(registry)).recordUserMessage(eq("s-1"), eq("hello registry"), any(ZonedDateTime.class));
        verify(store(registry), never()).insertIfAbsent(any(ChatSession.class));
        verify(store(registry), never()).upsert(any(ChatSession.class));
    }

    @Test
    void dependencyUpdateFailsWhenRegistryRowIsMissingInsteadOfInsertingStub() {
        var registry = registry();
        var tool = ToolRef.of("tool-1", ToolSourceType.BUILTIN, null);
        doThrow(new IllegalStateException("session registry row missing"))
                .when(store(registry)).addLoadedTools("missing", List.of(tool));

        assertThrows(IllegalStateException.class,
                () -> registry.addLoadedTools("missing", List.of(tool)));

        verify(store(registry), never()).insertIfAbsent(any(ChatSession.class));
    }

    @Test
    void identityLookupsRejectDeletedSessions() {
        var registry = registry();
        var active = session("active", "user-1", "agent-1");
        var deleted = session("deleted", "user-1", "agent-1");
        deleted.deletedAt = ZonedDateTime.now();
        when(store(registry).get("active")).thenReturn(Optional.of(active));
        when(store(registry).get("deleted")).thenReturn(Optional.of(deleted));

        assertEquals("user-1", registry.requireUserId("active"));
        assertEquals("agent-1", registry.requireAgentId("active"));
        assertThrows(NotFoundException.class, () -> registry.requireUserId("deleted"));
    }

    @Test
    void recordAgentMessageRequiresAnExistingRegistryRow() {
        var registry = registry();
        doNothing().when(store(registry)).recordAgentMessage(eq("active"), any(ZonedDateTime.class));
        doThrow(new IllegalStateException("session registry row missing"))
                .when(store(registry)).recordAgentMessage(eq("missing"), any(ZonedDateTime.class));

        registry.recordAgentMessage("active");
        assertThrows(IllegalStateException.class, () -> registry.recordAgentMessage("missing"));
    }

    @Test
    void addLoadedToolsForwardsRefsAndSkipsEmptyInput() {
        var registry = registry();
        var tool = ToolRef.of("tool-1", ToolSourceType.BUILTIN, null);

        registry.addLoadedTools("s-1", List.of());
        registry.addLoadedTools("s-1", List.of(tool));

        verify(store(registry)).addLoadedTools("s-1", List.of(tool));
        verify(store(registry), never()).addLoadedTools("s-1", List.of());
    }

    @Test
    void addLoadedSkillIdsNormalizesAndDeduplicatesBeforeStoring() {
        var registry = registry();

        registry.addLoadedSkillIds("s-1", List.of(" ", ""));
        registry.addLoadedSkillIds("s-1", List.of(" skill-1 ", "skill-1", ""));

        verify(store(registry)).addLoadedSkillIds("s-1", List.of("skill-1"));
        verify(store(registry), never()).addLoadedSkillIds("s-1", List.of());
    }

    @Test
    void addLoadedSubAgentIdsNormalizesAndDeduplicatesBeforeStoring() {
        var registry = registry();

        registry.addLoadedSubAgentIds("s-1", List.of(" ", ""));
        registry.addLoadedSubAgentIds("s-1", List.of(" agent-1 ", "agent-1", ""));

        verify(store(registry)).addLoadedSubAgentIds("s-1", List.of("agent-1"));
        verify(store(registry), never()).addLoadedSubAgentIds("s-1", List.of());
    }

    @Test
    void removeLoadedSkillIdsNormalizesBeforeRemoving() {
        var registry = registry();

        registry.removeLoadedSkillIds("s-1", List.of(" ", ""));
        registry.removeLoadedSkillIds("s-1", List.of(" skill-1 ", "skill-1", ""));

        verify(store(registry)).removeLoadedSkillIds("s-1", List.of("skill-1"));
        verify(store(registry), never()).removeLoadedSkillIds("s-1", List.of());
    }

    @Test
    void loadedResourceMutationsRejectMissingRegistryRowWithoutInsertingStub() {
        var registry = registry();
        doThrow(new IllegalStateException("missing")).when(store(registry)).addLoadedSkillIds(eq("missing"), anyList());
        doThrow(new IllegalStateException("missing")).when(store(registry)).addLoadedSubAgentIds(eq("missing"), anyList());
        doThrow(new IllegalStateException("missing")).when(store(registry)).removeLoadedSkillIds(eq("missing"), anyList());

        assertThrows(IllegalStateException.class,
                () -> registry.addLoadedSkillIds("missing", List.of(" skill-1 ", "skill-1", "")));
        assertThrows(IllegalStateException.class,
                () -> registry.addLoadedSubAgentIds("missing", List.of(" agent-1 ", "agent-1", "")));
        assertThrows(IllegalStateException.class,
                () -> registry.removeLoadedSkillIds("missing", List.of(" skill-1 ")));

        verify(store(registry), never()).insertIfAbsent(any(ChatSession.class));
    }

    @Test
    void softDeleteOnlyDeletesOwnedSession() {
        var registry = registry();
        when(store(registry).get("owned"))
                .thenReturn(Optional.of(session("owned", "user-1", null)));
        when(store(registry).get("foreign"))
                .thenReturn(Optional.of(session("foreign", "user-2", null)));
        when(store(registry).get("missing")).thenReturn(Optional.empty());
        when(store(registry).softDelete(eq("owned"), any(ZonedDateTime.class))).thenReturn(Boolean.TRUE);

        assertTrue(registry.softDelete("user-1", "owned"));
        assertFalse(registry.softDelete("user-1", "foreign"));
        assertFalse(registry.softDelete("user-1", "missing"));
        verify(store(registry)).softDelete(eq("owned"), any(ZonedDateTime.class));
        verify(store(registry), never()).softDelete(eq("foreign"), any(ZonedDateTime.class));
    }

    @Test
    void updateTitleNormalizesTextAndEnforcesOwnership() {
        var registry = registry();
        when(store(registry).get("s-1"))
                .thenReturn(Optional.of(session("s-1", "user-1", null)));

        assertTrue(registry.updateTitle("user-1", "s-1", "  My  renamed  chat "));
        assertFalse(registry.updateTitle("user-2", "s-1", "not allowed"));

        verify(store(registry)).updateTitle("s-1", "My renamed chat");
        verify(store(registry), never()).updateTitle("s-1", "not allowed");
    }

    @Test
    void batchSoftDeleteReturnsOnlyOwnedExistingIds() {
        var registry = registry();
        when(store(registry).get("owned"))
                .thenReturn(Optional.of(session("owned", "user-1", null)));
        when(store(registry).get("foreign"))
                .thenReturn(Optional.of(session("foreign", "user-2", null)));
        when(store(registry).get("missing")).thenReturn(Optional.empty());
        when(store(registry).softDelete(eq("owned"), any(ZonedDateTime.class))).thenReturn(Boolean.TRUE);

        assertEquals(List.of("owned"),
                registry.batchSoftDelete("user-1", List.of("owned", "foreign", "missing")));
    }

    @Test
    void metadataQueriesReturnDurableRegistryData() {
        var registry = registry();
        var stored = session("s-1", "user-1", "agent-1");
        var listed = List.of(stored);
        when(store(registry).get("s-1")).thenReturn(Optional.of(stored));
        when(store(registry).count(any(ChatSessionQuery.class))).thenReturn(1L);
        when(store(registry).find(any(ChatSessionQuery.class))).thenReturn(listed);

        assertSame(stored, registry.get("s-1"));
        assertEquals(1L, registry.countSessions("user-1", List.of("chat"), List.of("agent-1")));
        assertSame(listed, registry.listSessions(
                "user-1", List.of("chat"), List.of("agent-1"), 0, 20, "created_at"));

        var countQuery = ArgumentCaptor.forClass(ChatSessionQuery.class);
        verify(store(registry)).count(countQuery.capture());
        assertEquals("user-1", countQuery.getValue().userId);
        assertEquals(List.of("chat"), countQuery.getValue().sources);
        assertEquals(List.of("agent-1"), countQuery.getValue().agentIds);
        assertTrue(countQuery.getValue().excludeComparisonVariantB);

        var findQuery = ArgumentCaptor.forClass(ChatSessionQuery.class);
        verify(store(registry)).find(findQuery.capture());
        assertEquals(0, findQuery.getValue().offset);
        assertEquals(20, findQuery.getValue().limit);
        assertEquals("created_at", findQuery.getValue().sortField);
        assertTrue(findQuery.getValue().excludeComparisonVariantB);
    }

    private SessionRegistry registry() {
        var registry = new SessionRegistry();
        registry.chatSessionStore = mock(ChatSessionStore.class);
        return registry;
    }

    private ChatSessionStore store(SessionRegistry registry) {
        return registry.chatSessionStore;
    }

    private ChatSession session(String id, String userId, String agentId) {
        var session = new ChatSession();
        session.id = id;
        session.userId = userId;
        session.agentId = agentId;
        return session;
    }
}
