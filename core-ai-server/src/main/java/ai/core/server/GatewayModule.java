package ai.core.server;

import ai.core.api.server.gateway.GatewayModelWebService;
import ai.core.api.server.gateway.GatewayProviderWebService;
import ai.core.api.server.hubmedia.HubMediaUnderstandingWebService;
import ai.core.api.server.hubmodels.HubDecisionModelWebService;
import ai.core.api.server.hubmodels.HubMediaModelWebService;
import ai.core.api.server.hubmodels.HubModelWebService;
import ai.core.api.server.media.MediaJobWebService;
import ai.core.decision.DecisionProvider;
import ai.core.llm.LLMModelContextRegistry;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.media.MediaProvider;
import ai.core.server.gateway.GatewayCallAuditService;
import ai.core.server.gateway.GatewayChatCompletionsChannelListener;
import ai.core.server.gateway.GatewayChatCompletionsSseEvent;
import ai.core.server.gateway.GatewayDecisionController;
import ai.core.server.gateway.GatewayDecisionInputGuard;
import ai.core.server.gateway.GatewayDecisionProvider;
import ai.core.server.gateway.GatewayImageController;
import ai.core.server.gateway.GatewayLLMProvider;
import ai.core.server.gateway.GatewayMediaProvider;
import ai.core.server.gateway.GatewayMessagesChannelListener;
import ai.core.server.gateway.GatewayMessagesSseEvent;
import ai.core.server.gateway.GatewayModalityRegistry;
import ai.core.server.gateway.GatewayModelDiscoveryService;
import ai.core.server.gateway.GatewayModelFailover;
import ai.core.server.gateway.GatewayModelService;
import ai.core.server.gateway.GatewayModelWebServiceImpl;
import ai.core.server.gateway.GatewayOverflowCircuitBreaker;
import ai.core.server.gateway.GatewayProviderService;
import ai.core.server.gateway.GatewayProviderWebServiceImpl;
import ai.core.server.gateway.GatewayProxyController;
import ai.core.server.gateway.GatewayProxyService;
import ai.core.server.gateway.GatewayResponsesChannelListener;
import ai.core.server.gateway.GatewayResponsesSseEvent;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewayRoutingPolicyService;
import ai.core.server.gateway.HubMediaUnderstandingWebServiceImpl;
import ai.core.server.gateway.HubDecisionModelService;
import ai.core.server.gateway.HubDecisionModelWebServiceImpl;
import ai.core.server.gateway.HubModelService;
import ai.core.server.gateway.HubModelWebServiceImpl;
import ai.core.server.gateway.ImageModelCompareService;
import ai.core.server.gateway.MediaArtifactMaterializationJob;
import ai.core.server.gateway.MediaArtifactService;
import ai.core.server.gateway.MediaCostSettler;
import ai.core.server.gateway.MediaJobArtifactStore;
import ai.core.server.gateway.MediaJobContentController;
import ai.core.server.gateway.MediaJobService;
import ai.core.server.gateway.MediaJobWebServiceImpl;
import ai.core.server.gateway.MediaPosterService;
import ai.core.server.trace.service.MediaPricingService;
import ai.core.server.domain.GeminiFileService;
import ai.core.server.domain.GeminiFilesClient;
import ai.core.server.domain.GeminiVideoUnderstandingService;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.gateway.GatewaySpeechSynthesisProvider;
import ai.core.server.gateway.GatewaySpendingGuard;
import ai.core.server.gateway.GatewayTranscriptionProvider;
import ai.core.server.gateway.GatewayVideoController;
import ai.core.server.gateway.HubMediaModelService;
import ai.core.server.gateway.HubMediaModelWebServiceImpl;
import ai.core.server.sse.SseEndpointRegistry;
import ai.core.server.sse.SseRouteGate;
import ai.core.telemetry.LLMTracer;
import ai.core.tool.tools.UnderstandVideoTool;
import core.framework.http.HTTPMethod;
import core.framework.module.Module;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;

/**
 * @author stephen
 */
