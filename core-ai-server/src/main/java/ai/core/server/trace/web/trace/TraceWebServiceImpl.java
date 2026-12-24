package ai.core.server.trace.web.trace;

import ai.core.api.server.trace.GenerationsRequest;
import ai.core.api.server.trace.ListSpansResponse;
import ai.core.api.server.trace.ListTraceFacetsRequest;
import ai.core.api.server.trace.ListTraceFacetsResponse;
import ai.core.api.server.trace.ListTraceScopeUsersResponse;
import ai.core.api.server.trace.ListTracesRequest;
import ai.core.api.server.trace.ListTracesResponse;
import ai.core.api.server.trace.SessionSummaryView;
import ai.core.api.server.trace.SpanStatusView;
import ai.core.api.server.trace.SpanTypeView;
import ai.core.api.server.trace.SpanView;
import ai.core.api.server.trace.TraceAccountView;
import ai.core.api.server.trace.TraceFacetView;
import ai.core.api.server.trace.TraceStatusView;
import ai.core.api.server.trace.TraceView;
import ai.core.api.server.trace.TraceWebService;
import ai.core.server.domain.RunStatus;
import ai.core.server.gateway.GatewayProviderStore;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.run.AgentRunStore;
import ai.core.server.trace.domain.Span;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.service.TraceAccessControl;
import ai.core.server.trace.service.TraceAgentRunLink;
import ai.core.server.trace.service.TraceListFilter;
import ai.core.server.trace.service.TracePreviewExtractor;
import ai.core.server.trace.service.TraceService;
import ai.core.server.trace.service.TraceVisibility;
import ai.core.server.trace.service.TraceVisibilityResolver;
import ai.core.server.util.SessionIds;
import ai.core.server.web.auth.AuthContext;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.NotFoundException;
import core.framework.web.exception.UnauthorizedException;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * @author stephen
 */
@PermissionsRequired(PermissionCodes.TRACE_VIEW)
public class TraceWebServiceImpl implements TraceWebService {
    private static SpanView toSpanView(Span span) {
        var view = new SpanView();
        view.id = span.id;
        view.traceId = span.traceId;
        view.userId = span.userId;
        view.spanId = span.spanId;
        view.parentSpanId = span.parentSpanId;
        view.name = span.name;
        view.type = span.type != null ? SpanTypeView.valueOf(span.type.name()) : null;
        view.model = span.model;
        view.resolvedModel = span.resolvedModel;
        view.providerId = span.providerId;
        view.input = span.input;
        view.output = span.output;
        view.inputTokens = span.inputTokens;
        view.outputTokens = span.outputTokens;
        view.cachedTokens = span.cachedTokens;
        view.costUsd = span.costUsd;
        view.costSource = span.costSource;
        view.pricingModelId = span.pricingModelId;
        view.inputPricePer1MTokens = span.inputPricePer1MTokens;
        view.outputPricePer1MTokens = span.outputPricePer1MTokens;
        view.durationMs = span.durationMs;
        view.status = span.status != null ? SpanStatusView.valueOf(span.status.name()) : null;
        view.errorMessage = span.errorMessage;
        view.attributes = span.attributes;
        view.startedAt = span.startedAt;
        view.completedAt = span.completedAt;
        view.createdAt = span.createdAt;
        return view;
    }

    private static Long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static Double toDouble(Object value) {
        return value instanceof Number number ? number.doubleValue() : null;
    }

    @Inject
    TraceService traceService;
    @Inject
    TraceAccessControl traceAccessControl;
    @Inject
    TraceVisibilityResolver traceVisibilityResolver;
    @Inject
    UserStore userStore;
    @Inject
    GatewayProviderStore gatewayProviderStore;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    WebContext webContext;

    @Override
    public ListTracesResponse list(ListTracesRequest request) {
        var scope = callerScope();
        var filter = parseFilter(request);
        scope.visibility().applyTo(filter, filter.userId);
        filter.offset = Math.max(request.offset == null ? 0 : request.offset, 0);
        // lower bound matters: non-positive limit means "no limit" at the store layer and would bypass the cap
        filter.limit = Math.clamp(request.limit == null ? 20 : request.limit, 1, 200);
        var traces = traceService.list(filter).stream()
                .filter(trace -> !traceAccessControl.isInternalDerivedSession(trace.sessionId))
                .toList();
        var response = new ListTracesResponse();
        response.traces = toTraceViews(traces);
        response.total = countTotal(filter);
        return response;
    }

    // total is best-effort: a failing count query must not break the list,
    // so the frontend falls back to prev/next paging on -1
    private long countTotal(TraceListFilter filter) {
        try {
            return traceService.count(filter);
        } catch (Exception e) {
            return -1;
        }
    }

