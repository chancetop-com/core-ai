package ai.core.server.web.foryou;

import ai.core.server.trace.AnalyticsStatsStore;
import ai.core.server.trace.TraceDailyStatsStore;
import ai.core.server.trace.TraceDailyUsageRow;
import ai.core.server.trace.TraceStatsRow;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.TraceTrendRow;
import ai.core.server.trace.domain.Trace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class ForYouServiceTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);

    private static ZonedDateTime utc(LocalDate date) {
        return date.atStartOfDay(ZoneId.of("UTC"));
    }

    private static Trace trace(LocalDate date, String model, long input, long output, double cost) {
        var trace = new Trace();
        trace.startedAt = utc(date).plusSeconds(1);
        trace.model = model;
        trace.inputTokens = input;
        trace.outputTokens = output;
        trace.cachedTokens = input / 2;
        trace.costUsd = cost;
        return trace;
    }

    private static Trace trace(String model, long input, long output, double cost) {
        return trace(TODAY, model, input, output, cost);
    }

    private static TraceStatsRow stats(String model, long calls, long input, long output, double cost) {
        var row = new TraceStatsRow();
        row.key = model;
        row.callCount = calls;
        row.inputTokens = input;
        row.outputTokens = output;
        row.cachedTokens = input / 2;
        row.costUsd = cost;
        return row;
    }

    private static TraceDailyUsageRow day(LocalDate date, long input, long output, double cost) {
        var row = new TraceDailyUsageRow();
        row.date = utc(date);
        row.inputTokens = input;
        row.outputTokens = output;
        row.totalTokens = input + output;
        row.cachedTokens = input / 2;
        row.costUsd = cost;
        return row;
    }

    private static TraceTrendRow hourRow(LocalDate date, int hour, long input, long output, double cost) {
        var row = new TraceTrendRow();
        row.bucket = utc(date).plusHours(hour);
        row.inputTokens = input;
        row.outputTokens = output;
        row.cachedTokens = input / 2;
        row.costUsd = cost;
        row.callCount = 1L;
        return row;
    }

    private final ForYouService service = new ForYouService();

    @BeforeEach
    void setUp() {
        service.traceStore = mock(TraceStore.class);
        service.dailyStatsStore = mock(TraceDailyStatsStore.class);
        service.analyticsStatsStore = mock(AnalyticsStatsStore.class);
    }

    @Test
    void mergesStoredDaysWithTodayPerModelAndMatchesTheTotals() {
        var from = TODAY.minusDays(6);
        when(service.dailyStatsStore.dailyUsage(eq("u1"), any(), any())).thenReturn(List.of(day(from, 1300, 130, 0.13)));
        when(service.analyticsStatsStore.modelUsage("u1", utc(from), utc(TODAY.minusDays(1))))
            .thenReturn(List.of(stats("small", 1, 300, 30, 0.03), stats("large", 4, 1000, 100, 0.1)));
        when(service.traceStore.list(any())).thenReturn(List.of(
            trace("large", 200, 20, 0.02), trace("small", 5000, 10, 0.5), trace(null, 40, 4, 0)));

        var data = service.tokenUsage("u1", null, from.toString(), TODAY.toString());

        assertEquals(List.of("small", "large", "unknown"), data.models.stream().map(item -> item.model).toList());
        var large = data.models.get(1);
        assertEquals(5, large.callCount);
        assertEquals(1200, large.inputTokens);
        assertEquals(120, large.outputTokens);
        assertEquals(1320, large.totalTokens);
        assertEquals(600, large.cachedTokens);
        assertEquals(0.12, large.costUsd, 0.00001);
        assertEquals(data.totalTokens, data.models.stream().mapToLong(item -> item.totalTokens).sum());
        assertEquals(data.totalCachedTokens, data.models.stream().mapToLong(item -> item.cachedTokens).sum());
    }

    @Test
    void aPastRangeNeverReadsLiveTraces() {
        var day = TODAY.minusDays(3);
        when(service.dailyStatsStore.dailyUsage(any(), any(), any())).thenReturn(List.of());
        when(service.analyticsStatsStore.modelUsage("u1", utc(day), utc(day))).thenReturn(List.of(stats("m", 1, 10, 1, 0)));

        assertEquals(1, service.tokenUsage("u1", null, day.toString(), day.toString()).models.size());
        verify(service.traceStore, never()).list(any());
    }

    @Test
    void modelsWithoutAnyUsageAreLeftOut() {
        when(service.traceStore.list(any())).thenReturn(List.of(trace("failed", 0, 0, 0)));

        assertTrue(service.tokenUsage("u1", null, TODAY.toString(), TODAY.toString()).models.isEmpty());
        verify(service.analyticsStatsStore, never()).modelUsage(any(), any(), any());
    }

    @Test
    void yesterdayRangeCoversOnlyYesterdayWithHourlyBreakdownAndNeverReadsLiveTraces() {
        service.clock = Clock.fixed(Instant.parse("2026-12-25T10:07:00Z"), ZoneOffset.UTC);
        var yesterday = LocalDate.of(2026, 12, 24);
        var today = LocalDate.of(2026, 12, 25);
        when(service.dailyStatsStore.dailyUsage("u1", utc(yesterday), utc(yesterday)))
            .thenReturn(List.of(day(yesterday, 2000, 300, 0.25)));
        when(service.analyticsStatsStore.modelUsage("u1", utc(yesterday), utc(yesterday)))
            .thenReturn(List.of(stats("m", 2, 2000, 300, 0.25)));
        when(service.traceStore.userHourlyTrend("u1", utc(yesterday), utc(today)))
            .thenReturn(List.of(hourRow(yesterday, 14, 2000, 300, 0.25)));

        var data = service.tokenUsage("u1", "yesterday", null, null);

        assertEquals(List.of("2026-12-24"), data.daily.stream().map(item -> item.date).toList());
        assertEquals(2300, data.totalTokens);
        assertEquals(0.25, data.totalCostUsd, 0.00001);
        assertEquals(24, data.hourly.size());
        assertEquals("2026-12-24T00:00:00Z", data.hourly.get(0).hour);
        assertEquals("2026-12-24T23:00:00Z", data.hourly.get(23).hour);
        assertEquals(0, data.hourly.get(0).totalTokens);
        assertEquals(2300, data.hourly.get(14).totalTokens);
        assertEquals(0.25, data.hourly.get(14).costUsd, 0.00001);
        verify(service.traceStore, never()).list(any());
    }

    @Test
    void archivedSingleDayOmitsHourlyWhenRawTracesAreGone() {
        service.clock = Clock.fixed(Instant.parse("2026-12-25T10:07:00Z"), ZoneOffset.UTC);
        var oldDay = LocalDate.of(2026, 10, 1);
        when(service.dailyStatsStore.dailyUsage("u1", utc(oldDay), utc(oldDay)))
            .thenReturn(List.of(day(oldDay, 5000, 500, 0.40)));
        when(service.analyticsStatsStore.modelUsage("u1", utc(oldDay), utc(oldDay))).thenReturn(List.of());
        when(service.traceStore.userHourlyTrend("u1", utc(oldDay), utc(oldDay.plusDays(1)))).thenReturn(List.of());

        var data = service.tokenUsage("u1", null, oldDay.toString(), oldDay.toString());

        assertEquals(5500, data.totalTokens);
        assertTrue(data.hourly.isEmpty());
    }

    @Test
    void yesterdayRangeReturnsZeroEntryAnd24ZeroHoursWhenUnused() {
        service.clock = Clock.fixed(Instant.parse("2026-12-25T10:07:00Z"), ZoneOffset.UTC);
        var yesterday = LocalDate.of(2026, 12, 24);
        var today = LocalDate.of(2026, 12, 25);
        when(service.dailyStatsStore.dailyUsage("u1", utc(yesterday), utc(yesterday))).thenReturn(List.of());
        when(service.analyticsStatsStore.modelUsage("u1", utc(yesterday), utc(yesterday))).thenReturn(List.of());
        when(service.traceStore.userHourlyTrend("u1", utc(yesterday), utc(today))).thenReturn(List.of());

        var data = service.tokenUsage("u1", "yesterday", null, null);

        assertEquals(0, data.totalTokens);
        assertEquals(0.0, data.totalCostUsd, 0.00001);
        assertEquals(1, data.daily.size());
        assertEquals("2026-12-24", data.daily.get(0).date);
        assertEquals(0, data.daily.get(0).totalTokens);
        assertEquals(0.0, data.daily.get(0).costUsd, 0.00001);
        assertEquals(24, data.hourly.size());
        assertEquals(0, data.hourly.get(0).totalTokens);
        assertEquals(0, data.hourly.get(23).totalTokens);
    }

    @Test
    void sevenDayRangeSpansSevenDaysIncludingTodayAndZeroFillsUnusedDays() {
        service.clock = Clock.fixed(Instant.parse("2026-12-25T10:07:00Z"), ZoneOffset.UTC);
        var from = LocalDate.of(2026, 12, 19);
        var yesterday = LocalDate.of(2026, 12, 24);
        var today = LocalDate.of(2026, 12, 25);
        when(service.dailyStatsStore.dailyUsage("u1", utc(from), utc(yesterday)))
            .thenReturn(List.of(day(yesterday, 200_000, 1000, 0.30)));
        when(service.analyticsStatsStore.modelUsage("u1", utc(from), utc(yesterday))).thenReturn(List.of());
        when(service.traceStore.list(any())).thenReturn(List.of(trace(today, "m", 300_000, 700, 0.11)));

        var data = service.tokenUsage("u1", "7d", null, null);

        assertEquals(
            List.of("2026-12-19", "2026-12-20", "2026-12-21", "2026-12-22", "2026-12-23", "2026-12-24", "2026-12-25"),
            data.daily.stream().map(item -> item.date).toList()
        );
        for (int i = 0; i < 5; i++) {
            assertEquals(0, data.daily.get(i).totalTokens);
            assertEquals(0.0, data.daily.get(i).costUsd, 0.00001);
        }
        assertEquals(201_000, data.daily.get(5).totalTokens);
        assertEquals(300_700, data.daily.get(6).totalTokens);
        assertEquals(501_700, data.totalTokens);
        assertEquals(0.41, data.totalCostUsd, 0.00001);
        assertTrue(data.hourly.isEmpty());
        verify(service.traceStore).list(argThat(q -> utc(today).equals(q.startFrom) && utc(today.plusDays(1)).equals(q.startBefore)));
        verify(service.traceStore, never()).userHourlyTrend(any(), any(), any());
    }

    @Test
    void thirtyDayRangeSpansThirtyDaysIncludingTodayAndZeroFillsUnusedDays() {
        service.clock = Clock.fixed(Instant.parse("2026-12-25T10:07:00Z"), ZoneOffset.UTC);
        var from = LocalDate.of(2026, 11, 26);
        var yesterday = LocalDate.of(2026, 12, 24);
        var dec16 = LocalDate.of(2026, 12, 16);
        when(service.dailyStatsStore.dailyUsage("u1", utc(from), utc(yesterday)))
            .thenReturn(List.of(day(dec16, 1000, 100, 0.01)));
        when(service.analyticsStatsStore.modelUsage("u1", utc(from), utc(yesterday))).thenReturn(List.of());
        when(service.traceStore.list(any())).thenReturn(List.of());

        var data = service.tokenUsage("u1", "30d", null, null);

        assertEquals(30, data.daily.size());
        assertEquals("2026-11-26", data.daily.get(0).date);
        assertEquals("2026-12-25", data.daily.get(29).date);
        assertEquals(0, data.daily.get(0).totalTokens);
        assertEquals(1100, data.daily.get(20).totalTokens);
        assertEquals("2026-12-16", data.daily.get(20).date);
        assertEquals(0, data.daily.get(29).totalTokens);
    }

    @Test
    void todayRangeReadsOnlyLiveTracesAndPopulatesHourlyBuckets() {
        service.clock = Clock.fixed(Instant.parse("2026-12-25T10:07:00Z"), ZoneOffset.UTC);
        var today = LocalDate.of(2026, 12, 25);
        var morningTrace = trace(today, "m", 1000, 200, 0.05);
        morningTrace.startedAt = utc(today).plusHours(9).plusMinutes(15);
        when(service.traceStore.list(any())).thenReturn(List.of(morningTrace));

        var data = service.tokenUsage("u1", "today", null, null);

        assertEquals(List.of("2026-12-25"), data.daily.stream().map(item -> item.date).toList());
        assertEquals(24, data.hourly.size());
        assertEquals(1200, data.hourly.get(9).totalTokens);
        assertEquals(0.05, data.hourly.get(9).costUsd, 0.00001);
        assertEquals(0, data.hourly.get(0).totalTokens);
        verify(service.dailyStatsStore, never()).dailyUsage(any(), any(), any());
        verify(service.analyticsStatsStore, never()).modelUsage(any(), any(), any());
        verify(service.traceStore, never()).userHourlyTrend(any(), any(), any());
    }

    @Test
    void reversedCustomRangeReturnsEmptyWithoutQueryingStores() {
        service.clock = Clock.fixed(Instant.parse("2026-12-25T10:07:00Z"), ZoneOffset.UTC);

        var data = service.tokenUsage("u1", null, "2026-12-25", "2026-12-20");

        assertTrue(data.daily.isEmpty());
        assertTrue(data.models.isEmpty());
        assertEquals(0, data.totalTokens);
        verify(service.traceStore, never()).list(any());
        verify(service.dailyStatsStore, never()).dailyUsage(any(), any(), any());
        verify(service.analyticsStatsStore, never()).modelUsage(any(), any(), any());
    }
}
