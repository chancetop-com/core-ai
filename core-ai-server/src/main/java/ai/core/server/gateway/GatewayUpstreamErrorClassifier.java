package ai.core.server.gateway;

import ai.core.agent.CancellationException;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.llm.providers.LLMStreamException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPResponse;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Classifies upstream HTTP responses and transport exceptions into routing categories shared by
 * {@link GatewayLLMProvider} and {@link GatewayProxyService}, and decides whether a failure may
 * advance to the next candidate in a traffic-plane attempt plan.
 *
 * @author stephen
 */
final class GatewayUpstreamErrorClassifier {
    private static final Pattern STATUS_CODE = Pattern.compile("statusCode=(\\d{3})");
    private static final Pattern TRANSIENT_MESSAGE = Pattern.compile(
            "connection reset|connection refused|connect timed out|read timed out|timed out|timeout|"
                    + "unexpected end of stream|stream was reset|broken pipe|"
                    + "bad gateway|gateway timeout|service unavailable|temporarily unavailable|"
                    + "overloaded|rate limit|too many requests|insufficient balance|insufficient quota|"
                    + "billing hard limit|exceeded.*quota|quota.*exceeded|余额不足|额度不足|超时|服务不可用|限流",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> RATE_LIMIT_ONLY_KEYWORDS = Set.of("rate limit", "too many requests");

    static Classification classify(HTTPResponse response, List<String> quotaKeywords) {
        if (response == null) {
            return new Classification(Category.OUTAGE, null, false, false, null);
        }
        var statusCode = response.statusCode;
        var retryAfter = headerIgnoreCase(response.headers, "Retry-After");
        if (statusCode >= 200 && statusCode < 300) {
            return new Classification(Category.SUCCESS, statusCode, false, false, retryAfter);
        }
        var bodyText = response.body == null || response.body.length == 0
                ? ""
                : new String(response.body, StandardCharsets.UTF_8);
        if (statusCode == 404) return classifyNotFound(bodyText, retryAfter);
        var normalized = normalizedKeywords(quotaKeywords);
        var keywordMatched = matchesQuotaKeyword(bodyText, normalized);
        var balanceKeywordMatched = matchesTerminalBalanceKeyword(bodyText, normalized);
        return classifyStatus(statusCode, keywordMatched, balanceKeywordMatched, retryAfter);
    }

    static Classification classify(Throwable error, List<String> quotaKeywords) {
        if (error == null) {
            return new Classification(Category.CLIENT_ERROR, null, false, false, null);
        }
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof CancellationException || cause instanceof InterruptedException) {
                return new Classification(Category.CANCELLED, null, false, false, null);
            }
        }
        var normalized = normalizedKeywords(quotaKeywords);
        Integer statusCode = null;
        boolean keywordMatched = false;
        boolean balanceKeywordMatched = false;
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HTTPClientException httpClientException
                    && "INVALID_URL".equals(httpClientException.errorCode())) {
                return new Classification(Category.CLIENT_ERROR, null, false, false, null);
            }
            if (statusCode == null) {
                statusCode = statusCode(cause.getMessage());
            }
            if (!keywordMatched && matchesQuotaKeyword(cause.getMessage(), normalized)) {
                keywordMatched = true;
            }
            if (!balanceKeywordMatched && matchesTerminalBalanceKeyword(cause.getMessage(), normalized)) {
                balanceKeywordMatched = true;
            }
        }
        if (statusCode != null) {
            if (statusCode == 404) return classifyNotFound(notFoundBody(error), null);
            return classifyStatus(statusCode, keywordMatched, balanceKeywordMatched, null);
        }
        if (keywordMatched) {
            return new Classification(Category.QUOTA_OR_RATE_LIMIT, null, true, balanceKeywordMatched, null);
        }
        return classifyTransportFailure(error);
    }

    private static String notFoundBody(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HTTPClientException) {
                var message = cause.getMessage();
                if (message == null || !message.startsWith("invalid sse response, statusCode=404,")) return null;
                var start = message.indexOf(", body=");
                return start < 0 ? null : message.substring(start + ", body=".length());
            }
        }
        return null;
    }

    private static Classification classifyNotFound(String body, String retryAfter) {
        var category = isModelNotOpen(body) ? Category.MODEL_NOT_OPEN : Category.CLIENT_ERROR;
        return new Classification(category, 404, false, false, retryAfter);
    }

    private static boolean isModelNotOpen(String body) {
        if (!hasText(body)) return false;
        try {
            var root = GatewayJson.MAPPER.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(body);
            return "ModelNotOpen".equals(root.path("error").path("code").textValue());
        } catch (JsonProcessingException ignored) {
            return false;
        }
    }

    private static Classification classifyTransportFailure(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof LLMStreamException) {
                return transientMessage(cause.getMessage())
                        ? new Classification(Category.OUTAGE, null, false, false, null)
                        : new Classification(Category.CLIENT_ERROR, null, false, false, null);
            }
            if (cause instanceof HTTPClientException) {
                // no status means the request never completed: connect/read/DNS/TLS failure or a broken stream
                return new Classification(Category.OUTAGE, null, false, false, null);
            }
            if (cause instanceof SocketTimeoutException || cause instanceof InterruptedIOException
                    || cause instanceof IOException) {
                return new Classification(Category.OUTAGE, null, false, false, null);
            }
        }
        return transientMessage(error.getMessage())
                ? new Classification(Category.OUTAGE, null, false, false, null)
                : new Classification(Category.CLIENT_ERROR, null, false, false, null);
    }

    static boolean retryableLegacy(Throwable error) {
        if (error == null) return false;
        for (var cause = error; cause != null; cause = cause.getCause()) {
            // a cancelled run is user intent, never a provider failure
            if (cause instanceof CancellationException || cause instanceof InterruptedException) return false;
            if (cause instanceof LLMStreamException) return transientMessage(cause.getMessage());
            if (cause instanceof HTTPClientException httpClientException) {
                if ("INVALID_URL".equals(httpClientException.errorCode())) return false;
                var statusCode = statusCode(httpClientException.getMessage());
                if (statusCode != null) return legacyFailoverStatus(statusCode);
                // no status means the request never completed: connect/read failure or a broken stream
                return true;
            }
            if (cause instanceof SocketTimeoutException || cause instanceof InterruptedIOException) return true;
            if (cause instanceof IOException) return true;
        }
        return transientMessage(error.getMessage());
    }

    static boolean canAdvanceTo(PlannedAttempt current, PlannedAttempt next, Classification classification,
                                String overflowTrigger, GatewayTrafficPlane plane) {
        if (classification == null) return false;
        if (classification.category() == Category.MODEL_NOT_OPEN) {
            return sameModelOnAnotherProvider(current, next);
        }
        var isQuota = classification.isQuota();
        var isOutage = classification.isOutage();
        if (!isQuota && !isOutage) return false;
        if (!next.crossPoolOverflow()) return true;
        if (plane != GatewayTrafficPlane.EXTERNAL) return false;
        if (current.crossPoolOverflow()) return true;
        if (GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE.equals(overflowTrigger)) {
            return true;
        }
        return isQuota;
    }

    private static boolean sameModelOnAnotherProvider(PlannedAttempt current, PlannedAttempt next) {
        var from = GatewayModelFailover.providerKey(current.provider());
        var to = GatewayModelFailover.providerKey(next.provider());
        return hasText(current.pool()) && current.pool().equals(next.pool())
                && hasText(current.modelId()) && current.modelId().equals(next.modelId())
                && current.crossPoolOverflow() == next.crossPoolOverflow()
                && hasText(from) && hasText(to) && !from.equals(to);
    }

    static int nextEligibleAttemptIndex(List<PlannedAttempt> candidates, int currentIndex,
                                        Classification classification, String overflowTrigger,
                                        GatewayTrafficPlane plane) {
        var current = candidates.get(currentIndex);
        for (var nextIndex = currentIndex + 1; nextIndex < candidates.size(); nextIndex++) {
            if (canAdvanceTo(current, candidates.get(nextIndex), classification, overflowTrigger, plane)) {
                return nextIndex;
            }
        }
        return -1;
    }

    static String nextOverflowReason(PlannedAttempt next, Classification failure, String previousReason) {
        if (!next.crossPoolOverflow()) return null;
        return failure.category() == Category.MODEL_NOT_OPEN ? previousReason : crossPoolReason(failure);
    }

    /**
     * Why a failure justifies crossing pools, as a trace reason code. Null when the failure cannot lead to
     * an overflow attempt at all (auth, client, cancelled), so the attribute is never written speculatively.
     */
    static String crossPoolReason(Classification classification) {
        if (classification == null) return null;
        if (classification.isQuota()) {
            return Integer.valueOf(429).equals(classification.statusCode())
                    ? GatewayRoutingConstants.FALLBACK_REASON_QUOTA_429
                    : GatewayRoutingConstants.FALLBACK_REASON_QUOTA_BODY;
        }
        return classification.isOutage() ? GatewayRoutingConstants.FALLBACK_REASON_OUTAGE : null;
    }

    static String headerIgnoreCase(Map<String, String> headers, String name) {
        if (headers == null || headers.isEmpty() || !hasText(name)) return null;
        var direct = headers.get(name);
        if (direct != null) return direct;
        for (var entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static Classification classifyStatus(int statusCode, boolean keywordMatched,
                                                 boolean balanceKeywordMatched, String retryAfter) {
        if (statusCode == 429) {
            // plain 429 rate limiting stays 429 so clients can back off with Retry-After;
            // only a 429 with an explicit balance/quota exhaustion keyword and no Retry-After is terminal
            var terminal = !hasText(retryAfter) && balanceKeywordMatched;
            return new Classification(Category.QUOTA_OR_RATE_LIMIT, statusCode, keywordMatched, terminal, retryAfter);
        }
        if (statusCode == 402) {
            return new Classification(Category.QUOTA_OR_RATE_LIMIT, statusCode, keywordMatched, true, retryAfter);
        }
        if ((statusCode == 400 || statusCode == 403) && keywordMatched) {
            return new Classification(Category.QUOTA_OR_RATE_LIMIT, statusCode, true, true, retryAfter);
        }
        if (statusCode == 401 || statusCode == 403) {
            return new Classification(Category.AUTH_ERROR, statusCode, false, false, retryAfter);
        }
        if (statusCode == 408 || statusCode == 425 || statusCode >= 500) {
            return new Classification(Category.OUTAGE, statusCode, false, false, retryAfter);
        }
        return new Classification(Category.CLIENT_ERROR, statusCode, false, false, retryAfter);
    }

    private static boolean legacyFailoverStatus(int statusCode) {
        // 401/403 = this provider's credentials are broken; 402 = provider balance/quota is exhausted.
        // 400/404/413/422 are request/model specific, so switching models would waste a call.
        return statusCode == 401 || statusCode == 402 || statusCode == 403 || statusCode == 408 || statusCode == 425
                || statusCode == 429 || statusCode >= 500;
    }

    private static List<String> normalizedKeywords(List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return List.of();
        var normalized = new ArrayList<String>(keywords.size());
        for (var keyword : keywords) {
            if (hasText(keyword)) normalized.add(keyword.trim().toLowerCase(Locale.ROOT));
        }
        return normalized;
    }

    private static boolean matchesQuotaKeyword(String message, List<String> normalizedKeywords) {
        if (!hasText(message) || normalizedKeywords.isEmpty()) return false;
        var lower = message.toLowerCase(Locale.ROOT);
        for (var keyword : normalizedKeywords) {
            if (lower.contains(keyword)) return true;
        }
        return false;
    }

    private static boolean matchesTerminalBalanceKeyword(String message, List<String> normalizedKeywords) {
        if (!hasText(message) || normalizedKeywords.isEmpty()) return false;
        var lower = message.toLowerCase(Locale.ROOT);
        for (var keyword : normalizedKeywords) {
            if (!RATE_LIMIT_ONLY_KEYWORDS.contains(keyword) && lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static Integer statusCode(String message) {
        if (message == null) return null;
        var matcher = STATUS_CODE.matcher(message);
        return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
    }

    private static boolean transientMessage(String message) {
        return message != null && TRANSIENT_MESSAGE.matcher(message).find();
    }

    private GatewayUpstreamErrorClassifier() {
    }

    enum Category {
        SUCCESS,
        QUOTA_OR_RATE_LIMIT,
        AUTH_ERROR,
        MODEL_NOT_OPEN,
        CLIENT_ERROR,
        OUTAGE,
        CANCELLED
    }

    record Classification(Category category, Integer statusCode, boolean quotaKeywordMatched,
                          boolean terminalQuotaExhaustion, String retryAfter) {
        boolean isQuota() {
            return category == Category.QUOTA_OR_RATE_LIMIT;
        }

        boolean isOutage() {
            return category == Category.OUTAGE;
        }

        boolean isAuthError() {
            return category == Category.AUTH_ERROR;
        }

        boolean shouldRecordCooldown() {
            return category == Category.QUOTA_OR_RATE_LIMIT || category == Category.OUTAGE;
        }
    }
}
