package ai.core.server.gateway;

import ai.core.decision.DecisionInputParser;
import ai.core.decision.DecisionRequest;
import ai.core.server.settings.SystemSettingsService;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;

import java.net.InetAddress;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Enforces gateway-side multimodal decision input guardrails: feature toggle, payload/block limits,
 * P0 rejection of inline base64 data, and inbound media URI host/network checks.
 *
 * @author stephen
 */
public class GatewayDecisionInputGuard {
    static final int MAX_REQUEST_BODY_BYTES = 1024 * 1024;
    static final int MAX_GATEWAY_TEXT_LENGTH = 256_000;

    static Set<String> parseAllowedHosts(String configured) {
        if (configured == null || configured.isBlank()) return Set.of();
        var hosts = new LinkedHashSet<String>();
        for (var raw : configured.split(",")) {
            var trimmed = raw.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) hosts.add(trimmed);
        }
        return hosts.isEmpty() ? Set.of() : Set.copyOf(hosts);
    }

    @Inject
    SystemSettingsService systemSettingsService;

    private final Function<String, InetAddress[]> dnsResolver;

    public GatewayDecisionInputGuard() {
        this(null);
    }

    GatewayDecisionInputGuard(Function<String, InetAddress[]> dnsResolver) {
        this.dnsResolver = dnsResolver;
    }

    void validateBodySize(byte[] body) {
        if (body != null && body.length > MAX_REQUEST_BODY_BYTES) {
            throw new BadRequestException("decision request body exceeds max size (1 MB)", "INPUT_LIMIT_EXCEEDED");
        }
    }

    void validate(DecisionRequest request) {
        if (!request.hasInputs()) {
            if (request.state() != null && request.state().length() > MAX_GATEWAY_TEXT_LENGTH) {
                throw new BadRequestException("decision text input exceeds max length", "INPUT_LIMIT_EXCEEDED");
            }
            return;
        }
        try {
            DecisionInputParser.validateNoInlineData(request.inputs());
            DecisionInputParser.validateBlockLimits(request.inputs(), MAX_GATEWAY_TEXT_LENGTH);
        } catch (DecisionInputParser.InvalidInputException e) {
            throw new BadRequestException(e.getMessage(), e.code(), e);
        }
        if (!request.hasMediaBlocks()) return;
        var settings = systemSettingsService == null ? null : systemSettingsService.current();
        if (settings == null || !Boolean.TRUE.equals(settings.decisionMultimodalEnabled)) {
            throw new BadRequestException("multimodal decision input is currently disabled", "MULTIMODAL_DISABLED");
        }
        var allowedHosts = parseAllowedHosts(settings.decisionMultimodalAllowedUriHosts);
        for (var block : request.inputs()) {
            if (block.isMedia()) {
                GatewayNetworkGuard.validatePublicMediaUri(block.uri(), allowedHosts, dnsResolver);
            }
        }
    }
}
