package ai.core.server.apiuser;

import ai.core.api.server.apiuser.request.OutboundCallerHeaderRequest;
import ai.core.api.server.apiuser.request.UpdateApiUserConfigRequest;
import ai.core.server.domain.OutboundCallerHeaderConfig;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Idempotency of createApiUser: business systems may retry creation for the same merchant,
 * duplicates must collapse onto a single user document.
 *
 * @author stephen
 */
class ApiUserServiceTest {
    private final UserStore userStore;
    private final ApiUserService service;

    ApiUserServiceTest() {
        userStore = mock(UserStore.class);
        service = new ApiUserService();
        service.userStore = userStore;
    }

    @Test
    void repeatedCreateReturnsExistingUserWithoutInsert() {
        var existing = user("api:1", "owner-1", "merchant-1");
        when(userStore.findByOwnerAndExternalId("owner-1", "merchant-1")).thenReturn(Optional.of(existing));

        var result = service.createApiUser("owner-1", "merchant-1", "Merchant One", null);

        assertEquals("api:1", result.id);
        verify(userStore, never()).insert(any(User.class));
    }

    @Test
    void concurrentCreateWithSameKeyReturnsWinner() {
        var winner = user("api:2", "owner-1", "merchant-1");
        // both callers see no existing user, then one insert hits the unique index conflict,
        // the loser re-fetches and returns the winner
        var findCalls = new AtomicInteger();
        when(userStore.findByOwnerAndExternalId("owner-1", "merchant-1"))
            .thenAnswer(inv -> findCalls.getAndIncrement() == 0 ? Optional.empty() : Optional.of(winner));
        doThrow(new RuntimeException("duplicate key")).when(userStore).insert(any(User.class));

        var result = service.createApiUser("owner-1", "merchant-1", "Merchant One", null);

        assertEquals("api:2", result.id);
    }

    @Test
    void concurrentCreateWithoutWinnerPropagatesInsertError() {
        when(userStore.findByOwnerAndExternalId("owner-1", "merchant-1")).thenReturn(Optional.empty());

        doThrow(new RuntimeException("duplicate key")).when(userStore).insert(any(User.class));

        assertThrows(RuntimeException.class,
            () -> service.createApiUser("owner-1", "merchant-1", "Merchant One", null));
    }

    @Test
    void externalIdIsTrimmedBeforeLookup() {
        var existing = user("api:3", "owner-1", "merchant-1");
        when(userStore.findByOwnerAndExternalId("owner-1", "merchant-1")).thenReturn(Optional.of(existing));

        var result = service.createApiUser("owner-1", "  merchant-1  ", "Merchant One", null);

        assertEquals("api:3", result.id);
        verify(userStore, never()).insert(any(User.class));
    }

    @Test
    void blankExternalIdRejected() {
        assertThrows(RuntimeException.class,
            () -> service.createApiUser("owner-1", "   ", "Merchant One", null));
    }

    @Test
    void metadataStoredOnCreate() {
        when(userStore.findByOwnerAndExternalId("owner-1", "merchant-1")).thenReturn(Optional.empty());

        var result = service.createApiUser("owner-1", "merchant-1", "Merchant One",
                Map.of("store_id", " 888 ", "region", "us-east"));

        assertEquals("888", result.metadata.get("store_id"));
        assertEquals("us-east", result.metadata.get("region"));
    }

    @Test
    void emptyMetadataNotStored() {
        when(userStore.findByOwnerAndExternalId("owner-1", "merchant-1")).thenReturn(Optional.empty());

        var result = service.createApiUser("owner-1", "merchant-1", "Merchant One", Map.of());

        assertNull(result.metadata);
    }

