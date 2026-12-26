package ai.core.llm.providers;

import ai.core.utils.JsonUtil;
import core.framework.http.HTTPClientException;

import java.util.Map;
import java.util.Set;

/**
 * What a failed ChatGPT plan request means. The endpoint reports refusals as an HTTP status with an
 * error object, as a bare {@code {"detail": ...}} before the request is admitted, or as a failed
 * response inside the stream.
 * See https://developers.openai.com/siwc/token-sharing-open-source/errors-and-recovery
 *
 * @author xander
 */
record ChatGptPlanFailure(Integer status, String code, String detail) {
    static final String USAGE_URL = "https://chatgpt.com/settings/usage";
    private static final String BODY_MARKER = "body=";
    private static final Set<String> TEMPORARY_CODES = Set.of("server_error", "rate_limit_exceeded", "server_is_overloaded", "slow_down");

    static ChatGptPlanFailure of(RuntimeException error) {
        if (error instanceof LLMStreamException streamError) {
            return new ChatGptPlanFailure(null, streamError.code(), streamError.getMessage());
        }
        var message = error.getMessage();
        if (!(error instanceof HTTPClientException) || message == null) return new ChatGptPlanFailure(null, null, message);
        int start = message.indexOf(BODY_MARKER);
        var body = start < 0 ? "" : message.substring(start + BODY_MARKER.length());
        var status = LLMRetrySupport.statusCode(message);
        try {
            var parsed = LiteLLMResponsesUtil.asStringObjectMap((Map<?, ?>) JsonUtil.fromJson(Map.class, body));
            if (parsed.get("error") instanceof Map<?, ?> rawError) {
                var upstream = LiteLLMResponsesUtil.asStringObjectMap(rawError);
                return new ChatGptPlanFailure(status, LiteLLMResponsesUtil.string(upstream.get("code")),
                        LiteLLMResponsesUtil.string(upstream.get("message")));
            }
            return new ChatGptPlanFailure(status, null, LiteLLMResponsesUtil.string(parsed.get("detail")));
        } catch (RuntimeException e) {
            return new ChatGptPlanFailure(status, null, LLMRetrySupport.bodyText(status == null ? message : body));
        }
    }

    boolean tokenRefused() {
        return Integer.valueOf(401).equals(status);
    }

    /** The replayed reasoning belongs to another account or has expired; the request works without it. */
    boolean reasoningRefused() {
        return "invalid_encrypted_content".equals(code);
    }

    boolean temporary() {
        if (code == null) return false;
        return TEMPORARY_CODES.contains(code) || planVerdict() && code.endsWith("_unavailable");
    }

    /** A decision about this user's plan, which the same request cannot change. */
    boolean planVerdict() {
        return code != null && (code.startsWith("subscription_sharing_") || code.startsWith("chatpass_"));
    }

    boolean limitReached() {
        return "subscription_sharing_usage_limit_exceeded".equals(code);
    }

    /** What the user reads in the chat; the code stays in it because support will ask for it. */
    String message() {
        var reason = detail == null || detail.isBlank() ? "no reason given" : detail.strip();
        var suffix = " (" + (code != null ? code : status != null ? "HTTP " + status : "stream error") + ": " + reason + ")";
        if (limitReached()) {
            return "You have reached the usage limit of your ChatGPT plan, or the limit you set for this app. "
                    + "Check it at " + USAGE_URL + ", or pick a model from another connection." + suffix;
        }
        if ("subscription_sharing_user_not_eligible".equals(code)) {
            return "This ChatGPT account or workspace cannot be used with other apps. Pick a model from another connection." + suffix;
        }
        if (tokenRefused()) return "ChatGPT did not accept the sign-in. Sign in again in Settings > Models." + suffix;
        // LLMProvider looks for these words to try again without inline images
        if (Integer.valueOf(413).equals(status)) return "ChatGPT refused the request: request body too large" + suffix;
        return "ChatGPT refused the request" + suffix;
    }
}
