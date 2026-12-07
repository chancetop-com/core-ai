package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import ai.core.sse.RawSseChannel;
import core.framework.api.http.HTTPStatus;
import core.framework.http.HTTPResponse;
import core.framework.web.Response;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Executes EXTERNAL-plane attempt plans for {@link GatewayProxyService}, providing per-attempt
 * upstream request rebuilds, pre-first-event failover for streaming and non-streaming calls,
 * shared cooldown and overflow circuit-breaker updates, and terminal quota exhaustion mapping.
 *
 * @author stephen
 */
final class GatewayProxyPolicyExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayProxyPolicyExecutor.class);

    GatewayRoute resolveFirstRoute(GatewayProxyService service, String requestedModel, GatewayEndpointType endpoint) {
        var failover = service.modelFailover();
        var overflowAllowed = !service.overflowCircuitBreaker().isOpen();
        var plan = service.routingEngine.planAttempts(requestedModel, endpoint, GatewayTrafficPlane.EXTERNAL,
                failover::isUnhealthy, failover::isQuotaCooledDown, overflowAllowed);
        var first = plan.orderedAttempts().getFirst();
        return new GatewayRoute(first.provider(), first.upstreamModel(), first.modelConfig());
    }

    Response proxy(GatewayProxyService service, ProxyInvocation invocation) {
        var breaker = service.overflowCircuitBreaker();
        var lease = breaker.acquireLease();
        try {
            return proxyWithLease(service, invocation, lease);
        } finally {
            breaker.releaseLease(lease);
        }
    }

    void streamToChannel(GatewayProxyService service, ProxyInvocation invocation, RawSseChannel<?> channel) {
        var breaker = service.overflowCircuitBreaker();
        var lease = breaker.acquireLease();
        try {
            streamToChannelWithLease(service, invocation, channel, lease);
        } finally {
            breaker.releaseLease(lease);
        }
    }

    private Response proxyWithLease(GatewayProxyService service, ProxyInvocation invocation,
                                    GatewayOverflowCircuitBreaker.OverflowLease lease) {
        var requestBody = service.parseBody(invocation.body());
        var requestedModel = service.string(requestBody.get("model"));
        var stream = Boolean.TRUE.equals(requestBody.get("stream"));
        var context = planContext(service, requestBody, requestedModel, invocation.endpoint(), lease);
        var firstCall = buildCall(service, context, context.candidates().getFirst());
        var traceRequest = new GatewayAgentTrace.TraceRequest(invocation.endpoint(), invocation.userId(),
                invocation.body(), invocation.sessionId(), invocation.agentName());
        var spans = GatewayAgentTrace.startSpans(service.telemetryConfig, firstCall, traceRequest,
                routing(context, context.candidates().getFirst(), null));
        var span = spans.llm();
        GatewayAgentTrace.synthesizeToolSpans(service.telemetryConfig, traceRequest, span);
        var activeCall = new AtomicReference<>(firstCall);
        try {
            if (stream) {
                var result = executeBufferedStream(service, context, span, activeCall);
                span.setStatus(StatusCode.OK);
                return result;
            }
            return executeNonStreaming(service, context, span, activeCall);
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getMessage());
            spans.root().setStatus(StatusCode.ERROR, e.getMessage());
            LOGGER.error("gateway {} upstream request failed, uri={}", invocation.endpoint().path,
                    activeCall.get().request().uri, e);
            throw e;
        } finally {
            GatewayAgentTrace.endSpans(spans);
        }
    }

    private void streamToChannelWithLease(GatewayProxyService service, ProxyInvocation invocation,
                                          RawSseChannel<?> channel,
                                          GatewayOverflowCircuitBreaker.OverflowLease lease) {
        var requestBody = service.parseBody(invocation.body());
        var requestedModel = service.string(requestBody.get("model"));
        var stream = Boolean.TRUE.equals(requestBody.get("stream"));
        var context = planContext(service, requestBody, requestedModel, invocation.endpoint(), lease);
        var firstCall = buildCall(service, context, context.candidates().getFirst());
        var traceRequest = new GatewayAgentTrace.TraceRequest(invocation.endpoint(), invocation.userId(),
                invocation.body(), invocation.sessionId(), invocation.agentName());
        var spans = GatewayAgentTrace.startSpans(service.telemetryConfig, firstCall, traceRequest,
                routing(context, context.candidates().getFirst(), null));
        var span = spans.llm();
        GatewayAgentTrace.synthesizeToolSpans(service.telemetryConfig, traceRequest, span);
        var activeCall = new AtomicReference<>(firstCall);
        try {
            if (!stream) {
                executeNonStreamingToChannel(service, context, channel, span, activeCall);
                return;
            }
            executeStreamingToChannel(service, context, channel, span, activeCall);
            span.setStatus(StatusCode.OK);
        } catch (RuntimeException e) {
            if (AnthropicMessagesBridge.active(invocation.endpoint(), activeCall.get().provider())) {
                AnthropicMessagesBridge.sendStreamError(channel, e);
            }
            span.setStatus(StatusCode.ERROR, e.getMessage());
            spans.root().setStatus(StatusCode.ERROR, e.getMessage());
            LOGGER.error("gateway {} upstream request failed, uri={}", invocation.endpoint().path,
                    activeCall.get().request().uri, e);
            throw e;
        } finally {
            GatewayAgentTrace.endSpans(spans);
        }
    }

    private Response executeNonStreaming(GatewayProxyService service, PlanContext context,
                                         Span span, AtomicReference<GatewayUpstreamCall> activeCall) {
        var result = runNonStreamingLoop(service, context, span, activeCall);
        var call = result.call();
        var upstream = result.upstream();
        var bridge = AnthropicMessagesBridge.active(context.endpoint(), call.provider());
        if (!result.overflowAttempted() && result.classification().terminalQuotaExhaustion()) {
            var serialized = service.writeJson(GatewayProxyAttemptSupport.terminalQuotaExhaustedBody(context.endpoint()));
            GatewayProxyTrace.output(span, new String(serialized, StandardCharsets.UTF_8));
            GatewayProxyTrace.markUpstreamStatus(span, HTTPStatus.FORBIDDEN.code);
            return GatewayProxyAttemptSupport.terminalQuotaExhaustedResponse(upstream, serialized);
        }
        GatewayProxyTrace.recordUsage(span, upstream.body);
        var outbound = bridge ? AnthropicMessagesBridge.responseBody(upstream, call.requestedModel()) : upstream.body;
        GatewayProxyTrace.output(span, new String(outbound == null ? new byte[0] : outbound, StandardCharsets.UTF_8));
        GatewayProxyTrace.markUpstreamStatus(span, upstream.statusCode);
        if (bridge) return service.jsonResponse(outbound, upstream.statusCode, upstream);
        return service.response(upstream);
    }

    private void executeNonStreamingToChannel(GatewayProxyService service, PlanContext context,
                                              RawSseChannel<?> channel, Span span,
                                              AtomicReference<GatewayUpstreamCall> activeCall) {
        var result = runNonStreamingLoop(service, context, span, activeCall);
        var call = result.call();
        var upstream = result.upstream();
        var bridge = AnthropicMessagesBridge.active(context.endpoint(), call.provider());
        GatewayProxyTrace.recordUsage(span, upstream.body);
        var outbound = bridge ? AnthropicMessagesBridge.responseBody(upstream, call.requestedModel()) : upstream.body;
        var outboundText = new String(outbound == null ? new byte[0] : outbound, StandardCharsets.UTF_8);
        GatewayProxyTrace.output(span, outboundText);
        GatewayProxyTrace.markUpstreamStatus(span, upstream.statusCode);
        if (bridge && upstream.statusCode >= 400) {
            // the SSE route is already committed as 200; report the failure with the protocol's
            // own error event so the Anthropic client can parse it
            channel.sendRawEvent("error", outboundText);
        } else {
            channel.sendRawData(outboundText);
        }
    }

    private NonStreamingResult runNonStreamingLoop(GatewayProxyService service, PlanContext context,
                                                   Span span, AtomicReference<GatewayUpstreamCall> activeCall) {
        var candidates = context.candidates();
        boolean overflowAttempted = false;
        int index = 0;
        String failureReason = null;

        while (index < candidates.size()) {
            var attempt = candidates.get(index);
            var call = index == 0 ? activeCall.get() : buildCall(service, context, attempt);
            activeCall.set(call);
            if (index > 0) GatewayAgentTrace.updateAttempt(span, call, routing(context, attempt, failureReason));
            if (attempt.crossPoolOverflow()) overflowAttempted = true;
            try {
                var upstream = service.execute(call.request(), call.provider());
                var classification = GatewayUpstreamErrorClassifier.classify(upstream, context.quotaKeywords());
                if (classification.category() == GatewayUpstreamErrorClassifier.Category.SUCCESS) {
                    recordSuccess(service, context, attempt, failureReason);
                    return new NonStreamingResult(call, upstream, classification, overflowAttempted);
                }
                recordFailure(service, context, attempt, classification);
                var nextIndex = GatewayUpstreamErrorClassifier.nextEligibleAttemptIndex(
                        candidates, index, classification, context.overflowTrigger(), GatewayTrafficPlane.EXTERNAL);
                if (nextIndex < 0) {
                    return new NonStreamingResult(call, upstream, classification, overflowAttempted);
                }
                logSwitch(attempt, candidates.get(nextIndex), index, candidates.size(), context.endpoint(),
                        "statusCode=" + upstream.statusCode);
                failureReason = crossPoolReason(candidates.get(nextIndex), classification);
                index = nextIndex;
            } catch (RuntimeException e) {
                var classification = GatewayUpstreamErrorClassifier.classify(e, context.quotaKeywords());
                recordFailure(service, context, attempt, classification);
                var nextIndex = GatewayUpstreamErrorClassifier.nextEligibleAttemptIndex(
                        candidates, index, classification, context.overflowTrigger(), GatewayTrafficPlane.EXTERNAL);
                if (nextIndex < 0) throw e;
                logSwitch(attempt, candidates.get(nextIndex), index, candidates.size(), context.endpoint(), e.getMessage());
                failureReason = crossPoolReason(candidates.get(nextIndex), classification);
                index = nextIndex;
            }
        }
        throw new IllegalStateException("gateway proxy failover exhausted every attempt without a result");
    }

    private void executeStreamingToChannel(GatewayProxyService service, PlanContext context,
                                           RawSseChannel<?> channel, Span span,
                                           AtomicReference<GatewayUpstreamCall> activeCall) {
        var candidates = context.candidates();
        int index = 0;
        String failureReason = null;

        while (index < candidates.size()) {
            var attempt = candidates.get(index);
            var call = index == 0 ? activeCall.get() : buildCall(service, context, attempt);
            activeCall.set(call);
            if (index > 0) GatewayAgentTrace.updateAttempt(span, call, routing(context, attempt, failureReason));
            var bridge = AnthropicMessagesBridge.active(context.endpoint(), call.provider());
            var emitted = new GatewayProxyAttemptSupport.FirstEventGuard();
            try {
                if (bridge) {
                    GatewayProxyAttemptSupport.streamAnthropicEvents(service, call, channel, span, emitted);
                } else {
                    GatewayProxyAttemptSupport.streamEvents(service, call, channel, span, emitted);
                }
                recordSuccess(service, context, attempt, failureReason);
                return;
            } catch (RuntimeException e) {
                // core-ng HTTPClientImpl.sse() discards the error body and only surfaces statusCode=<code>
                // in HTTPClientException's message, so streaming classification relies on the status code
                // and transport error type without issuing a second HTTP call.
                var classification = GatewayUpstreamErrorClassifier.classify(e, context.quotaKeywords());
                recordFailure(service, context, attempt, classification);
                if (emitted.isEmitted()) throw e;
                var nextIndex = GatewayUpstreamErrorClassifier.nextEligibleAttemptIndex(
                        candidates, index, classification, context.overflowTrigger(), GatewayTrafficPlane.EXTERNAL);
                if (nextIndex < 0) throw e;
                logSwitch(attempt, candidates.get(nextIndex), index, candidates.size(), context.endpoint(), e.getMessage());
                failureReason = crossPoolReason(candidates.get(nextIndex), classification);
                index = nextIndex;
            }
        }
        throw new IllegalStateException("gateway proxy stream failover exhausted every attempt without a result");
    }

    private Response executeBufferedStream(GatewayProxyService service, PlanContext context,
                                           Span span, AtomicReference<GatewayUpstreamCall> activeCall) {
        var candidates = context.candidates();
        int index = 0;
        String failureReason = null;

        while (index < candidates.size()) {
            var attempt = candidates.get(index);
            var call = index == 0 ? activeCall.get() : buildCall(service, context, attempt);
            activeCall.set(call);
            if (index > 0) GatewayAgentTrace.updateAttempt(span, call, routing(context, attempt, failureReason));
            var emitted = new GatewayProxyAttemptSupport.FirstEventGuard();
            try {
                var response = GatewayProxyAttemptSupport.bufferedStream(service, call, span, context.endpoint(), emitted);
                recordSuccess(service, context, attempt, failureReason);
                return response;
            } catch (RuntimeException e) {
                // core-ng HTTPClientImpl.sse() discards the error body; classify using parsed statusCode / exception type
                var classification = GatewayUpstreamErrorClassifier.classify(e, context.quotaKeywords());
                recordFailure(service, context, attempt, classification);
                if (emitted.isEmitted()) throw e;
                var nextIndex = GatewayUpstreamErrorClassifier.nextEligibleAttemptIndex(
                        candidates, index, classification, context.overflowTrigger(), GatewayTrafficPlane.EXTERNAL);
                if (nextIndex < 0) throw e;
                logSwitch(attempt, candidates.get(nextIndex), index, candidates.size(), context.endpoint(), e.getMessage());
                failureReason = crossPoolReason(candidates.get(nextIndex), classification);
                index = nextIndex;
            }
        }
        throw new IllegalStateException("gateway proxy buffered stream failover exhausted every attempt without a result");
    }

    private PlanContext planContext(GatewayProxyService service, Map<String, Object> requestBody,
                                    String requestedModel, GatewayEndpointType endpoint,
                                    GatewayOverflowCircuitBreaker.OverflowLease lease) {
        var failover = service.modelFailover();
        var plan = service.routingEngine.planAttempts(requestedModel, endpoint, GatewayTrafficPlane.EXTERNAL,
                failover::isUnhealthy, failover::isQuotaCooledDown, lease.allowed());
        var candidates = GatewayProxyAttemptSupport.filterSupportedCandidates(plan.orderedAttempts(), requestBody);
        var policy = service.routingEngine.currentPolicy();
        var rule = service.routingEngine.planeRule(policy, GatewayTrafficPlane.EXTERNAL);
        var quotaKeywords = policy != null && policy.quotaErrorKeywords != null && !policy.quotaErrorKeywords.isEmpty()
                ? policy.quotaErrorKeywords
                : GatewayRoutingPolicyService.DEFAULT_QUOTA_ERROR_KEYWORDS;
        var overflowTrigger = rule != null && hasText(rule.overflowTrigger)
                ? rule.overflowTrigger
                : GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        return new PlanContext(requestBody, requestedModel, endpoint, candidates, policy,
                quotaKeywords, overflowTrigger, plan.overflowReason(), plan.primaryPools(), lease);
    }

    private GatewayRoutingTrace routing(PlanContext context, PlannedAttempt attempt, String failureReason) {
        return GatewayRoutingTrace.of(GatewayTrafficPlane.EXTERNAL, attempt, context.primaryPools(),
                context.overflowReason(), failureReason);
    }

    private String crossPoolReason(PlannedAttempt next, GatewayUpstreamErrorClassifier.Classification classification) {
        return next.crossPoolOverflow() ? GatewayUpstreamErrorClassifier.crossPoolReason(classification) : null;
    }

    private GatewayUpstreamCall buildCall(GatewayProxyService service, PlanContext context, PlannedAttempt attempt) {
        var route = new GatewayRoute(attempt.provider(), attempt.upstreamModel(), attempt.modelConfig());
        return service.buildUpstreamCall(context.requestBody(), context.endpoint(), context.requestedModel(), route);
    }

    private void recordSuccess(GatewayProxyService service, PlanContext context, PlannedAttempt attempt, String failureReason) {
        service.modelFailover().recordSuccess(GatewayModelFailover.providerKey(attempt.provider()), attempt.modelId());
        if (attempt.crossPoolOverflow()) {
            service.overflowCircuitBreaker().recordOverflowSuccess(context.lease());
            var fallbackReason = routing(context, attempt, failureReason).fallbackReason();
            LOGGER.info("gateway proxy cross-pool attempt succeeded, pool={}, provider={}, model={}, stage={}, crossPoolOverflow=true, overflowReason={}",
                    attempt.pool(), attempt.provider().name, attempt.modelId(), attempt.stage(), fallbackReason);
            service.trafficAlertService().onOverflowServed(GatewayTrafficPlane.EXTERNAL, attempt, fallbackReason);
        }
    }

    private void recordFailure(GatewayProxyService service, PlanContext context, PlannedAttempt attempt,
                               GatewayUpstreamErrorClassifier.Classification classification) {
        if (classification.shouldRecordCooldown()) {
            service.modelFailover().recordFailure(GatewayModelFailover.providerKey(attempt.provider()), attempt.modelId(), classification.isQuota());
        }
        if (attempt.crossPoolOverflow() && classification.isQuota()) {
            var breaker = service.overflowCircuitBreaker();
            if (breaker.recordOverflowQuotaFailure(context.lease(), context.policy())) {
                var snapshot = breaker.snapshot(context.policy());
                service.trafficAlertService().onBreakerOpened(snapshot.consecutiveQuotaFailures(), snapshot.openMinutes());
            }
        }
        if (classification.isAuthError()) {
            // a rejected credential is a configuration problem: no candidate switch follows, but the operator
            // has to learn which provider to repair
            service.trafficAlertService().onAuthError(GatewayTrafficPlane.EXTERNAL, attempt,
                    classification.statusCode(), context.endpoint().id);
        }
    }

    private void logSwitch(PlannedAttempt from, PlannedAttempt to, int index, int total,
                           GatewayEndpointType endpoint, String reason) {
        LOGGER.warn("gateway proxy attempt failed before emitting output, switching candidate, fromPool={}, toPool={}, "
                        + "model={}, toModel={}, fromStage={}, toStage={}, crossPoolOverflow={}, attempt={}/{}, endpoint={}, reason={}",
                from.pool(), to.pool(), from.modelId(), to.modelId(), from.stage(), to.stage(),
                to.crossPoolOverflow(), index + 1, total, endpoint.id, reason);
    }

    record ProxyInvocation(byte[] body, GatewayEndpointType endpoint, String userId, String sessionId, String agentName) {
    }

    private record PlanContext(Map<String, Object> requestBody, String requestedModel, GatewayEndpointType endpoint,
                               List<PlannedAttempt> candidates, GatewayRoutingPolicyConfig policy,
                               List<String> quotaKeywords, String overflowTrigger, String overflowReason,
                               List<String> primaryPools, GatewayOverflowCircuitBreaker.OverflowLease lease) {
    }

    private record NonStreamingResult(GatewayUpstreamCall call, HTTPResponse upstream,
                                      GatewayUpstreamErrorClassifier.Classification classification,
                                      boolean overflowAttempted) {
    }
}
