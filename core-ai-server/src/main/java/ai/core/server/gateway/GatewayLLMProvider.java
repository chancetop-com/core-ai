package ai.core.server.gateway;

import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.ResponseFormat;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.llm.streaming.DefaultStreamingCallback;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.BadRequestException;
import io.opentelemetry.api.trace.Span;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static ai.core.server.gateway.GatewaySupport.hasText;
import static ai.core.server.gateway.GatewaySupport.stripTrailingSlash;
import static ai.core.server.gateway.GatewaySupport.urlEncode;
import static ai.core.server.trace.TraceAttribute.GATEWAY_PROVIDER_ID;
import static ai.core.server.trace.TraceAttribute.GEN_AI_RESOLVED_MODEL;

/**
 * Bridges the agent runtime {@link LLMProvider} interface onto gateway-managed providers:
 * requests are routed by gateway modelId to the configured upstream, so agents can run
 * any model registered in the gateway. Falls back to the statically configured provider
 * only when the gateway does not know the model at all — a registered-but-disabled model
 * stays blocked so admin enable/disable is enforced on the agent path too.
 */
public class GatewayLLMProvider extends LLMProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayLLMProvider.class);
    private static final int MAX_CACHED_UPSTREAM_PROVIDERS = 32;
    private static final ThreadLocal<GatewayTrafficPlane> ACTIVE_PLANE = new ThreadLocal<>();

    private final GatewayRoutingEngine routingEngine;
    private final GatewaySecretProtector secretProtector;
    private final LLMProvider fallback;
    private final GatewayModelFailover failover;
    private final GatewayPolicyAttemptExecutor policyExecutor;
    private final Map<String, LiteLLMProvider> upstreamProviders = new ConcurrentHashMap<>();
    private final Map<String, ai.core.media.GoogleAccessTokenProvider> vertexTokenProviders = new ConcurrentHashMap<>();

    public GatewayLLMProvider(LLMProviderConfig config, GatewayRoutingEngine routingEngine,
                              GatewaySecretProtector secretProtector, LLMProvider fallback) {
        this(config, routingEngine, secretProtector, fallback, new GatewayModelFailover(), new GatewayOverflowCircuitBreaker());
    }

    public GatewayLLMProvider(LLMProviderConfig config, GatewayRoutingEngine routingEngine,
                              GatewaySecretProtector secretProtector, LLMProvider fallback,
                              GatewayModelFailover failover, GatewayOverflowCircuitBreaker overflowCircuitBreaker) {
        super(config);
        this.routingEngine = routingEngine;
        this.secretProtector = secretProtector;
        this.fallback = fallback;
        this.failover = failover != null ? failover : new GatewayModelFailover();
        var breaker = overflowCircuitBreaker != null ? overflowCircuitBreaker : new GatewayOverflowCircuitBreaker();
        this.policyExecutor = new GatewayPolicyAttemptExecutor(routingEngine, this.failover, breaker, new GatewayTrafficAlertService());
    }

    /**
     * Wires the alert collaborator installed by GatewayTrafficAlertModule, which loads after the
     * notification pipeline this provider's alert calls need.
     */
    public void configureTrafficAlerts(GatewayTrafficAlertService alerts) {
        policyExecutor.configureAlerts(alerts);
    }

    public CompletionResponse completionStream(CompletionRequest request, StreamingCallback callback, GatewayTrafficPlane plane) {
        var previous = ACTIVE_PLANE.get();
        ACTIVE_PLANE.set(plane);
        try {
            return super.completionStream(request, callback, null, false);
        } finally {
            if (previous == null) ACTIVE_PLANE.remove();
            else ACTIVE_PLANE.set(previous);
        }
    }

    GatewayTrafficPlane currentPlane() {
        var plane = ACTIVE_PLANE.get();
        return plane == null ? GatewayTrafficPlane.AGENT : plane;
    }

    @Override
    public void preprocess(CompletionRequest request) {
    }

    @Override
    protected CompletionResponse doCompletion(CompletionRequest request) {
        return doCompletionStream(request, new DefaultStreamingCallback());
    }

    @Override
    protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
        // fast path: gateway unconfigured deployments go straight to the static provider,
        // without exception-driven routing attempts or log noise on every call
        if (!routingEngine.hasEnabledProviders()) return fallbackCompletionStream(request, callback);
        var endpoint = resolveEndpoint(request);
        if (routingEngine.isPolicyActiveFor(endpointType(endpoint))) {
            return policyExecutor.execute(this, request, callback, endpoint, currentPlane());
        }
        var resolved = resolveRoute(request.model, endpoint);
        if (resolved == null) return fallbackCompletionStream(request, callback);
        return completionWithFailover(request, callback, endpoint, resolved);
    }

    private GatewayEndpointType endpointType(String endpoint) {
        return GatewayModelService.ENDPOINT_RESPONSES.equals(endpoint)
                ? GatewayEndpointType.RESPONSES
                : GatewayEndpointType.CHAT_COMPLETIONS;
    }

    // FILE content (PDF attachments) is only expressible through the responses transport;
    // derive the endpoint when the caller did not specify one
    private String resolveEndpoint(CompletionRequest request) {
        var endpoint = request.getEndpoint();
        if (endpoint == null && CompletionRequest.containsFileContent(request.messages)) {
            endpoint = GatewayModelService.ENDPOINT_RESPONSES;
        }
        // Azure gpt-6 reasoning deployments reject function tools on the chat surface whenever
        // reasoning is on (omitting reasoning_effort still applies the model default); the
        // responses surface accepts tools and reasoning together, so tool-bearing turns go there
        if (endpoint == null && shouldPreferResponsesForTools(request)) {
            endpoint = GatewayModelService.ENDPOINT_RESPONSES;
        }
        return endpoint;
    }

    private CompletionResponse completionWithFailover(CompletionRequest request, StreamingCallback callback, String endpoint, ResolvedRoute primary) {
        var attempts = attempts(request, primary, endpoint);
        // only a multi-model chain can fail over: capture the caller's request once and restore
        // it before every attempt, because routing rewrites model/endpoint/format in place
        var snapshot = attempts.size() > 1 ? GatewayModelFailover.RequestSnapshot.capture(request) : null;
        var originalModel = request.model;
        var originalEndpoint = request.getEndpoint();
        for (var index = 0; index < attempts.size(); index++) {
            var attempt = attempts.get(index);
            var tracking = snapshot == null ? null : new GatewayModelFailover.OutputTrackingCallback(callback, request.isPassthrough());
            var attemptCallback = tracking == null ? callback : tracking;
            String attemptEndpoint = null;
            try {
                if (snapshot != null) snapshot.restore(request);
                attemptEndpoint = attempt.responses() ? GatewayModelService.ENDPOINT_RESPONSES : endpoint;
                var provider = attempt.route().provider();
                var modelId = modelId(attempt);
                var target = new AttemptTarget(provider, attempt.route().upstreamModel(), attempt.route().model(), modelId, attemptEndpoint,
                        GatewayRoutingTrace.legacy(currentPlane(), provider.pool));
                var response = executeAttempt(request, attemptCallback, target);
                failover.recordSuccess(GatewayModelFailover.providerKey(provider), modelId);
                return response;
            } catch (RuntimeException e) {
                var modelId = modelId(attempt);
                if (GatewayModelFailover.retryable(e)) {
                    failover.recordFailure(GatewayModelFailover.providerKey(attempt.route().provider()), modelId, false);
                }
                if (index == attempts.size() - 1 || !canFailover(e, callback, tracking)) throw e;
                LOGGER.warn("gateway model failed before producing output, switching to fallback, model={}, fallback={}, attempt={}/{}, endpoint={}, error={}",
                        modelId, modelId(attempts.get(index + 1)), index + 1, attempts.size(), attemptEndpoint, e.getMessage());
            } finally {
                request.model = originalModel;
                request.setEndpoint(originalEndpoint);
            }
        }
        throw new IllegalStateException("gateway failover exhausted every attempt without a result");
    }

    CompletionResponse executeAttempt(CompletionRequest request, StreamingCallback attemptCallback, AttemptTarget target) {
        var provider = target.provider();
        if (hasText(provider.id)) Span.current().setAttribute(GATEWAY_PROVIDER_ID, provider.id);
        if (hasText(target.servedModel())) Span.current().setAttribute(GEN_AI_RESOLVED_MODEL, target.servedModel());
        if (target.routing() != null) target.routing().apply(Span.current());
        var upstream = upstreamProvider(provider, target.upstreamModel(), target.endpoint());
        request.setEndpoint(target.endpoint());
        if ("gemini".equals(provider.type) && GatewaySupport.isVertexGeminiBaseUrl(provider.baseUrl)) {
            upstream.updateCredentials(GatewaySupport.geminiOpenAiCompatibleUrl(provider), vertexTokenProvider(provider).accessToken());
            request.model = "google/" + target.upstreamModel();
        } else {
            request.model = target.upstreamModel();
        }
        applyReasoningEffort(request, target.modelConfig());
        applyResponseFormat(request, target.modelConfig());
        applyPreprocess(request);
        applyTemperature(request, target.modelConfig());
        return upstream.delegateCompletionStream(request, attemptCallback);
    }

    private List<ResolvedRoute> attempts(CompletionRequest request, ResolvedRoute primary, String endpoint) {
        var attempts = new ArrayList<ResolvedRoute>();
        attempts.add(primary);
        var primaryModel = primary.route().model();
        if (primaryModel == null) return attempts;
        for (var fallback : routingEngine.fallbackModelsOf(primaryModel)) {
            try {
                var resolved = resolveRoute(fallback.modelId, endpoint);
                if (resolved == null || !GatewayModelFailover.supportsRequest(resolved.route().model(), request)) continue;
                attempts.add(resolved);
            } catch (BadRequestException e) {
                // a disabled or endpoint-incompatible fallback is skipped, never fatal to the request
                LOGGER.debug("skipping gateway fallback model, model={}, reason={}", fallback.modelId, e.getMessage());
            }
        }
        return attempts.size() == 1 ? attempts : healthyFirst(attempts);
    }

    // during an outage the failing model stays out of the way for a cooldown, so later calls
    // reach the fallback directly instead of paying the upstream timeout again
    private List<ResolvedRoute> healthyFirst(List<ResolvedRoute> attempts) {
        var healthy = new ArrayList<ResolvedRoute>();
        var unhealthy = new ArrayList<ResolvedRoute>();
        for (var attempt : attempts) {
            if (failover.isUnhealthy(GatewayModelFailover.providerKey(attempt.route().provider()), modelId(attempt))) {
                unhealthy.add(attempt);
            } else {
                healthy.add(attempt);
            }
        }
        healthy.addAll(unhealthy);
        return healthy;
    }

    private boolean canFailover(RuntimeException error, StreamingCallback callback, GatewayModelFailover.OutputTrackingCallback tracking) {
        if (tracking == null || tracking.outputEmitted() || callback.isCancelled()) return false;
        return GatewayModelFailover.retryable(error);
    }

    private String modelId(ResolvedRoute attempt) {
        return attempt.route().model() == null ? null : attempt.route().model().modelId;
    }

    @Override
    public EmbeddingResponse embeddings(EmbeddingRequest request) {
        if (fallback == null) throw new IllegalStateException("gateway does not support embeddings yet and no fallback LLM provider is configured");
        return fallback.embeddings(request);
    }

    @Override
    public RerankingResponse rerankings(RerankingRequest request) {
        if (fallback == null) throw new IllegalStateException("gateway does not support rerankings yet and no fallback LLM provider is configured");
        return fallback.rerankings(request);
    }

    @Override
    public CaptionImageResponse captionImage(CaptionImageRequest request) {
        if (fallback == null) throw new IllegalStateException("gateway does not support image caption yet and no fallback LLM provider is configured");
        return fallback.captionImage(request);
    }

    @Override
    public String name() {
        return "gateway";
    }

    private void applyPreprocess(CompletionRequest request) {
        super.preprocess(request);
    }

    // a model declaring real reasoning levels cannot combine them with function tools on the chat
    // surface; when it also serves the responses endpoint, tool-bearing turns must use that transport
    private boolean shouldPreferResponsesForTools(CompletionRequest request) {
        if (request.tools == null || request.tools.isEmpty()) return false;
        var modelConfig = routingEngine.modelConfig(request.model);
        if (modelConfig == null) return false;
        if (!GatewayReasoningEffort.declaresLevel(modelConfig.reasoningEfforts)) return false;
        return modelConfig.endpointTypes != null
                && modelConfig.endpointTypes.contains(GatewayModelService.ENDPOINT_RESPONSES);
    }

    // reasoning effort is model-specific: internal levels (none/low/high/max) are mapped to the
    // closest level the routed model declares in reasoningEfforts; an empty list means the model
    // does not support reasoning effort, so the field is omitted entirely
    private void applyReasoningEffort(CompletionRequest request, GatewayModelConfig modelConfig) {
        if (modelConfig == null || modelConfig.reasoningEfforts == null) return;
        var effort = request.reasoningEffort;
        request.reasoningEffort = null;
        request.setReasoningEffortValue(GatewayReasoningEffort.resolve(effort, modelConfig.reasoningEfforts));
    }

    // JSON-mode models (e.g. DeepSeek) reject response_format type json_schema; downgrade to
    // json_object and constrain the output via the prompt instead of upstream schema validation
    private void applyResponseFormat(CompletionRequest request, GatewayModelConfig modelConfig) {
        if (modelConfig == null || !GatewayModelService.RESPONSE_FORMAT_JSON_OBJECT.equals(modelConfig.responseFormat)) return;
        if (request.responseFormat == null || !GatewayModelService.RESPONSE_FORMAT_JSON_SCHEMA.equals(request.responseFormat.type)) return;
        var schema = request.responseFormat.jsonSchema;
        var schemaJson = schema == null || schema.schema == null ? null : JsonUtil.toJson(schema.schema);
        request.responseFormat = ResponseFormat.jsonObject();
        if (schemaJson == null) return;
        appendSystemInstruction(request, "Return a JSON object that conforms to the following JSON schema:\n" + schemaJson);
    }

    // some deployments only accept the default temperature (e.g. Azure gpt-5/gpt-6 reject any other
    // value on chat completions and responses alike); the model-level value is applied after
    // preprocess so it wins over both the caller's temperature and the provider default
    private void applyTemperature(CompletionRequest request, GatewayModelConfig modelConfig) {
        if (modelConfig == null || modelConfig.temperature == null) return;
        request.temperature = modelConfig.temperature;
    }

    private void appendSystemInstruction(CompletionRequest request, String instruction) {
        var systemMessage = request.messages.stream()
                .filter(message -> message.role == RoleType.SYSTEM)
                .findFirst();
        if (systemMessage.isPresent()) {
            var message = systemMessage.get();
            // message content is immutable (List.of), replace it with a mutable copy before appending
            message.content = new ArrayList<>(message.content == null ? List.of() : message.content);
            message.content.add(Content.of(instruction));
            return;
        }
        request.messages = new ArrayList<>(request.messages);
        request.messages.addFirst(Message.of(RoleType.SYSTEM, instruction));
    }

    private ResolvedRoute resolveRoute(String model, String endpoint) {
        // a registered-but-disabled model must stay blocked; without this check it could still be
        // served by legacy prefix routing or the static fallback, bypassing the admin's disable
        if (routingEngine.knowsModel(model) && !routingEngine.isRoutable(model)) {
            throw new BadRequestException("gateway model is disabled: " + model);
        }
        if (GatewayModelService.ENDPOINT_RESPONSES.equals(endpoint)) {
            var responsesRoute = responsesRoute(model);
            if (responsesRoute != null) return responsesRoute;
            if (routingEngine.knowsModel(model)) {
                throw new BadRequestException("gateway model does not support the responses endpoint, "
                        + "enable it on the model or use a responses-capable model: " + model);
            }
            // model unknown to the gateway — let the static provider decide, the request
            // endpoint drives its transport
            return null;
        }
        try {
            return new ResolvedRoute(routingEngine.route(model, GatewayEndpointType.CHAT_COMPLETIONS), false);
        } catch (BadRequestException e) {
            var responsesRoute = responsesRoute(model);
            if (responsesRoute != null) return responsesRoute;
            if (fallback == null) throw e;
            LOGGER.warn("no gateway route for model, falling back to static LLM provider, model={}, error={}", model, e.getMessage());
            return null;
        }
    }

    private ResolvedRoute responsesRoute(String model) {
        try {
            return new ResolvedRoute(routingEngine.route(model, GatewayEndpointType.RESPONSES), true);
        } catch (BadRequestException e) {
            return null;
        }
    }

    private CompletionResponse fallbackCompletionStream(CompletionRequest request, StreamingCallback callback) {
        if (fallback == null) {
            throw new BadRequestException("no LLM provider available for model, gateway has no enabled providers and no static provider is configured: " + request.model);
        }
        if (fallback instanceof LiteLLMProvider liteLLMProvider) {
            applyPreprocess(request);
            return liteLLMProvider.delegateCompletionStream(request, callback);
        }
        throw new IllegalStateException("unsupported fallback LLM provider: " + fallback.name());
    }

    private LiteLLMProvider upstreamProvider(GatewayProviderConfig provider, String upstreamModel, String endpoint) {
        // updatedAt is part of the key, so config changes naturally invalidate cached upstream clients;
        // for azure, the upstreamModel and endpoint must be in the cache key because the URL is model/endpoint-specific
        var key = "azure".equals(provider.type)
                ? provider.id + ":" + upstreamModel + ":" + endpoint + ":" + provider.updatedAt
                : provider.id + ":" + endpoint + ":" + provider.updatedAt;
        var cached = upstreamProviders.get(key);
        if (cached != null) return cached;
        if (upstreamProviders.size() >= MAX_CACHED_UPSTREAM_PROVIDERS) upstreamProviders.clear();
        return upstreamProviders.computeIfAbsent(key, ignored -> createUpstreamProvider(provider, upstreamModel, endpoint));
    }

    LiteLLMProvider createUpstreamProvider(GatewayProviderConfig provider, String upstreamModel, String endpoint) {
        // fresh config: the static provider's extra-body/model settings must not leak to gateway upstreams
        var upstreamConfig = new LLMProviderConfig(null, config.getTemperature(), null);
        upstreamConfig.setHttp1Only(config.isHttp1Only());
        // reasoning models stay silent for minutes while thinking: enforce a floor on the upstream
        // timeout — a small value (e.g. legacy 30s) makes okhttp's callTimeout (connect+timeout+2s)
        // cut the SSE stream after ~42s, which survives retries into a "3 minute failure"
        var timeout = provider.timeoutSeconds != null ? Math.max(provider.timeoutSeconds, 600L) : 900L;
        upstreamConfig.setTimeout(timeout);
        if (provider.connectTimeoutSeconds != null) upstreamConfig.setConnectTimeout(provider.connectTimeoutSeconds);
        if (hasText(provider.requestExtraBody)) upstreamConfig.setRequestExtraBody(provider.requestExtraBody);
        var apiKey = secretProtector.unprotect(provider.apiKeyEncrypted != null ? provider.apiKeyEncrypted : provider.apiKey);
        var key = apiKey == null ? "" : apiKey;
        if ("azure".equals(provider.type)) {
            var resourceBase = stripTrailingSlash(provider.baseUrl);
            // azure provider baseUrl typically ends with /openai/v1, strip /v1 to get resource root
            if (resourceBase.endsWith("/v1")) resourceBase = resourceBase.substring(0, resourceBase.length() - 3);
            var version = hasText(provider.apiVersion) ? provider.apiVersion : "2024-10-21";
            if (GatewayModelService.ENDPOINT_RESPONSES.equals(endpoint)) {
                // the responses endpoint is resource-level on azure: /openai/responses, model in the body
                var responsesUrl = resourceBase + "/responses?api-version=" + urlEncode(version);
                return new LiteLLMProvider(upstreamConfig, responsesUrl, key, "api-key", "");
            }
            var azureUrl = resourceBase + "/deployments/" + urlEncode(upstreamModel) + "/chat/completions?api-version=" + urlEncode(version);
            return new LiteLLMProvider(upstreamConfig, azureUrl, key, "api-key", "");
        }
        if ("gemini".equals(provider.type)) {
            return createGeminiProvider(provider, endpoint, upstreamConfig);
        }
        if ("kie".equals(provider.type)) {
            return new LiteLLMProvider(upstreamConfig, GatewaySupport.kieChatBaseUrl(provider), key);
        }
        return new LiteLLMProvider(upstreamConfig, provider.baseUrl, key);
    }

    // gemini providers point at Google's native REST root (Vertex or Developer API); both serve
    // chat completions through their OpenAI-compatible endpoints, never at {baseUrl}/chat/completions
    private LiteLLMProvider createGeminiProvider(GatewayProviderConfig provider, String endpoint, LLMProviderConfig upstreamConfig) {
        if (GatewayModelService.ENDPOINT_RESPONSES.equals(endpoint)) {
            throw new BadRequestException("gemini provider does not support the responses endpoint: " + provider.name);
        }
        var url = GatewaySupport.geminiOpenAiCompatibleUrl(provider);
        if (GatewaySupport.isVertexGeminiBaseUrl(provider.baseUrl)) {
            return new LiteLLMProvider(upstreamConfig, url, vertexTokenProvider(provider).accessToken());
        }
        var apiKey = secretProtector.unprotect(provider.apiKeyEncrypted != null ? provider.apiKeyEncrypted : provider.apiKey);
        return new LiteLLMProvider(upstreamConfig, url, apiKey == null ? "" : apiKey);
    }

    ai.core.media.GoogleAccessTokenProvider vertexTokenProvider(GatewayProviderConfig provider) {
        return vertexTokenProviders.computeIfAbsent(provider.id, ignored -> {
            var credentials = provider.googleCredentialsEncrypted == null ? null : secretProtector.unprotect(provider.googleCredentialsEncrypted);
            return new ai.core.media.GoogleAccessTokenProvider("GOOGLE_SERVICE_ACCOUNT_JSON".equals(provider.mediaAuthType) ? credentials : null);
        });
    }

    private record ResolvedRoute(GatewayRoute route, boolean responses) {
    }

    record AttemptTarget(GatewayProviderConfig provider, String upstreamModel, GatewayModelConfig modelConfig,
                         String servedModel, String endpoint, GatewayRoutingTrace routing) {
    }
}
