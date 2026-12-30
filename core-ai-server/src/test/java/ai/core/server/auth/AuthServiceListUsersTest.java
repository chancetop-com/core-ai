package ai.core.server.auth;

import ai.core.api.server.auth.ListUsersResponse;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuthServiceListUsersTest {
    private AuthService service;

    @BeforeEach
    void setUp() {
        service = new AuthService();
        service.userStore = mock(UserStore.class);
        var admin = new User();
        admin.id = "admin@example.com";
        admin.role = "admin";
        when(service.userStore.get(admin.id)).thenReturn(Optional.of(admin));
    }

    @Test
    void showsTheTokensConsumedToday() {
        var view = list(user(ZonedDateTime.now()));

        assertEquals(700L, view.quotaConsumedInputTokens);
        assertEquals(30L, view.quotaConsumedOutputTokens);
        assertEquals(1_000L, view.inputTokenQuota);
        assertEquals(5.0, view.costQuotaUsd);
        assertEquals(1.5, view.costUsdAtReset);
    }

    @Test
    void showsNothingConsumedWhenTheCountersAreFromAnEarlierDay() {
        var view = list(user(ZonedDateTime.now().minusDays(1)));

        assertEquals(0L, view.quotaConsumedInputTokens);
        assertEquals(0L, view.quotaConsumedOutputTokens);
        assertEquals(1_000L, view.inputTokenQuota);
        assertEquals(5.0, view.costQuotaUsd);
        assertEquals(0.0, view.costUsdAtReset);
    }

    private ListUsersResponse.UserStatusView list(User user) {
        when(service.userStore.listInternalAndApiUsers()).thenReturn(List.of(user));
        return service.listUsers("admin@example.com").users.getFirst();
    }

    private User user(ZonedDateTime windowStart) {
        var user = new User();
        user.id = "user@example.com";
        user.quotaInputTokens = 1_000L;
        user.quotaConsumedInputTokens = 700L;
        user.quotaConsumedOutputTokens = 30L;
        user.quotaCostUsd = 5.0;
        user.quotaCostUsdAtReset = 1.5;
        user.quotaWindowStart = windowStart;
        return user;
    }
}
