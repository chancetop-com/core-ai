package ai.core.server.hub;

import ai.core.server.domain.HubCall;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class HubCallQueryServiceTest {
    private HubCallQueryService service;
    private HubCallStore hubCallStore;
    private UserStore userStore;

    @BeforeEach
    void setUp() {
        service = new HubCallQueryService();
        hubCallStore = mock(HubCallStore.class);
        userStore = mock(UserStore.class);
        service.hubCallStore = hubCallStore;
        service.userStore = userStore;
    }

    @Test
    void listAppliesFiltersAndPaging() {
        var filter = new HubCallListFilter();
        filter.kind = "MCP_TOOL";
        filter.source = "CLI";
        filter.userId = "u1";
        filter.state = "failed";
        filter.startFrom = ZonedDateTime.now().minusDays(7);
        filter.offset = 20;
        filter.limit = 50;
        when(hubCallStore.list(any(HubCallListFilter.class))).thenReturn(new HubCallStore.HubCallPage(3L, List.of()));

        var response = service.list(filter);

        assertEquals(3L, response.total.longValue());
        assertTrue(response.calls.isEmpty());
        var captured = capturedFilter();
        assertEquals("mcp_tool", captured.kind);
        assertEquals("cli", captured.source);
        assertEquals("u1", captured.userId);
        assertEquals("failed", captured.state);
        assertNotNull(captured.startFrom);
        assertEquals(20, captured.offset);
        assertEquals(50, captured.limit);
    }

    @Test
    void listWithoutKindOrStateKeepsTheWindowOnly() {
        when(hubCallStore.list(any(HubCallListFilter.class))).thenReturn(new HubCallStore.HubCallPage(0L, List.of()));

        service.list(filter());

        var captured = capturedFilter();
        assertNull(captured.kind);
        assertNull(captured.state);
    }

    @Test
    void listFiltersIncompleteCallsByNullSuccess() {
        var filter = filter();
        filter.state = "unknown";
        when(hubCallStore.list(any(HubCallListFilter.class))).thenReturn(new HubCallStore.HubCallPage(0L, List.of()));

        service.list(filter);

        assertEquals("unknown", capturedFilter().state);
    }

    @Test
    void listAcceptsMediaAndDecisionKinds() {
        when(hubCallStore.list(any(HubCallListFilter.class))).thenReturn(new HubCallStore.HubCallPage(0L, List.of()));
        var filter = filter();

        filter.kind = HubCallAuditService.KIND_MEDIA;
        service.list(filter);
        filter.kind = HubCallAuditService.KIND_DECISION;
        service.list(filter);

        verify(hubCallStore, times(2)).list(any(HubCallListFilter.class));
    }

    @Test
    void listRejectsUnknownKind() {
        var filter = filter();
        filter.kind = "workflow";

        assertThrows(BadRequestException.class, () -> service.list(filter));
    }

    @Test
    void listRejectsUnknownState() {
        var filter = filter();
        filter.state = "pending";

        assertThrows(BadRequestException.class, () -> service.list(filter));
    }

    @Test
    void listMapsRowsAndResolvesAccounts() {
        when(hubCallStore.list(any(HubCallListFilter.class)))
                .thenReturn(new HubCallStore.HubCallPage(3L, List.of(call("c1", "u1"), call("c2", "u1"), call("c3", "ghost"))));
        var user = new User();
        user.id = "u1";
        user.name = "Alice";
        user.email = "alice@example.com";
        when(userStore.get("u1")).thenReturn(Optional.of(user));
        when(userStore.get("ghost")).thenReturn(Optional.empty());

        var response = service.list(filter());

        assertEquals(3, response.calls.size());
        var view = response.calls.getFirst();
        assertEquals("c1", view.id);
        assertEquals("mcp_tool", view.kind);
        assertEquals("cli", view.source);
        assertEquals("demo-server/search", view.target);
        assertEquals("demo-server", view.group);
        assertEquals("search", view.name);
        assertEquals("u1", view.userId);
        assertEquals("user", view.userType);
        assertEquals("Alice", view.userName);
        assertEquals("alice@example.com", view.userEmail);
        assertEquals(Boolean.TRUE, view.success);
        assertEquals(Boolean.FALSE, view.isError);
        assertEquals(200, view.statusCode.intValue());
        assertEquals(123L, view.durationMs.longValue());
        assertEquals(42, view.outputBytes.intValue());
        assertEquals("args-preview", view.argsPreview);
        assertEquals("args-hash", view.argsHash);
        assertEquals("task-1", view.taskId);
        assertEquals("context-1", view.contextId);
        assertEquals(10L, view.inputTokens.longValue());
        assertEquals(20L, view.outputTokens.longValue());
        assertNotNull(view.createdAt);
        assertNull(response.calls.get(2).userName);
        assertNull(response.calls.get(2).userEmail);
        verify(userStore, times(1)).get("u1");
    }

    private HubCallListFilter filter() {
        var filter = new HubCallListFilter();
        filter.startFrom = ZonedDateTime.now().minusDays(7);
        filter.limit = 20;
        return filter;
    }

    private HubCall call(String id, String userId) {
        var call = new HubCall();
        call.id = id;
        call.kind = "mcp_tool";
        call.userId = userId;
        call.userType = "user";
        call.source = "cli";
        call.target = "demo-server/search";
        call.group = "demo-server";
        call.name = "search";
        call.argsHash = "args-hash";
        call.argsPreview = "args-preview";
        call.success = Boolean.TRUE;
        call.isError = Boolean.FALSE;
        call.statusCode = 200;
        call.durationMs = 123L;
        call.outputBytes = 42;
        call.taskId = "task-1";
        call.contextId = "context-1";
        call.inputTokens = 10L;
        call.outputTokens = 20L;
        call.createdAt = ZonedDateTime.now();
        return call;
    }

    private HubCallListFilter capturedFilter() {
        var captor = ArgumentCaptor.forClass(HubCallListFilter.class);
        verify(hubCallStore).list(captor.capture());
        return captor.getValue();
    }
}

