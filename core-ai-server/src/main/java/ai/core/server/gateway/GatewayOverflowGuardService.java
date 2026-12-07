package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayOverflowBreakerStateView;
import ai.core.api.server.gateway.GatewayOverflowReasonCountView;
import ai.core.api.server.gateway.GatewayOverflowStatsRequest;
import ai.core.api.server.gateway.GatewayOverflowStatsView;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.api.server.gateway.GatewayRoutingPolicyView;
import ai.core.server.domain.GatewayPlaneRule;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import ai.core.server.trace.CrossPoolOverflowStats;
import ai.core.server.trace.TraceStore;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Observability and emergency control for cross-pool overflow: how much overflow happened recently, why,
 * and a one-click way to stop it without touching the rest of the routing policy.
 *
 * @author stephen
 */
public class GatewayOverflowGuardService {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayOverflowGuardService.class);
    private static final int DEFAULT_WINDOW_MINUTES = 60;
    private static final int MAX_WINDOW_MINUTES = 24 * 60;
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private static boolean externalRuleAllowsOverflow(GatewayRoutingPolicyConfig policy) {
        var rule = externalRule(policy);
        return Boolean.TRUE.equals(rule.overflowEnabled) && !rule.overflowPools.isEmpty();
    }

    private static GatewayPlaneRule externalRule(GatewayRoutingPolicyConfig policy) {
        if (policy == null || policy.planes == null) return new GatewayPlaneRule();
        return policy.planes.stream()
                .filter(rule -> rule != null && GatewayRoutingConstants.PLANE_EXTERNAL.equals(rule.plane))
                .findFirst()
                .orElseGet(GatewayPlaneRule::new);
    }

    private static int windowMinutes(GatewayOverflowStatsRequest request) {
        var requested = request == null || request.windowMinutes == null ? DEFAULT_WINDOW_MINUTES : request.windowMinutes;
        if (requested <= 0) throw new BadRequestException("windowMinutes must be positive");
        return Math.min(requested, MAX_WINDOW_MINUTES);
    }

    private static GatewayOverflowReasonCountView toReasonView(CrossPoolOverflowStats.ReasonCount reasonCount) {
        var view = new GatewayOverflowReasonCountView();
        view.reason = reasonCount.reason();
        view.count = reasonCount.count();
        return view;
    }

    private static GatewayOverflowBreakerStateView toBreakerView(GatewayOverflowCircuitBreaker.Snapshot snapshot) {
        if (snapshot == null) return null;
        var view = new GatewayOverflowBreakerStateView();
        view.state = snapshot.state();
        view.consecutiveQuotaFailures = snapshot.consecutiveQuotaFailures();
        view.threshold = snapshot.threshold();
        view.openMinutes = snapshot.openMinutes();
        return view;
    }

    /** The UTC day that just ended, as the start of the [from, to) window the daily summary reports on. */
    static ZonedDateTime previousUtcDayStart() {
        return ZonedDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.DAYS).minusDays(1);
    }

    @Inject
    GatewayRoutingPolicyService routingPolicyService;

    @Inject
    GatewayOverflowCircuitBreaker overflowCircuitBreaker;

    @Inject
    TraceStore traceStore;

    @Inject
    UserStore userStore;

    public GatewayOverflowStatsView stats(GatewayOverflowStatsRequest request, String userId) {
        GatewayAdminGuard.requireAdmin(userStore, userId);
        var windowMinutes = windowMinutes(request);
        var now = ZonedDateTime.now(ZoneOffset.UTC);
        var from = now.minusMinutes(windowMinutes);
        var policy = routingPolicyService.get();
        var stats = traceStore.crossPoolOverflowStats(from, now);

        var view = new GatewayOverflowStatsView();
        view.windowMinutes = windowMinutes;
        view.overflowCount = stats.count();
        view.byReason = stats.byReason().stream().map(GatewayOverflowGuardService::toReasonView).toList();
        view.lastOverflowAt = stats.lastOverflowAt() == null ? null : TIMESTAMP.format(stats.lastOverflowAt());
        view.overflowEnabled = externalRuleAllowsOverflow(policy);
        view.circuitBreaker = toBreakerView(overflowCircuitBreaker.snapshot(policy));
        return view;
    }

    /**
     * Stops the EXTERNAL plane from crossing pools. Everything else — the primary pool, the AGENT plane,
     * missing-model policy — stays as configured, so re-enabling later is a single field change.
     */
    public GatewayRoutingPolicyView disableOverflow(String userId) {
        GatewayAdminGuard.requireAdmin(userStore, userId);
        var policy = routingPolicyService.get();
        var planes = new ArrayList<GatewayPlaneRule>(policy.planes == null ? List.of() : policy.planes);
        var changed = false;
        for (int i = 0; i < planes.size(); i++) {
            var rule = planes.get(i);
            if (rule == null || !GatewayRoutingConstants.PLANE_EXTERNAL.equals(rule.plane)) continue;
            if (!Boolean.TRUE.equals(rule.overflowEnabled)) continue;
            var copy = new GatewayPlaneRule();
            copy.plane = rule.plane;
            copy.primaryPools = rule.primaryPools;
            copy.overflowEnabled = Boolean.FALSE;
            copy.overflowPools = rule.overflowPools;
            copy.overflowTrigger = rule.overflowTrigger;
            copy.missingModelPolicy = rule.missingModelPolicy;
            copy.messagesFallbackModelId = rule.messagesFallbackModelId;
            copy.defaultChatModelId = rule.defaultChatModelId;
            planes.set(i, copy);
            changed = true;
        }
        if (!changed) {
            LOGGER.info("gateway overflow already disabled, nothing to change");
            return routingPolicyService.get(userId);
        }
        var updated = new GatewayRoutingPolicyConfig();
        updated.enabled = policy.enabled;
        updated.scopedEndpoints = policy.scopedEndpoints;
        updated.planes = planes;
        updated.quotaErrorKeywords = policy.quotaErrorKeywords;
        updated.overflowCircuitBreaker = policy.overflowCircuitBreaker;
        var saved = routingPolicyService.saveNormalized(updated);
        LOGGER.warn("gateway cross-pool overflow disabled by administrator, userId={}, overflowPools retained={}",
                userId, externalRule(saved).overflowPools);
        return routingPolicyService.get(userId);
    }

    /** Overflow activity for one UTC day, used by the daily summary job. */
    public CrossPoolOverflowStats dailyStats(ZonedDateTime from, ZonedDateTime to) {
        return traceStore.crossPoolOverflowStats(from, to);
    }

    public boolean externalOverflowEnabled() {
        return externalRuleAllowsOverflow(routingPolicyService.get());
    }
}
