package ai.core.server.apiuser;

import ai.core.server.domain.User;
import ai.core.server.trace.TraceAggregation;
import ai.core.server.trace.TraceQuery;
import ai.core.server.trace.TraceStore;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * Daily spending limit and daily token quota for all users. UTC day window, lazy reset.
 * Unconfigured users (no quota) are unrestricted; only configured users are checked and metered.
 * <p>
 * The amount spent is not metered here: it is the cost of the user's traces of the day, the same number the
 * admin analytics show, so it covers gateway calls and generated media as well. The trace database is a separate
 * one: while it is down the limit is not enforced, so nobody loses access over it.
 * <p>
 * The gateway, the CLI proxy, schedules, webhooks and workflows check the spending limit only. Their tokens never
 * counted as a reason to refuse them, so a token quota keeps not applying to them.
 * <p>
 * The refusal message stays below 80 characters, the CLI cuts longer ones.
 *
 * @author stephen
 */
public class ApiUserQuotaService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ApiUserQuotaService.class);
    private static final ZoneId UTC = ZoneId.of("UTC");

    /**
     * Whether the consumed counters belong to an earlier day. They stay in the store until the next
     * {@link #checkQuota}, so anything that displays them has to treat them as zero.
     */
    public static boolean windowResetDue(User user, ZonedDateTime now) {
        if (user.quotaWindowStart == null) return true;
        return !utcDate(user.quotaWindowStart).equals(utcDate(now));
    }

    private static LocalDate utcDate(ZonedDateTime time) {
        return time.withZoneSameInstant(UTC).toLocalDate();
    }

    private static boolean hasCostQuota(User user) {
        return user.quotaCostUsd != null && user.quotaCostUsd > 0;
    }

    @Inject
    UserStore userStore;
    @Inject
    TraceStore traceStore;

    public void checkQuota(String userId) {
        var user = userStore.get(userId).orElse(null);
        if (user == null) return;

        var now = ZonedDateTime.now();
        if (windowResetDue(user, now)) {
            userStore.resetQuota(userId, now);
            user.quotaConsumedInputTokens = 0L;
            user.quotaConsumedOutputTokens = 0L;
            user.quotaCostUsdAtReset = 0.0;
            user.quotaWindowStart = now;
        }
        checkCostQuota(user, now);
        if (user.quotaInputTokens != null && user.quotaInputTokens > 0) {
            long consumed = user.quotaConsumedInputTokens != null ? user.quotaConsumedInputTokens : 0L;
            if (consumed >= user.quotaInputTokens) {
                throw new QuotaExceededException("input quota exceeded");
            }
        }
        if (user.quotaOutputTokens != null && user.quotaOutputTokens > 0) {
            long consumed = user.quotaConsumedOutputTokens != null ? user.quotaConsumedOutputTokens : 0L;
            if (consumed >= user.quotaOutputTokens) {
                throw new QuotaExceededException("output quota exceeded");
            }
        }
    }

    public void checkCostQuota(String userId) {
        if (userId == null) return;
        userStore.get(userId).ifPresent(user -> checkCostQuota(user, ZonedDateTime.now()));
    }

    private void checkCostQuota(User user, ZonedDateTime now) {
        if (!hasCostQuota(user)) return;
        double spent;
        try {
            spent = costOfDay(user.id, now);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to read the cost of today, spending limit not checked, userId={}, error={}", user.id, e.getMessage());
            return;
        }
        if (user.quotaCostUsdAtReset != null && !windowResetDue(user, now)) spent -= user.quotaCostUsdAtReset;
        if (spent >= user.quotaCostUsd) {
            var limit = new DecimalFormat("0.00##", DecimalFormatSymbols.getInstance(Locale.ROOT)).format(user.quotaCostUsd);
            throw new QuotaExceededException("daily spending limit of $" + limit + " reached, resets at 00:00 UTC");
        }
    }

    private double costOfDay(String userId, ZonedDateTime now) {
        var query = new TraceQuery();
        query.userId = userId;
        query.startFrom = utcDate(now).atStartOfDay(UTC);
        var aggregation = new TraceAggregation();
        aggregation.query = query;
        var rows = traceStore.aggregate(aggregation);
        if (rows.isEmpty() || rows.getFirst().costUsd == null) return 0;
        return rows.getFirst().costUsd;
    }

    /**
     * Records token consumption per LLM call. Invoked synchronously from the ExecutionContext
     * tokenCostCallback (wired in SessionContextBuilder / AgentRunBuilder) and from the direct
     * LLM_CALL paths (AgentRunService / AgentRunTracer), so usage is attributed to the user whose
     * quota was checked — independent of trace span attribution.
     * Conditionally $inc only for users with a configured quota, so unconfigured users are untouched.
     * The window counter is lazily reset by {@link #checkQuota} on the next day boundary.
     * <p>
     * Metering is a side effect of a live turn: a database failure here must not abort the run.
     * The consumed-token counter can lag by one call when it is unavailable.
     */
    public void recordUsage(String userId, long inputTokens, long outputTokens) {
        if (userId == null) return;
        try {
            userStore.incrementQuotaUsage(userId, inputTokens, outputTokens);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to record quota usage, userId={}, inputTokens={}, outputTokens={}, error={}",
                userId, inputTokens, outputTokens, e.getMessage());
        }
    }

    /**
     * Manually resets the current quota window (admin action): consumed counters back to zero
     * and the window start moved to now, so the user immediately gets a fresh allowance.
     * The cost of the day stays what it is, the limit only counts what is spent from here on.
     * Targeted $set so a concurrent quota $inc is not overwritten (same pattern as the lazy
     * day-boundary reset in {@link #checkQuota}).
     */
    public void resetQuota(String userId) {
        var now = ZonedDateTime.now();
        var limited = userStore.get(userId).filter(ApiUserQuotaService::hasCostQuota).isPresent();
        userStore.resetQuota(userId, now, limited ? costOfDay(userId, now) : 0);
    }
}
