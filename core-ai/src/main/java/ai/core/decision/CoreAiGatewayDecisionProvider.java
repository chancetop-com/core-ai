package ai.core.decision;

import core.framework.http.HTTPRequest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * The core-ai server's decision gateway ({@code /api/gateway/v1/decisions}). Requests are authenticated
 * with the signed-in user's hub token, so the same provider works in the CLI, the desktop engine and any
 * other hub client without a per-vendor key.
 *
 * @author stephen
 */
public class CoreAiGatewayDecisionProvider extends SystemOneDecisionProvider {
    private static final String CLIENT_HEADER = "X-Core-AI-Client";
    private static final String SESSION_HEADER = "x-session-id";
    private static final long UNAVAILABLE_BACKOFF_MS = 60_000L;

    private final String sessionId;
    private final BooleanSupplier catalogHasModels;
    private final AtomicLong unavailableUntilMs;

    public CoreAiGatewayDecisionProvider(String url, String token) {
        this(url, token, null, null, new AtomicLong());
    }

    public CoreAiGatewayDecisionProvider(String url, String token, String sessionId) {
        this(url, token, sessionId, null, new AtomicLong());
    }

    public CoreAiGatewayDecisionProvider(String url, String token, BooleanSupplier catalogHasModels) {
        this(url, token, null, catalogHasModels, new AtomicLong());
    }

    private CoreAiGatewayDecisionProvider(String url, String token, String sessionId,
                                          BooleanSupplier catalogHasModels, AtomicLong unavailableUntilMs) {
        super(url, token, "Authorization", "/decisions", Map.of(CLIENT_HEADER, "cli"));
        this.sessionId = sessionId;
        this.catalogHasModels = catalogHasModels;
        this.unavailableUntilMs = unavailableUntilMs;
    }

    public CoreAiGatewayDecisionProvider withSessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank() || sessionId.equals(this.sessionId)) return this;
        return new CoreAiGatewayDecisionProvider(baseUrl(), credential(), sessionId, catalogHasModels, unavailableUntilMs);
    }

    @Override
    public boolean isAvailable() {
        if (catalogHasModels != null && catalogHasModels.getAsBoolean()) {
            unavailableUntilMs.set(0L);
            return true;
        }
        return System.currentTimeMillis() >= unavailableUntilMs.get();
    }

    @Override
    public DecisionResponse decide(DecisionRequest request, DecisionOptions options) {
        try {
            var response = super.decide(request, options);
            unavailableUntilMs.set(0L);
            return response;
        } catch (DecisionException e) {
            if (isMissingGatewayDecisionModel(e)) {
                unavailableUntilMs.set(System.currentTimeMillis() + UNAVAILABLE_BACKOFF_MS);
            }
            throw e;
        }
    }

    @Override
    protected Map<String, Object> requestBody(DecisionRequest request) {
        if (!request.hasInputs()) return super.requestBody(request);
        var body = new LinkedHashMap<String, Object>();
        if (request.model() != null && !request.model().isBlank()) body.put("model", request.model().trim());
        body.put("input", DecisionInputParser.toWireMaps(request.inputs()));
        body.put("questions", questions(request.questions()));
        return body;
    }

    @Override
    DecisionUsage usage(Object value) {
        if (!(value instanceof Map<?, ?> usage)) return null;
        var base = super.usage(value);
        if (base == null) return null;
        return new DecisionUsage(base.inputTokens(), base.outputTokens(),
                DecisionInputParser.parseInputTokensByModality(usage.get("input_tokens_by_modality")));
    }

    @Override
    protected void setHeaders(HTTPRequest request) {
        super.setHeaders(request);
        if (sessionId != null && !sessionId.isBlank()) request.headers.put(SESSION_HEADER, sessionId);
    }

    private boolean isMissingGatewayDecisionModel(DecisionException error) {
        if (error.statusCode() != 400 || error.getMessage() == null) return false;
        var message = error.getMessage();
        return message.contains("no enabled gateway") || message.contains("model is required");
    }
}
