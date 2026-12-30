package ai.core.server.gateway;

import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.sse.RawSseChannel;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Refuses a streaming gateway call of a user who reached the daily spending limit. The stream is already
 * committed as 200, so the reason goes out as the protocol's own error event, which every SDK understands.
 * The stream then just ends, without an exception: the error event that the SSE handler writes for one overtakes this
 * one, and SDKs do not understand it. Calls that do not stream are refused by {@link GatewaySpendingInterceptor}.
 *
 * @author Xander
 */
public class GatewaySpendingGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewaySpendingGuard.class);
    private static final String ERROR_CODE = "insufficient_quota";

    static Map<String, Object> errorEvent(GatewayEndpointType endpoint, String message) {
        var event = new LinkedHashMap<String, Object>();
        switch (endpoint) {
            case MESSAGES -> {
                event.put("type", "error");
                event.put("error", Map.of("type", "rate_limit_error", "message", message));
            }
            case RESPONSES -> {
                event.put("type", "error");
                event.put("code", ERROR_CODE);
                event.put("message", message);
            }
            default -> event.put("error", Map.of("type", ERROR_CODE, "code", ERROR_CODE, "message", message));
        }
        return event;
    }

    @Inject
    ApiUserQuotaService apiUserQuotaService;

    boolean refuse(String userId, GatewayEndpointType endpoint, RawSseChannel<?> channel) {
        try {
            apiUserQuotaService.checkCostQuota(userId);
            return false;
        } catch (QuotaExceededException e) {
            LOGGER.warn("gateway stream refused, userId={}, endpoint={}, reason={}", userId, endpoint, e.getMessage());
            var event = JsonUtil.toJson(errorEvent(endpoint, e.getMessage()));
            if (endpoint == GatewayEndpointType.CHAT_COMPLETIONS) {
                channel.sendRawData(event);
            } else {
                channel.sendRawEvent("error", event);
            }
            channel.close();
            return true;
        }
    }
}
