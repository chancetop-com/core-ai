package ai.core.server.apiuser;

import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ApiUserQuotaServiceTest {
    @Test
    void resetQuotaClearsConsumedCountersAndAdvancesWindow() {
        var store = mock(UserStore.class);
        var service = new ApiUserQuotaService();
        service.userStore = store;

        service.resetQuota("user-1");

        var captor = ArgumentCaptor.forClass(ZonedDateTime.class);
        verify(store).resetQuota(eq("user-1"), captor.capture(), eq(0.0));
        assertNotNull(captor.getValue());
    }

    @Test
    void checkQuotaLazilyResetsWindowWhenDayChanges() {
        var store = mock(UserStore.class);
        var service = new ApiUserQuotaService();
        service.userStore = store;

        var user = new User();
        user.id = "user-1";
        user.quotaInputTokens = 1_000L;
        user.quotaConsumedInputTokens = 1_000L;
        user.quotaWindowStart = ZonedDateTime.now().minusDays(1);
        when(store.get("user-1")).thenReturn(Optional.of(user));

        service.checkQuota("user-1");

        verify(store).resetQuota(eq("user-1"), any());
    }

    @Test
    void checkQuotaRejectsWhenConsumedAtLimit() {
        var store = mock(UserStore.class);
        var service = new ApiUserQuotaService();
        service.userStore = store;

        var user = new User();
        user.id = "user-1";
        user.quotaInputTokens = 1_000L;
        user.quotaConsumedInputTokens = 1_000L;
        user.quotaWindowStart = ZonedDateTime.now();
        when(store.get("user-1")).thenReturn(Optional.of(user));

        assertThrows(QuotaExceededException.class, () -> service.checkQuota("user-1"));
        verify(store, never()).resetQuota(any(), any());
    }

    @Test
    void checkQuotaLeavesTheWindowOpenWithinTheSameDay() {
        var store = mock(UserStore.class);
        var service = new ApiUserQuotaService();
        service.userStore = store;

        var user = new User();
        user.id = "user-1";
        user.quotaInputTokens = 1_000L;
        user.quotaConsumedInputTokens = 10L;
        user.quotaWindowStart = ZonedDateTime.now();
        when(store.get("user-1")).thenReturn(Optional.of(user));

        assertDoesNotThrow(() -> service.checkQuota("user-1"));
        assertEquals(10L, user.quotaConsumedInputTokens);
        verify(store, never()).resetQuota(any(), any());
    }

    @Test
    void recordUsageDoesNotAbortTheRunWhenTheStoreIsUnavailable() {
        var store = mock(UserStore.class);
        var service = new ApiUserQuotaService();
        service.userStore = store;
        doThrow(new IllegalStateException("connection refused"))
            .when(store).incrementQuotaUsage("user-1", 10L, 5L);

        assertDoesNotThrow(() -> service.recordUsage("user-1", 10L, 5L));
    }

    @Test
    void recordUsageForwardsUsageToTheStore() {
        var store = mock(UserStore.class);
        var service = new ApiUserQuotaService();
        service.userStore = store;

        service.recordUsage("user-1", 10L, 5L);

        verify(store).incrementQuotaUsage("user-1", 10L, 5L);
    }
}
