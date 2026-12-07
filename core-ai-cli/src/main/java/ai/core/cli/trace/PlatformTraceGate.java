package ai.core.cli.trace;

import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProvider;
import ai.core.llm.providers.LiteLLMProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Decides whether a turn's trace may be uploaded: the platform only stores calls it mediated itself, so a
 * turn served by a direct provider must never be copied to core-ai-server.
 *
 * <p>Three endpoints must agree, because they can drift apart in a long-lived session:
 * <ul>
 *   <li>the provider's own endpoint — where this turn's requests actually go;</li>
 *   <li>{@code RuntimeAuthConfig.serverUrl()} — the active login's LLM proxy endpoint (already including
 *       {@code /api/cli/v1});</li>
 *   <li>the endpoint the trace uploader was bound to when the collector was mounted. The uploader pins its
 *       server and key at construction, so switching servers inside a CLI session would otherwise upload the
 *       new server's conversation to the old one.</li>
 * </ul>
 *
 * <p>Fail-closed: anything that cannot be decided suppresses the upload. Only a plain "this is a direct
 * provider" mismatch is an expected outcome; everything else is logged as a warning.
 *
 * @author stephen
 */
public final class PlatformTraceGate {
    private static final Logger LOGGER = LoggerFactory.getLogger(PlatformTraceGate.class);

    /** Internal execution-context key; the "__" prefix keeps it out of tool argument payloads. */
    public static final String SUPPRESSED_KEY = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "trace.suppressed";

    /**
     * Canonical form for endpoint comparison: lowercase scheme and host, default port dropped, repeated
     * slashes in the path collapsed and a trailing slash removed. The path keeps its case — only scheme and
     * host are case-insensitive. Returns null when the value cannot be parsed, which the caller treats as
     * "cannot decide".
     */
    static String normalize(String value) {
        if (value == null) return null;
        var trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            return null;
        }
        var scheme = uri.getScheme();
        var host = uri.getHost();
        if (scheme == null || host == null) return null;
        var normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        var normalizedHost = host.toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        if (port == 80 && "http".equals(normalizedScheme)) port = -1;
        if (port == 443 && "https".equals(normalizedScheme)) port = -1;
        var path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/{2,}", "/").replaceAll("/+$", "");
        var normalized = new StringBuilder(normalizedScheme).append("://").append(normalizedHost);
        if (port != -1) normalized.append(':').append(port);
        return normalized.append(path).toString();
    }

    private static String describe(LLMProvider provider) {
        return provider == null ? "none" : provider.getClass().getSimpleName();
    }

    private final Supplier<String> activeProxyEndpoint;
    private final String uploaderProxyEndpoint;

    /**
     * @param activeProxyEndpoint  live value of the active login's LLM proxy endpoint, already including the proxy path
     * @param uploaderProxyEndpoint proxy endpoint derived from the server URL the trace uploader was bound to
     */
    public PlatformTraceGate(Supplier<String> activeProxyEndpoint, String uploaderProxyEndpoint) {
        this.activeProxyEndpoint = activeProxyEndpoint;
        this.uploaderProxyEndpoint = uploaderProxyEndpoint;
    }

    public Decision decide(ExecutionContext context) {
        try {
            var provider = context == null ? null : context.getLlmProvider();
            if (!(provider instanceof LiteLLMProvider litellm)) {
                return Decision.anomalous("no platform provider on the execution context (provider=" + describe(provider) + ")");
            }
            var actual = normalize(litellm.endpoint());
            if (actual == null) {
                return Decision.anomalous("provider endpoint is not a usable URL: " + litellm.endpoint());
            }
            var active = normalize(activeProxyEndpoint.get());
            if (active == null) {
                return Decision.anomalous("no active platform endpoint configured (logged out?)");
            }
            if (!actual.equals(active)) {
                return Decision.expectedDirect("provider endpoint " + actual + " is not the platform endpoint " + active + " (direct provider)");
            }
            var bound = normalize(uploaderProxyEndpoint);
            if (bound == null) {
                return Decision.anomalous("trace uploader endpoint is not a usable URL: " + uploaderProxyEndpoint);
            }
            if (!actual.equals(bound)) {
                return Decision.anomalous("trace uploader is bound to " + bound + " but the active platform endpoint is " + active
                        + "; restart the session after switching servers");
            }
            return Decision.ALLOWED;
        } catch (Throwable t) {
            LOGGER.warn("platform trace gate failed, suppressing upload", t);
            return Decision.anomalous("gate failed: " + t);
        }
    }

    /**
     * @param allowed    whether the turn's trace may be uploaded
     * @param reason     why it was suppressed; null when allowed
     * @param unexpected true when the suppression is not the plain direct-provider case and deserves a warning
     */
    public record Decision(boolean allowed, String reason, boolean unexpected) {
        static final Decision ALLOWED = new Decision(true, null, false);

        /** The turn runs on a provider that simply is not the platform: the normal case this gate exists for. */
        static Decision expectedDirect(String reason) {
            return new Decision(false, reason, false);
        }

        /** The gate could not decide, or the endpoints drifted apart: worth a warning. */
        static Decision anomalous(String reason) {
            return new Decision(false, reason, true);
        }
    }
}
