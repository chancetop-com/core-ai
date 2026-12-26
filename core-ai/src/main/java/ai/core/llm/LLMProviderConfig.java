package ai.core.llm;

import ai.core.utils.JsonUtil;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * @author stephen
 */
public class LLMProviderConfig {
    private static Object stripReasoningEffort(Object value) {
        if (!(value instanceof Map<?, ?> map) || !map.containsKey("reasoning_effort")) return value;
        var copy = new LinkedHashMap<String, Object>();
        map.forEach((key, item) -> {
            if (!"reasoning_effort".equals(String.valueOf(key))) copy.put(String.valueOf(key), item);
        });
        return copy;
    }

    private static Object rewriteReasoningEffort(Object value, UnaryOperator<String> mapper) {
        if (!(value instanceof Map<?, ?> map) || !(map.get("reasoning_effort") instanceof String effort)) return value;
        var copy = new LinkedHashMap<String, Object>();
        map.forEach((key, item) -> copy.put(String.valueOf(key), item));
        copy.put("reasoning_effort", mapper.apply(effort));
        return copy;
    }

    private static Object putReasoningEffort(Object value, String effort) {
        var copy = new LinkedHashMap<String, Object>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, item) -> copy.put(String.valueOf(key), item));
        }
        copy.put("reasoning_effort", effort);
        return copy;
    }

    private String model;
    private String multiModalModel;
    private Double temperature;
    private String embeddingModel;
    private Object requestExtraBody;
    private final Map<String, Object> modelExtraBodies = new HashMap<>();
    // replaced as a whole while requests run, so a level the user picks applies from the next call on
    private volatile Map<String, String> modelReasoningEfforts = Map.of();
    private Duration timeout = Duration.ofSeconds(300);
    private Duration connectTimeout = Duration.ofSeconds(3);
    // how long a client keeps retrying while the core-ai-server CLI proxy is unreachable
    // (a rolling restart can take tens of seconds); only applies to the server proxy endpoint
    private Duration serverRetryDuration = Duration.ofSeconds(90);
    private int streamBufferSize = 0;
    private int maxInlineImages = InlineImagePruner.DEFAULT_MAX_IMAGES;
    private long maxInlineImageBytes = InlineImagePruner.DEFAULT_MAX_BYTES;
    private boolean http1Only = true;

    public LLMProviderConfig(String model, Double temperature, String embeddingModel) {
        this.model = model;
        this.temperature = temperature;
        this.embeddingModel = embeddingModel;
    }

    public LLMProviderConfig(LLMProviderConfig other) {
        this.model = other.model;
        this.multiModalModel = other.multiModalModel;
        this.temperature = other.temperature;
        this.embeddingModel = other.embeddingModel;
        this.requestExtraBody = other.requestExtraBody;
        this.modelExtraBodies.putAll(other.modelExtraBodies);
        this.modelReasoningEfforts = other.modelReasoningEfforts;
        this.timeout = other.timeout;
        this.connectTimeout = other.connectTimeout;
        this.serverRetryDuration = other.serverRetryDuration;
        this.streamBufferSize = other.streamBufferSize;
        this.maxInlineImages = other.maxInlineImages;
        this.maxInlineImageBytes = other.maxInlineImageBytes;
        this.http1Only = other.http1Only;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Long connectTimeout) {
        this.connectTimeout = Duration.ofSeconds(connectTimeout);
    }

    public void setTimeout(Long timeout) {
        this.timeout = Duration.ofSeconds(timeout);
    }

    public Duration getServerRetryDuration() {
        return serverRetryDuration;
    }

    public void setServerRetrySeconds(Long seconds) {
        this.serverRetryDuration = Duration.ofSeconds(seconds);
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getModel() {
        return model;
    }

    public String getMultiModalModel() {
        return multiModalModel;
    }

    public void setMultiModalModel(String multiModalModel) {
        this.multiModalModel = multiModalModel;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTemperature(double temperature) {
        this.temperature = temperature;
    }

    public Double getTemperature() {
        return temperature;
    }

    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public Object getRequestExtraBody() {
        return requestExtraBody;
    }

    public void setRequestExtraBody(String requestExtraBody) {
        this.requestExtraBody = JsonUtil.fromJson(Object.class, requestExtraBody);
    }

    public void addModelExtraBody(String modelName, String json) {
        if (json == null || json.isBlank()) {
            modelExtraBodies.put(modelName, null);
        } else {
            modelExtraBodies.put(modelName, JsonUtil.fromJson(Object.class, json));
        }
    }

    /**
     * Sets {@code reasoning_effort} per model, ahead of what the extra bodies say. A blank value sends none,
     * which leaves the choice to the model.
     */
    public void setModelReasoningEfforts(Map<String, String> efforts) {
        modelReasoningEfforts = Map.copyOf(efforts);
    }

    public Object resolveExtraBody(String modelName) {
        var body = configuredExtraBody(modelName);
        var effort = modelName == null ? null : modelReasoningEfforts.get(modelName);
        if (effort == null) return body;
        return effort.isBlank() ? stripReasoningEffort(body) : putReasoningEffort(body, effort);
    }

    private Object configuredExtraBody(String modelName) {
        if (modelName == null) {
            return requestExtraBody;
        }
        var body = modelExtraBodies.get(modelName);
        if (body != null) {
            return body;
        }
        var slash = modelName.lastIndexOf('/');
        if (slash < 0) {
            return requestExtraBody;
        }
        var nameOnly = modelName.substring(slash + 1);
        var nameBody = modelExtraBodies.get(nameOnly);
        return nameBody != null ? nameBody : requestExtraBody;
    }

    /**
     * Drops {@code reasoning_effort} from the inherited extra bodies. Direct providers keep their own
     * effort under {@code <type>.request.extra_body}; leaking the gateway-wide value into them sends
     * levels the vendor rejects (e.g. DeepSeek sees {@code max}).
     */
    public void removeReasoningEffort() {
        requestExtraBody = stripReasoningEffort(requestExtraBody);
        modelExtraBodies.replaceAll((model, body) -> stripReasoningEffort(body));
    }

    /** Rewrites an existing {@code reasoning_effort} value through a vendor-specific mapper. */
    public void mapReasoningEffort(UnaryOperator<String> mapper) {
        requestExtraBody = rewriteReasoningEffort(requestExtraBody, mapper);
        modelExtraBodies.replaceAll((model, body) -> rewriteReasoningEffort(body, mapper));
    }

    /** Injects or replaces {@code reasoning_effort} in the extra bodies; null/blank removes it. */
    public void setReasoningEffort(String effort) {
        if (effort == null || effort.isBlank()) {
            removeReasoningEffort();
            return;
        }
        requestExtraBody = putReasoningEffort(requestExtraBody, effort);
        modelExtraBodies.replaceAll((model, body) -> body == null ? null : putReasoningEffort(body, effort));
    }

    public int getStreamBufferSize() {
        return streamBufferSize;
    }

    public void setStreamBufferSize(int streamBufferSize) {
        this.streamBufferSize = streamBufferSize;
    }

    public int getMaxInlineImages() {
        return maxInlineImages;
    }

    public void setMaxInlineImages(int maxInlineImages) {
        this.maxInlineImages = maxInlineImages;
    }

    public long getMaxInlineImageBytes() {
        return maxInlineImageBytes;
    }

    public void setMaxInlineImageBytes(long maxInlineImageBytes) {
        this.maxInlineImageBytes = maxInlineImageBytes;
    }

    public boolean isHttp1Only() {
        return http1Only;
    }

    public void setHttp1Only(boolean http1Only) {
        this.http1Only = http1Only;
    }
}
