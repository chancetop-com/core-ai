package ai.core.server.gateway;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runtime learning for models that reject a json_schema response format: the first rejection
 * downgrades that request to json_object and marks the model for a TTL, so later calls skip the
 * failing round trip. An explicit responseFormat=json_object in the model config remains the
 * authoritative fix.
 *
 * @author stephen
 */
final class ResponseFormatRuntimeOverrides {
    private static final Duration TTL = Duration.ofMinutes(30);
    private static final Map<String, Long> JSON_MODE_ONLY_UNTIL = new ConcurrentHashMap<>();

    static void markJsonModeOnly(String modelId) {
        if (modelId == null) return;
        JSON_MODE_ONLY_UNTIL.put(modelId, System.currentTimeMillis() + TTL.toMillis());
    }

    static boolean isJsonModeOnly(String modelId) {
        if (modelId == null) return false;
        var expiry = JSON_MODE_ONLY_UNTIL.get(modelId);
        if (expiry == null) return false;
        if (expiry < System.currentTimeMillis()) {
            JSON_MODE_ONLY_UNTIL.remove(modelId);
            return false;
        }
        return true;
    }

    static void clear() {
        JSON_MODE_ONLY_UNTIL.clear();
    }

    private ResponseFormatRuntimeOverrides() {
    }
}