public class GatewayModule extends Module {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayModule.class);

    @Override
    protected void initialize() {
        configureGateway();
    }

    private void configureGateway() {
        var gatewaySecretProtector = bean(GatewaySecretProtector.class);
        // bound by GatewayStoreModule, which loads before SettingsModule injects it
        var gatewayRoutingEngine = bean(GatewayRoutingEngine.class);
        registerModelContextWindowProvider(gatewayRoutingEngine);
        bind(GeminiFileService.class);
        var videoUnderstandingService = bind(GeminiVideoUnderstandingService.class);
        bind(UnderstandVideoTool.VideoUnderstandingService.class, videoUnderstandingService);
        var geminiApiKey = property("gemini.api.key").orElse(null);
        if (geminiApiKey != null && !geminiApiKey.isBlank()) {
            bean(GeminiFileService.class).configure(new GeminiFilesClient(null, geminiApiKey));
        }
        bind(GatewayModelDiscoveryService.class);
        bind(GatewayModelService.class);
        bind(GatewayProviderService.class);
        var routingPolicyService = bind(GatewayRoutingPolicyService.class);
        onStartup(routingPolicyService::warnIfEnabledWithUnpooledProviders);
        bind(GatewayCallAuditService.class);
        // media pricing must be bound before MediaJobService: core-ng bind() resolves @Inject eagerly and
        // GatewayModule loads before TraceModule (which owns ModelPricingService)
        bind(MediaPricingService.class);
        var costSettler = bind(MediaCostSettler.class);
        bind(MediaJobArtifactStore.class);
        bind(MediaPosterService.class);
        var mediaJobService = bind(MediaJobService.class);
        var gatewayModelFailover = bind(GatewayModelFailover.class);
        var overflowCircuitBreaker = bind(new GatewayOverflowCircuitBreaker());
        var upstreamHttp1Only = !"false".equalsIgnoreCase(property("sys.gateway.upstream.http1").orElse("true"));
        LOGGER.info("gateway upstream http1Only={}", upstreamHttp1Only);
        var gatewayProxyService = bind(GatewayProxyService.class);
        gatewayProxyService.configureUpstreamHttp1Only(upstreamHttp1Only);
        bindGatewayMediaProvider(gatewayRoutingEngine, gatewaySecretProtector, mediaJobService, costSettler);
        bindGatewayDecisionProvider(gatewayRoutingEngine, gatewaySecretProtector);
        bind(MediaArtifactService.class);
        schedule().fixedRate("media-artifact-materialization", bind(MediaArtifactMaterializationJob.class), Duration.ofMinutes(1));
        registerGatewayProviderRoutes();
        registerGatewayModelRoutes();
        registerGatewayProxyRoutes();
        bindGatewayLLMProvider(gatewayRoutingEngine, gatewaySecretProtector, gatewayModelFailover, overflowCircuitBreaker, upstreamHttp1Only);
        bind(ImageModelCompareService.class);
        api().service(MediaJobWebService.class, bind(MediaJobWebServiceImpl.class));
        http().route(HTTPMethod.GET, "/api/media-jobs/:id/content", bind(MediaJobContentController.class)::content);
    }

    private void bindGatewayLLMProvider(GatewayRoutingEngine gatewayRoutingEngine, GatewaySecretProtector gatewaySecretProtector,
                                        GatewayModelFailover gatewayModelFailover, GatewayOverflowCircuitBreaker overflowCircuitBreaker,
                                        boolean upstreamHttp1Only) {
        var llmProviders = bean(LLMProviders.class);
        var fallbackLLMProvider = llmProviders.getProviderTypes().isEmpty() ? null : llmProviders.getProvider();
        var gatewayLLMConfig = fallbackLLMProvider == null ? new LLMProviderConfig(null, null, null) : new LLMProviderConfig(fallbackLLMProvider.config);
        gatewayLLMConfig.setHttp1Only(upstreamHttp1Only);
        var gatewayLLMProvider = new GatewayLLMProvider(gatewayLLMConfig, gatewayRoutingEngine, gatewaySecretProtector,
                fallbackLLMProvider, gatewayModelFailover, overflowCircuitBreaker);
        gatewayLLMProvider.setModalityRegistry(new GatewayModalityRegistry(gatewayRoutingEngine));
        if (fallbackLLMProvider != null) {
            gatewayLLMProvider.setTracer(fallbackLLMProvider.getTracer());
        } else {
            try {
                gatewayLLMProvider.setTracer(bean(LLMTracer.class));
            } catch (Error e) {
                LOGGER.info("no LLMTracer configured, gateway LLM calls run untraced");
            }
        }
        bind(gatewayLLMProvider);
        llmProviders.addProvider(LLMProviderType.GATEWAY, gatewayLLMProvider);
        llmProviders.setDefaultProvider(LLMProviderType.GATEWAY);
    }

    /** Agents size their compression budget from the gateway's per-model context window. */
    private void registerModelContextWindowProvider(GatewayRoutingEngine gatewayRoutingEngine) {
        LLMModelContextRegistry.setExternalContextWindowProvider(modelId -> {
            var config = gatewayRoutingEngine.modelConfig(modelId);
            return config == null || config.contextWindow == null ? 0 : config.contextWindow.intValue();
        });
    }

    private void bindGatewayMediaProvider(GatewayRoutingEngine routingEngine, GatewaySecretProtector secretProtector,
                                          MediaJobService mediaJobService, MediaCostSettler costSettler) {
        var mediaProvider = new GatewayMediaProvider(routingEngine, secretProtector, mediaJobService, costSettler);
        bind(GatewayMediaProvider.class, mediaProvider);
        bind(MediaProvider.class, mediaProvider);
        bind(GatewayTranscriptionProvider.class);
        bind(GatewaySpeechSynthesisProvider.class);
    }

    private void bindGatewayDecisionProvider(GatewayRoutingEngine routingEngine, GatewaySecretProtector secretProtector) {
        var decisionProvider = new GatewayDecisionProvider(routingEngine, secretProtector);
        bind(GatewayDecisionProvider.class, decisionProvider);
        bind(DecisionProvider.class, decisionProvider);
    }

    private void registerGatewayProviderRoutes() {
        api().service(GatewayProviderWebService.class, bind(GatewayProviderWebServiceImpl.class));
        // the routing policy API is registered by GatewayTrafficAlertModule: its overflow guard reads
        // persisted traces and alerts through the notification pipeline, both of which load later
    }

    private void registerGatewayModelRoutes() {
        api().service(GatewayModelWebService.class, bind(GatewayModelWebServiceImpl.class));
        bind(HubModelService.class);
        api().service(HubModelWebService.class, bind(HubModelWebServiceImpl.class));
        bind(HubMediaModelService.class);
        api().service(HubMediaModelWebService.class, bind(HubMediaModelWebServiceImpl.class));
        bind(HubDecisionModelService.class);
        api().service(HubDecisionModelWebService.class, bind(HubDecisionModelWebServiceImpl.class));
        api().service(HubMediaUnderstandingWebService.class, bind(HubMediaUnderstandingWebServiceImpl.class));
    }

    private void registerGatewayProxyRoutes() {
        var gatewayProxyController = bind(GatewayProxyController.class);
        var gatewayImageController = bind(GatewayImageController.class);
        var gatewayVideoController = bind(GatewayVideoController.class);
        http().route(HTTPMethod.GET, "/api/gateway/v1/models", gatewayProxyController::models);
        http().route(HTTPMethod.POST, "/api/gateway/v1/chat/completions", gatewayProxyController::chatCompletions);
        http().route(HTTPMethod.POST, "/api/gateway/v1/responses", gatewayProxyController::responses);
        http().route(HTTPMethod.POST, "/api/gateway/v1/messages", gatewayProxyController::messages);
        http().route(HTTPMethod.POST, "/api/gateway/v1/messages/count_tokens", gatewayProxyController::messageCountTokens);
        http().route(HTTPMethod.POST, "/api/gateway/v1/images/generations", gatewayImageController::generate);
        http().route(HTTPMethod.POST, "/api/gateway/v1/images/edits", gatewayImageController::edit);
        http().route(HTTPMethod.POST, "/api/gateway/v1/videos", gatewayVideoController::generate);
        http().route(HTTPMethod.GET, "/api/gateway/v1/videos/:id", gatewayVideoController::status);
        http().route(HTTPMethod.GET, "/api/gateway/v1/videos/:id/content", gatewayVideoController::content);
        bind(GatewayDecisionInputGuard.class);
        http().route(HTTPMethod.POST, "/api/gateway/v1/decisions", bind(GatewayDecisionController.class)::decide);
        var registry = bean(SseEndpointRegistry.class);
        bind(GatewaySpendingGuard.class);
        // the body's stream flag decides, not Accept: streaming SDKs keep Accept: application/json
        registry.register(HTTPMethod.POST, "/api/gateway/v1/chat/completions", GatewayChatCompletionsSseEvent.class,
                bind(GatewayChatCompletionsChannelListener.class), SseRouteGate.BODY_STREAM_FLAG);
        registry.register(HTTPMethod.POST, "/api/gateway/v1/responses", GatewayResponsesSseEvent.class,
                bind(GatewayResponsesChannelListener.class), SseRouteGate.BODY_STREAM_FLAG);
        registry.register(HTTPMethod.POST, "/api/gateway/v1/messages", GatewayMessagesSseEvent.class,
                bind(GatewayMessagesChannelListener.class), SseRouteGate.BODY_STREAM_FLAG);
    }
}
