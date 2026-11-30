package ai.core.server.trace.service;

import ai.core.server.domain.User;
import ai.core.server.trace.SpanStore;
import ai.core.server.trace.TraceQuery;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.domain.Trace;
import ai.core.server.user.UserStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TraceServiceTest {
    static Trace trace(String id, String userId, String name, String agentName, String model, int minutesAgo) {
        var trace = new Trace();
        trace.id = id;
        trace.traceId = id;
        trace.userId = userId;
        trace.name = name;
        trace.agentName = agentName;
        trace.model = model;
        trace.totalTokens = 1L;
        trace.cachedTokens = 0L;
        trace.costUsd = 0.0;
        trace.createdAt = ZonedDateTime.now().minusMinutes(minutesAgo);
        return trace;
    }

    static User user(String name, String email) {
        var user = new User();
        user.id = email;
        user.email = email;
        user.name = name;
        return user;
    }

    private TraceStore traceStore;
    private SpanStore spanStore;
    private UserStore userStore;

    @Test
    void listPlainTextQueryMatchesAccountNameThroughUserIdQuery() {
        var service = service();
        var aliceTrace = trace("t1", "alice@example.com", "old chat completion", "support-agent", "gpt-4o", 10);
        when(userStore.listUsersWithEmail(anyInt())).thenReturn(List.of(
            user("Alice Chen", "alice@example.com"),
            user("Bob Li", "bob@example.com")));
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of(aliceTrace)).thenReturn(List.of());

        var filter = new TraceListFilter();
        filter.q = "alice";
        filter.offset = 0;
        filter.limit = 20;

        assertEquals(List.of(aliceTrace), service.list(filter));
        verify(userStore).listUsersWithEmail(anyInt());
    }

    @Test
    void facetsPlainTextQueryAggregatesInMemory() {
        var service = service();
        var first = trace("t1", "alice@example.com", "chat completion", "support-agent", "gpt-4o", 2);
        var second = trace("t2", "alice@example.com", "tool call", "support-agent", "gpt-4o", 1);
        var ignored = trace("t3", "bob@example.com", "chat completion", "support-agent", "gpt-4o-mini", 0);
        when(userStore.listUsersWithEmail(anyInt())).thenReturn(List.of(user("Alice Chen", "alice@example.com")));
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of(first, second)).thenReturn(List.of(ignored));

        var filter = new TraceListFilter();
        filter.q = "alice";

        var facets = service.facets("model", filter);

        assertEquals(1, facets.size());
        assertEquals("gpt-4o", facets.getFirst().get("value"));
        assertEquals(2, facets.getFirst().get("count"));
    }

    @Test
    void listAdvancedNameRegexFiltersAfterIndexedQuery() {
        var service = service();
        var match = trace("t1", "alice@example.com", "checkout flow", "support-agent", "gpt-4o", 1);
        var ignored = trace("t2", "alice@example.com", "chat completion", "support-agent", "gpt-4o", 0);
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of(match, ignored));

        var filter = new TraceListFilter();
        filter.name = "checkout";
        filter.offset = 0;
        filter.limit = 20;

        assertEquals(List.of(match), service.list(filter));
        verify(userStore, never()).listUsersWithEmail(anyInt());
    }

    @Test
    void userIdsFilterUsesInAndEmptySetMatchesNothing() {
        var service = service();
        var filter = new TraceListFilter();
        filter.userIds = List.of("api:a", "api:b");
        service.count(filter);

        var captor = ArgumentCaptor.forClass(TraceQuery.class);
        verify(traceStore).count(captor.capture());
        assertEquals(List.of("api:a", "api:b"), captor.getValue().userIds);

        var emptyFilter = new TraceListFilter();
        emptyFilter.userIds = List.of();
        service.count(emptyFilter);

        verify(traceStore, times(2)).count(captor.capture());
        assertEquals(List.of(), captor.getValue().userIds);
    }

    @Test
    void scopedGenerationsAndSummaryShortCircuitOnEmptySet() {
        var service = service();

        assertTrue(service.generations(0, 20, null, List.of()).isEmpty());
        assertNull(service.sessionSummary("session-1", List.of()));
        verify(traceStore, never()).list(any(TraceQuery.class));
        verify(traceStore, never()).traceIds(any(TraceQuery.class), anyInt());
        verify(spanStore, never()).generations(anyInt(), anyInt(), any(), any(), any());
    }

    private TraceService service() {
        var service = new TraceService();
        traceStore = mock(TraceStore.class);
        spanStore = mock(SpanStore.class);
        userStore = mock(UserStore.class);
        service.traceStore = traceStore;
        service.spanStore = spanStore;
        service.userStore = userStore;
        return service;
    }
}
