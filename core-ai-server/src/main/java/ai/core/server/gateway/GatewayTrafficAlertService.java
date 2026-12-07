package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.NotificationCategory;
import ai.core.server.domain.NotificationType;
import ai.core.server.notification.NotificationService;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Administrator alerts for gateway routing events an operator has to act on: a provider credential that
 * stopped working, the first cross-pool overflow of an hour, and an overflow circuit breaker that opened.
 *
 * <p>Delivery reuses the in-app notification pipeline that cost alerts already use. Every alert carries a
 * dedupe key, so several pods observing the same condition produce one notification per administrator.
 * Alerting is a side channel: a failure here is logged and never propagates into the request path.
 *
 * @author stephen
 */
public class GatewayTrafficAlertService {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayTrafficAlertService.class);
    private static final String ADMIN_ROLE = "admin";
    private static final String UNKNOWN = "unknown";
    private static final DateTimeFormatter HOUR_BUCKET = DateTimeFormatter.ofPattern("yyyyMMddHH");

    private static String providerKey(PlannedAttempt attempt) {
        var key = GatewayModelFailover.providerKey(attempt.provider());
        return key == null ? UNKNOWN : key;
    }

    /** Operators read names; the id stays in the dedupe key because a renamed provider must not re-alert. */
    private static String providerLabel(PlannedAttempt attempt) {
        if (attempt == null) return UNKNOWN;
        var name = attempt.provider().name;
        if (name != null && !name.isBlank()) return name;
        return providerKey(attempt);
    }

    private static String poolLabel(PlannedAttempt attempt) {
        if (attempt == null) return UNKNOWN;
        var pool = attempt.pool();
        return pool == null || pool.isBlank() ? GatewayRoutingConstants.POOL_DEFAULT : pool;
    }

    private static String planeLabel(GatewayTrafficPlane plane) {
        return plane == null ? UNKNOWN : plane.wireName();
    }

    private static String hourBucket() {
        return ZonedDateTime.now(ZoneOffset.UTC).format(HOUR_BUCKET);
    }

    @Inject
    NotificationService notificationService;

    @Inject
    UserStore userStore;

    /**
     * A provider rejected our credentials (401/403 without a quota keyword). Switching pools cannot fix a
     * broken key, so the call fails as-is and the operator is told which provider and model to repair.
     */
    public void onAuthError(GatewayTrafficPlane plane, PlannedAttempt attempt, Integer statusCode, String endpoint) {
        var providerKey = attempt == null ? UNKNOWN : providerKey(attempt);
        var model = attempt == null ? UNKNOWN : attempt.modelId();
        // one alert per provider/model/hour: a broken key fails every request until an operator fixes it
        var dedupeKey = "gateway-auth-error:" + providerKey + ":" + model + ":" + hourBucket();
        var title = "Gateway credential rejected: " + (attempt == null ? UNKNOWN : providerLabel(attempt));
        var message = String.join("\n",
            "Upstream returned " + statusCode + " without a quota keyword, which is treated as an authentication failure.",
            "Plane: " + planeLabel(plane),
            "Pool: " + poolLabel(attempt),
            "Provider: " + (attempt == null ? UNKNOWN : providerLabel(attempt)) + " (" + providerKey + ")",
            "Model: " + model,
            "Endpoint: " + endpoint,
            "No pool switch was attempted: a rejected credential is a configuration problem, not a capacity one.");
        notifyAdmins(NotificationType.GATEWAY_AUTH_ERROR, title, message, dedupeKey);
    }

    /** The first cross-pool overflow inside the current hour, so an operator learns about spend before it grows. */
    public void onOverflowServed(GatewayTrafficPlane plane, PlannedAttempt attempt, String overflowReason) {
        var dedupeKey = "gateway-overflow:" + hourBucket();
        var title = "Gateway cross-pool overflow started";
        var message = String.join("\n",
            "An external request was served by an overflow pool because the primary pool could not serve it.",
            "Plane: " + planeLabel(plane),
            "Pool: " + poolLabel(attempt),
            "Provider: " + (attempt == null ? UNKNOWN : providerLabel(attempt)),
            "Model: " + (attempt == null ? UNKNOWN : attempt.modelId()),
            "Reason: " + (overflowReason == null ? UNKNOWN : overflowReason),
            "Overflow can be switched off from the gateway routing policy console.");
        notifyAdmins(NotificationType.GATEWAY_OVERFLOW, title, message, dedupeKey);
    }

    /** The breaker stopped overflow traffic, which means the overflow pool is rejecting overflow too. */
    public void onBreakerOpened(int consecutiveQuotaFailures, int openMinutes) {
        var dedupeKey = "gateway-breaker-open:" + hourBucket();
        var title = "Gateway overflow circuit breaker opened";
        var message = String.join("\n",
            "The overflow pool rejected " + consecutiveQuotaFailures + " consecutive quota-class requests.",
            "Cross-pool overflow is suspended for " + openMinutes + " minute(s) to protect agent capacity.",
            "External traffic now fails with the upstream status instead of crossing pools.");
        notifyAdmins(NotificationType.GATEWAY_BREAKER_OPEN, title, message, dedupeKey);
    }

    /**
     * Daily rollup of overflow activity for one UTC day. Skipped when nothing overflowed, so a quiet day
     * produces no notification.
     */
    public void sendDailySummary(String day, long overflowCount, List<String> reasonLines, boolean overflowEnabled) {
        if (overflowCount <= 0) return;
        var title = "Gateway overflow summary for " + day;
        var message = String.join("\n",
            "Cross-pool overflow calls: " + overflowCount,
            "Overflow currently enabled: " + (overflowEnabled ? "yes" : "no"),
            "",
            "By reason:",
            String.join("\n", reasonLines));
        notifyAdmins(NotificationType.GATEWAY_OVERFLOW, title, message, "gateway-overflow-daily:" + day);
    }

    private void notifyAdmins(NotificationType type, String title, String message, String dedupeKey) {
        if (userStore == null || notificationService == null) {
            // unwired instance: unit tests and the legacy constructor paths run without a notification pipeline
            LOGGER.debug("gateway alert not delivered, notification pipeline unavailable, type={}, title={}", type, title);
            return;
        }
        try {
            var admins = adminUserIds();
            if (admins.isEmpty()) {
                LOGGER.warn("gateway alert has no admin recipient, type={}, title={}", type, title);
                return;
            }
            for (var adminId : admins) {
                // the store's dedupe key makes a second pod observing the same condition a no-op
                notificationService.createIfAbsent(adminId, NotificationCategory.SYSTEM, type, title, message,
                    new NotificationService.CreateContext(null, null, dedupeKey));
            }
        } catch (RuntimeException e) {
            LOGGER.warn("failed to deliver gateway alert, type={}, title={}", type, title, e);
        }
    }

    private List<String> adminUserIds() {
        return userStore.listAll().stream()
            .filter(user -> ADMIN_ROLE.equals(user.role))
            .map(user -> user.id)
            .filter(id -> id != null && !id.isBlank())
            .toList();
    }
}