    @Override
    public ListTraceFacetsResponse facets(ListTraceFacetsRequest request) {
        var scope = callerScope();
        if (request.field == null || request.field.isEmpty()) {
            throw new BadRequestException("missing field parameter");
        }
        var filter = parseFilter(request);
        scope.visibility().applyTo(filter, filter.userId);
        var rows = traceService.facets(request.field, filter);
        var facets = rows.stream().map(row -> {
            var view = new TraceFacetView();
            view.value = (String) row.get("value");
            view.count = ((Number) row.get("count")).intValue();
            return view;
        }).toList();
        var response = new ListTraceFacetsResponse();
        response.facets = facets;
        return response;
    }

    @Override
    public ListSpansResponse generations(GenerationsRequest request) {
        var scope = callerScope();
        int offset = request.offset == null ? 0 : request.offset;
        int limit = request.limit == null ? 20 : request.limit;
        var spans = traceService.generations(offset, limit, request.model, scope.visibility().scopedUserIdsOrNull());
        var response = new ListSpansResponse();
        response.spans = spans.stream().map(TraceWebServiceImpl::toSpanView).toList();
        return response;
    }

    @Override
    public ListTraceScopeUsersResponse scopeUsers() {
        var userId = AuthContext.userId(webContext);
        if (userId == null) throw new UnauthorizedException("unauthorized");
        var response = new ListTraceScopeUsersResponse();
        response.users = traceVisibilityResolver.visibleUsers(userId).stream().map(user -> {
            var view = new TraceAccountView();
            view.userId = user.id;
            view.name = user.name;
            view.email = user.email;
            view.role = user.role;
            view.userType = user.userType;
            view.status = user.status;
            return view;
        }).toList();
        return response;
    }

    @Override
    public SessionSummaryView sessionSummary(String sessionId) {
        var scope = callerScope();
        if (traceAccessControl.isInternalDerivedSession(sessionId)) {
            throw new NotFoundException("session summary not found");
        }
        var summary = traceService.sessionSummary(sessionId, scope.visibility().scopedUserIdsOrNull());
        if (summary == null) throw new NotFoundException("session summary not found");
        var view = new SessionSummaryView();
        view.sessionId = (String) summary.get("session_id");
        view.sessionIdDerived = SessionIds.isDerived(view.sessionId);
        view.traceCount = toLong(summary.get("trace_count"));
        view.totalTokens = toLong(summary.get("total_tokens"));
        view.totalCachedTokens = toLong(summary.get("total_cached_tokens"));
        view.totalCostUsd = toDouble(summary.get("total_cost_usd"));
        view.totalDurationMs = toLong(summary.get("total_duration_ms"));
        view.errorCount = toLong(summary.get("error_count"));
        view.userId = (String) summary.get("user_id");
        view.lastTraceAt = summary.get("last_trace_at") != null ? summary.get("last_trace_at").toString() : null;
        view.firstTraceAt = summary.get("first_trace_at") != null ? summary.get("first_trace_at").toString() : null;
        view.firstRequest = (String) summary.get("first_request");
        view.account = accountFor(view.userId, new HashMap<>());
        return view;
    }

    @Override
    public TraceView get(String traceId) {
        var scope = callerScope();
        var trace = traceService.getWithPayload(traceId);
        if (!canRead(trace, scope)) throw new NotFoundException("trace not found");
        var view = toTraceView(trace, new HashMap<>(), false, agentRunStatuses(List.of(trace)));
        view.providerName = providerName(view.providerId);
        return view;
    }

    @Override
    public ListSpansResponse spans(String traceId) {
        var scope = callerScope();
        var trace = traceService.get(traceId);
        if (!canRead(trace, scope)) throw new NotFoundException("trace not found");
        var spans = traceService.spans(trace.traceId);
        var response = new ListSpansResponse();
        var providerNames = new HashMap<String, String>();
        response.spans = spans.stream().map(span -> toSpanViewWithProvider(span, providerNames)).toList();
        return response;
    }

    @Override
    public SpanView span(String traceId, String spanId) {
        var scope = callerScope();
        var trace = traceService.get(traceId);
        if (!canRead(trace, scope)) throw new NotFoundException("trace not found");
        var span = traceService.span(trace.traceId, spanId);
        if (span == null) throw new NotFoundException("span not found");
        return toSpanViewWithProvider(span, new HashMap<>());
    }

    private SpanView toSpanViewWithProvider(Span span, Map<String, String> providerNames) {
        var view = toSpanView(span);
        if (view.providerId != null && !view.providerId.isBlank()) {
            view.providerName = providerNames.computeIfAbsent(view.providerId, this::providerName);
        }
        return view;
    }

    // null for an unknown/deleted provider: the id alone is shown rather than an invented name
    private String providerName(String providerId) {
        if (providerId == null || providerId.isBlank()) return null;
        return gatewayProviderStore.get(providerId).map(provider -> provider.name).orElse(null);
    }

    private TraceListFilter parseFilter(ListTracesRequest params) {
        var filter = new TraceListFilter();
        filter.q = params.q;
        filter.name = params.name;
        filter.type = params.type;
        filter.source = params.source;
        filter.agentName = params.agentName;
        filter.model = params.model;
        filter.status = params.status;
        filter.sessionId = params.sessionId;
        filter.userId = params.userId;
        // range takes precedence over startFrom/startTo when present
        var range = params.range;
        if (range != null && !range.isEmpty()) {
            var from = relativeRangeStart(range);
            if (from != null) filter.startFrom = from;
        } else {
            filter.startFrom = parseDateTime(params.startFrom);
            filter.startTo = parseDateTime(params.startTo);
        }
        return filter;
    }

