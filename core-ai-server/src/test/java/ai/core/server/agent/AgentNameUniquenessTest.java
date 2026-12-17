package ai.core.server.agent;

import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentStatus;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentNameUniquenessTest {
    private final AgentDefinitionStore store = mock(AgentDefinitionStore.class);

    @Test
    void rejectsWhenAnotherRowReservesDraftOrPublishedName() {
        when(store.findNameConflicts(eq("seo-expert"), isNull(), eq(true), isNull()))
            .thenReturn(List.of(row("other-id", "other", "seo-expert", AgentStatus.DRAFT)));

        var error = assertThrows(ConflictException.class,
            () -> AgentNameUniqueness.requireAvailable(store, "SEO-Expert", null, "owner", "create"));
        assertEquals("AGENT_NAME_CONFLICT", error.errorCode());
        assertEquals("agent name is already in use: SEO-Expert", error.getMessage());
    }

    @Test
    void ignoresSelfAndRowsThatDoNotReserveKeyAfterJavaRevalidation() {
        var self = row("self-id", "owner", "seo-expert", AgentStatus.DRAFT);
        var stale = row("other-id", "other", "unrelated", AgentStatus.PUBLISHED);
        when(store.findNameConflicts(eq("seo-expert"), eq("self-id"), eq(true), isNull()))
            .thenReturn(List.of(self, stale));

        assertDoesNotThrow(() -> AgentNameUniqueness.requireAvailable(store, "seo-expert", "self-id", "owner", "update"));
    }

    @Test
    void publishedRowReservesOldPublishedNameUntilRepublished() {
        var renamed = row("agent-1", "owner", "new-name", AgentStatus.PUBLISHED);
        renamed.publishedName = "old-name";
        when(store.findNameConflicts(eq("old-name"), eq("agent-2"), eq(true), isNull()))
            .thenReturn(List.of(renamed));

        assertThrows(ConflictException.class,
            () -> AgentNameUniqueness.requireAvailable(store, "old-name", "agent-2", "other", "update"));
    }

    @Test
    void draftRowDoesNotReserveStalePublishedNameWhenNotPublished() {
        var draft = row("agent-1", "owner", "new-name", AgentStatus.DRAFT);
        draft.publishedName = "old-name";
        when(store.findNameConflicts(eq("old-name"), isNull(), eq(true), isNull()))
            .thenReturn(List.of(draft));

        assertTrue(AgentNameUniqueness.isAvailable(store, "old-name"));
    }

    @Test
    void importAvailabilityTreatsEveryRowIncludingForeignForksAsOccupied() {
        var fork = row("assistant:other", "other", "taken", AgentStatus.PUBLISHED);
        fork.forkedFrom = "template";
        when(store.findNameConflicts(eq("taken"), isNull(), eq(true), isNull())).thenReturn(List.of(fork));

        assertFalse(AgentNameUniqueness.isAvailable(store, "taken"));
    }

    @Test
    void forkNamingExcludesForeignForksButKeepsNonForkRowsAndOwnRows() {
        var foreignFork = row("assistant:other", "other", "alice's assistant", AgentStatus.PUBLISHED);
        foreignFork.forkedFrom = "template";
        var globalAgent = row("agent-1", "other", "alice's assistant", AgentStatus.DRAFT);
        when(store.findNameConflicts(eq("alice's assistant"), isNull(), eq(false), eq("owner")))
            .thenReturn(List.of(foreignFork));
        assertTrue(AgentNameUniqueness.isForkNameAvailable(store, "alice's assistant", "owner"));

        when(store.findNameConflicts(eq("alice's assistant"), isNull(), eq(false), eq("owner")))
            .thenReturn(List.of(globalAgent));
        assertFalse(AgentNameUniqueness.isForkNameAvailable(store, "alice's assistant", "owner"));

        var ownRecord = row("mine", "owner", "alice's assistant", AgentStatus.DRAFT);
        when(store.findNameConflicts(eq("alice's assistant"), isNull(), eq(false), eq("owner")))
            .thenReturn(List.of(ownRecord));
        assertFalse(AgentNameUniqueness.isForkNameAvailable(store, "alice's assistant", "owner"));
    }

    @Test
    void blankNameIsRejectedByWritesButNeverOccupiesTheNamespace() {
        assertTrue(AgentNameUniqueness.isAvailable(store, "   "));
        var error = assertThrows(BadRequestException.class,
            () -> AgentNameUniqueness.requireAvailable(store, "   ", null, "owner", "create"));
        assertEquals("INVALID_AGENT_NAME", error.errorCode());
    }

    private AgentDefinition row(String id, String userId, String name, AgentStatus status) {
        var definition = new AgentDefinition();
        definition.id = id;
        definition.userId = userId;
        definition.name = name;
        definition.status = status;
        return definition;
    }
}
