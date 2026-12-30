package ai.core.server.apiuser;

import ai.core.server.domain.User;
import ai.core.server.trace.TraceAggregateRow;
import ai.core.server.trace.TraceAggregation;
import ai.core.server.trace.TraceStore;
import ai.core.server.user.UserStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author Xander
 */
class ApiUserCostQuotaTest {
    private ApiUserQuotaService service;
    private User user;

    @BeforeEach
    void setUp() {
        service = new ApiUserQuotaService();
        service.userStore = mock(UserStore.class);
        service.traceStore = mock(TraceStore.class);
        user = new User();
        user.id = "user-1";
        user.quotaCostUsd = 5.0;
        user.quotaWindowStart = ZonedDateTime.now();
        when(service.userStore.get("user-1")).thenReturn(Optional.of(user));
    }

    @Test
    void refusesOnceTheCostOfTheDayReachesTheLimit() {
        spent(5.0);

        var error = assertThrows(QuotaExceededException.class, () -> service.checkCostQuota("user-1"));
        assertThrows(QuotaExceededException.class, () -> service.checkQuota("user-1"));

        assertEquals("daily spending limit of $5.00 reached, resets at 00:00 UTC", error.getMessage());
        assertTrue(error.getMessage().length() <= 80, "the CLI cuts longer messages");
    }

    @Test
    void allowsWhileTheCostOfTheDayIsBelowTheLimit() {
        spent(4.99);

        assertDoesNotThrow(() -> service.checkCostQuota("user-1"));
        assertDoesNotThrow(() -> service.checkQuota("user-1"));
    }

    @Test
    void countsTheTracesOfTheUserSinceMidnightUtc() {
        spent(0.0);

        service.checkCostQuota("user-1");

        var aggregation = ArgumentCaptor.forClass(TraceAggregation.class);
        verify(service.traceStore).aggregate(aggregation.capture());
        var query = aggregation.getValue().query;
        assertEquals("user-1", query.userId);
        var utc = ZoneId.of("UTC");
        assertEquals(ZonedDateTime.now(utc).toLocalDate().atStartOfDay(utc), query.startFrom);
    }

    @Test
    void doesNotReadTheTracesOfUsersWithoutALimit() {
        user.quotaCostUsd = 0.0;

        service.checkCostQuota("user-1");
        service.checkQuota("user-1");
        service.checkCostQuota(null);

        verifyNoInteractions(service.traceStore);
    }

    @Test
    void ignoresWhatWasSpentBeforeAResetOfTheSameDay() {
        user.quotaCostUsdAtReset = 6.0;
        spent(10.9);
        assertDoesNotThrow(() -> service.checkCostQuota("user-1"));

        spent(11.0);
        assertThrows(QuotaExceededException.class, () -> service.checkCostQuota("user-1"));
    }

    @Test
    void ignoresAResetOfAnEarlierDay() {
        user.quotaCostUsdAtReset = 6.0;
        user.quotaWindowStart = ZonedDateTime.now().minusDays(1);
        spent(5.5);

        assertThrows(QuotaExceededException.class, () -> service.checkCostQuota("user-1"));
        assertThrows(QuotaExceededException.class, () -> service.checkQuota("user-1"));
    }

    @Test
    void keepsWorkingWhileTheTraceDatabaseIsDown() {
        when(service.traceStore.aggregate(any())).thenThrow(new IllegalStateException("connection refused"));

        assertDoesNotThrow(() -> service.checkCostQuota("user-1"));
        assertDoesNotThrow(() -> service.checkQuota("user-1"));
    }

    @Test
    void tokenQuotaDoesNotApplyToGatewayCalls() {
        user.quotaInputTokens = 100L;
        user.quotaConsumedInputTokens = 100L;
        spent(0.0);

        assertDoesNotThrow(() -> service.checkCostQuota("user-1"));
        assertThrows(QuotaExceededException.class, () -> service.checkQuota("user-1"));
    }

    @Test
    void resetRemembersWhatWasAlreadySpent() {
        spent(5.25);

        service.resetQuota("user-1");

        verify(service.userStore).resetQuota(eq("user-1"), any(), eq(5.25));
    }

    @Test
    void theWindowFollowsTheUtcDay() {
        user.quotaWindowStart = ZonedDateTime.parse("2026-12-30T07:30:00+08:00");

        assertFalse(ApiUserQuotaService.windowResetDue(user, ZonedDateTime.parse("2026-12-29T23:59:00Z")));
        assertTrue(ApiUserQuotaService.windowResetDue(user, ZonedDateTime.parse("2026-12-30T00:01:00Z")));
    }

    private void spent(double costUsd) {
        var row = new TraceAggregateRow();
        row.costUsd = costUsd;
        when(service.traceStore.aggregate(any())).thenReturn(List.of(row));
    }
}