    private TraceListFilter parseFilter(ListTraceFacetsRequest params) {
        var filter = new TraceListFilter();
        filter.q = params.q;
        filter.name = params.name;
        filter.type = params.type;
        filter.source = params.source;
        filter.agentName = params.agentName;
        filter.model = params.model;
        filter.status = params.status;
        filter.sessionId = params.sessionId;
        filter.userId = params.userId;
        var range = params.range;
        if (range != null && !range.isEmpty()) {
            var from = relativeRangeStart(range);
            if (from != null) filter.startFrom = from;
        } else {
            filter.startFrom = parseDateTime(params.startFrom);
            filter.startTo = parseDateTime(params.startTo);
        }
        return filter;
    }

    private ZonedDateTime relativeRangeStart(String range) {
        var now = ZonedDateTime.now();
        return switch (range) {
            case "15m" -> now.minusMinutes(15);
            case "1h" -> now.minusHours(1);
            case "24h" -> now.minusHours(24);
            case "7d" -> now.minusDays(7);
            case "30d" -> now.minusDays(30);
            default -> null;
        };
    }

    private ZonedDateTime parseDateTime(String value) {
        if (value == null || value.isEmpty()) return null;
        return ZonedDateTime.parse(value);
    }

    private CallerScope callerScope() {
        var userId = AuthContext.userId(webContext);
        if (userId == null) throw new UnauthorizedException("unauthorized");
        return new CallerScope(userId, traceVisibilityResolver.resolve(userId));
    }

    private boolean canRead(Trace trace, CallerScope scope) {
        return traceAccessControl.canRead(trace, scope.userId(), scope.visibility());
    }

    private List<TraceView> toTraceViews(List<Trace> traces) {
        var accountCache = new HashMap<String, TraceAccountView>();
        var runStatuses = agentRunStatuses(traces);
        return traces.stream().map(trace -> toTraceView(trace, accountCache, true, runStatuses)).toList();
    }

    private Map<String, RunStatus> agentRunStatuses(List<Trace> traces) {
        var runIds = traces.stream().map(TraceAgentRunLink::runIdOf).filter(Objects::nonNull).distinct().toList();
        return runIds.isEmpty() ? Map.of() : agentRunStore.findStatuses(runIds);
    }

    // summary views replace the full input/output payload with a short preview to keep list responses small
    private TraceView toTraceView(Trace trace, Map<String, TraceAccountView> accountCache, boolean summary,
                                  Map<String, RunStatus> runStatuses) {
        var view = new TraceView();
        view.id = trace.id;
        view.traceId = trace.traceId;
        view.name = trace.name;
        view.model = trace.model;
        view.resolvedModel = trace.resolvedModel;
        view.providerId = trace.providerId;
        view.type = trace.type;
        view.source = trace.source;
        view.agentName = trace.agentName;
        view.agentId = trace.agentId;
        view.sessionId = trace.sessionId;
        view.sessionIdDerived = SessionIds.isDerived(trace.sessionId);
        var agentRunId = TraceAgentRunLink.runIdOf(trace);
        view.agentRunId = agentRunId;
        if (agentRunId != null) {
            var runStatus = runStatuses.get(agentRunId);
            view.agentRunStatus = runStatus != null ? runStatus.name() : null;
        }
        view.userId = trace.userId;
        view.status = trace.status != null ? TraceStatusView.valueOf(trace.status.name()) : null;
        view.errorMessage = trace.errorMessage;
        if (summary) {
            view.preview = TracePreviewExtractor.extract(trace.input);
        } else {
            view.input = trace.input;
            view.output = trace.output;
        }
        view.metadata = trace.metadata;
        view.inputTokens = trace.inputTokens;
        view.outputTokens = trace.outputTokens;
        view.totalTokens = trace.totalTokens;
        view.cachedTokens = trace.cachedTokens;
        view.costUsd = trace.costUsd;
        view.durationMs = trace.durationMs;
        view.startedAt = trace.startedAt;
        view.completedAt = trace.completedAt;
        view.createdAt = trace.createdAt;
        view.updatedAt = trace.updatedAt;
        view.account = accountFor(trace.userId, accountCache);
        return view;
    }

    private TraceAccountView accountFor(String userId, Map<String, TraceAccountView> accountCache) {
        if (userId == null || userId.isEmpty()) return null;
        return accountCache.computeIfAbsent(userId, id -> {
            var view = new TraceAccountView();
            view.userId = id;
            userStore.get(id).ifPresent(user -> {
                view.name = user.name;
                view.email = user.email;
                view.role = user.role;
                view.userType = user.userType;
                view.status = user.status;
            });
            return view;
        });
    }

    private record CallerScope(String userId, TraceVisibility visibility) {
    }
}
