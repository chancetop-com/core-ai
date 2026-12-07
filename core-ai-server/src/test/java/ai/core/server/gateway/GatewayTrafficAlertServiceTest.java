package ai.core.server.gateway;

import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.NotificationCategory;
import ai.core.server.domain.NotificationType;
import ai.core.server.domain.User;
import ai.core.server.notification.NotificationService;
import ai.core.server.user.UserStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Gateway administrator alerts: recipient selection, dedupe keys and the no-op path when the notification
 * pipeline is not wired.
 *
 * @author stephen
 */
class GatewayTrafficAlertServiceTest {
    private static User user(String id, String role) {
        var user = new User();
        user.id = id;
        user.role = role;
        return user;
    }

    private static PlannedAttempt attempt() {
        var provider = new GatewayProviderConfig();
        provider.id = "provider-1";
        provider.name = "deepseek-neolink";
        return new PlannedAttempt(provider, "deepseek-chat", "deepseek-chat", null, "coding", false, AttemptStage.PRIMARY_POOL);
    }

    private final NotificationService notificationService = mock(NotificationService.class);
    private final UserStore userStore = mock(UserStore.class);
    private final GatewayTrafficAlertService service = new GatewayTrafficAlertService();

    GatewayTrafficAlertServiceTest() {
        service.notificationService = notificationService;
        service.userStore = userStore;
    }

    private void admins() {
        when(userStore.listAll()).thenReturn(List.of(user("admin-1", "admin"), user("user-1", "user")));
    }

    @Test
    void authErrorAlertsEveryAdministratorAndNamesTheProvider() {
        admins();

        service.onAuthError(GatewayTrafficPlane.EXTERNAL, attempt(), 401, "chat.completions");

        var message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).createIfAbsent(eq("admin-1"), eq(NotificationCategory.SYSTEM),
                eq(NotificationType.GATEWAY_AUTH_ERROR), anyString(), message.capture(), any());
        assertTrue(message.getValue().contains("deepseek-neolink"), message.getValue());
        assertTrue(message.getValue().contains("401"), message.getValue());
        assertTrue(message.getValue().contains("No pool switch was attempted"), message.getValue());
        verify(notificationService, never()).createIfAbsent(eq("user-1"), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void authErrorDedupeKeyIsStableWithinTheHourAndScopedToProviderAndModel() {
        admins();

        service.onAuthError(GatewayTrafficPlane.EXTERNAL, attempt(), 401, "chat.completions");
        service.onAuthError(GatewayTrafficPlane.EXTERNAL, attempt(), 401, "chat.completions");

        var context = ArgumentCaptor.forClass(NotificationService.CreateContext.class);
        verify(notificationService, times(2)).createIfAbsent(eq("admin-1"), any(), any(), anyString(), anyString(), context.capture());
        var first = context.getAllValues().get(0).dedupeKey();
        var second = context.getAllValues().get(1).dedupeKey();
        assertEquals(first, second);
        assertTrue(first.startsWith("gateway-auth-error:provider-1:deepseek-chat:"), first);
    }

    @Test
    void overflowServedAlertCarriesPoolModelAndReason() {
        admins();
        var overflow = new PlannedAttempt(attempt().provider(), "gpt-5", "gpt-5", null, "official", true,
                AttemptStage.CROSS_POOL_OVERFLOW);

        service.onOverflowServed(GatewayTrafficPlane.EXTERNAL, overflow, "quota_429");

        var message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).createIfAbsent(eq("admin-1"), eq(NotificationCategory.SYSTEM),
                eq(NotificationType.GATEWAY_OVERFLOW), anyString(), message.capture(), any());
        assertTrue(message.getValue().contains("official"), message.getValue());
        assertTrue(message.getValue().contains("quota_429"), message.getValue());
    }

    @Test
    void breakerOpenedAlertReportsCountAndWindow() {
        admins();

        service.onBreakerOpened(3, 2);

        var message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).createIfAbsent(eq("admin-1"), eq(NotificationCategory.SYSTEM),
                eq(NotificationType.GATEWAY_BREAKER_OPEN), anyString(), message.capture(), any());
        assertTrue(message.getValue().contains("3"), message.getValue());
        assertTrue(message.getValue().contains("2 minute"), message.getValue());
    }

    @Test
    void dailySummaryIsSkippedWhenNothingOverflowed() {
        admins();

        service.sendDailySummary("2026-12-06", 0, List.of(), true);

        verify(notificationService, never()).createIfAbsent(anyString(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void dailySummaryListsReasonsAndUsesADayScopedDedupeKey() {
        admins();

        service.sendDailySummary("2026-12-06", 7, List.of("- quota_429: 5", "- outage: 2"), true);

        var context = ArgumentCaptor.forClass(NotificationService.CreateContext.class);
        var message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).createIfAbsent(eq("admin-1"), eq(NotificationCategory.SYSTEM),
                eq(NotificationType.GATEWAY_OVERFLOW), anyString(), message.capture(), context.capture());
        assertEquals("gateway-overflow-daily:2026-12-06", context.getValue().dedupeKey());
        assertTrue(message.getValue().contains("- quota_429: 5"), message.getValue());
        assertTrue(message.getValue().contains("Overflow currently enabled: yes"), message.getValue());
    }

    @Test
    void noAdministratorMeansNoNotificationAndNoFailure() {
        when(userStore.listAll()).thenReturn(List.of(user("user-1", "user")));

        service.onBreakerOpened(3, 2);

        verify(notificationService, never()).createIfAbsent(anyString(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void unwiredServiceIsANoOp() {
        var unwired = new GatewayTrafficAlertService();

        unwired.onBreakerOpened(3, 2);
        unwired.onOverflowServed(GatewayTrafficPlane.EXTERNAL, attempt(), "quota_429");
        unwired.onAuthError(GatewayTrafficPlane.EXTERNAL, attempt(), 403, "chat.completions");

        verify(notificationService, never()).createIfAbsent(anyString(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void notificationFailureNeverPropagates() {
        when(userStore.listAll()).thenReturn(List.of(user("admin-1", "admin")));
        when(notificationService.createIfAbsent(anyString(), any(), any(), anyString(), anyString(), any()))
                .thenThrow(new IllegalStateException("store down"));

        service.onBreakerOpened(3, 2);
    }
}