    @Test
    void adminCanConfigureCallerHeadersOnManager() {
        var admin = new User();
        admin.id = "admin-1";
        admin.role = "admin";
        var manager = user("api:manager", null, null);
        manager.userType = "api";
        when(userStore.get("admin-1")).thenReturn(Optional.of(admin));
        when(userStore.get("api:manager")).thenReturn(Optional.of(manager));

        var request = new UpdateApiUserConfigRequest();
        var header = new OutboundCallerHeaderRequest();
        header.headerName = "X-MERCHANT-ID";
        header.valueSource = "external_id";
        request.outboundCallerHeaders = List.of(header);

        var result = service.updateConfigByAdmin("admin-1", "api:manager", request);

        assertEquals(1, result.outboundCallerHeaders.size());
        assertEquals("X-MERCHANT-ID", result.outboundCallerHeaders.getFirst().headerName);
    }

    @Test
    void adminConfigOnManagerRejectsSubUserFields() {
        var admin = new User();
        admin.id = "admin-1";
        admin.role = "admin";
        var manager = user("api:manager", null, null);
        manager.userType = "api";
        when(userStore.get("admin-1")).thenReturn(Optional.of(admin));
        when(userStore.get("api:manager")).thenReturn(Optional.of(manager));

        var request = new UpdateApiUserConfigRequest();
        request.permissions = List.of();

        assertThrows(BadRequestException.class,
            () -> service.updateConfigByAdmin("admin-1", "api:manager", request));
    }

    @Test
    void managerCannotConfigureCallerHeadersOnSubUser() {
        var subUser = user("api:sub", "api:manager", "merchant-1");
        subUser.userType = "api";
        when(userStore.get("api:sub")).thenReturn(Optional.of(subUser));

        var request = new UpdateApiUserConfigRequest();
        var header = new OutboundCallerHeaderRequest();
        header.headerName = "X-MERCHANT-ID";
        header.valueSource = "external_id";
        request.outboundCallerHeaders = List.of(header);

        assertThrows(BadRequestException.class,
            () -> service.updateConfig("api:manager", "api:sub", request));
    }

    @Test
    void onlyAnAdminCanLimitTheDailySpending() {
        var admin = new User();
        admin.id = "admin-1";
        admin.role = "admin";
        var subUser = user("api:sub", "api:manager", "merchant-1");
        subUser.userType = "api";
        when(userStore.get("admin-1")).thenReturn(Optional.of(admin));
        when(userStore.get("api:sub")).thenReturn(Optional.of(subUser));
        var request = new UpdateApiUserConfigRequest();
        request.costQuotaUsd = 2.5;

        assertThrows(BadRequestException.class,
            () -> service.updateConfig("api:manager", "api:sub", request));
        assertNull(subUser.quotaCostUsd);

        assertEquals(2.5, service.updateConfigByAdmin("admin-1", "api:sub", request).quotaCostUsd);
        for (var invalid : List.of(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            request.costQuotaUsd = invalid;
            assertThrows(BadRequestException.class,
                () -> service.updateConfigByAdmin("admin-1", "api:sub", request));
        }
    }

    @Test
    void limitingTheSpendingOfAManagerKeepsItsCallerHeaders() {
        var admin = new User();
        admin.id = "admin-1";
        admin.role = "admin";
        var manager = user("api:manager", null, null);
        manager.userType = "api";
        manager.outboundCallerHeaders = List.of(new OutboundCallerHeaderConfig());
        when(userStore.get("admin-1")).thenReturn(Optional.of(admin));
        when(userStore.get("api:manager")).thenReturn(Optional.of(manager));
        var request = new UpdateApiUserConfigRequest();
        request.costQuotaUsd = 20.0;

        var result = service.updateConfigByAdmin("admin-1", "api:manager", request);

        assertEquals(20.0, result.quotaCostUsd);
        assertEquals(1, result.outboundCallerHeaders.size());
    }

    private User user(String id, String ownerId, String externalId) {
        var user = new User();
        user.id = id;
        user.ownerId = ownerId;
        user.externalId = externalId;
        return user;
    }
}
