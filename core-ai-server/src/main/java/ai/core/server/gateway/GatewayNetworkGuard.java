package ai.core.server.gateway;

import ai.core.decision.DecisionInputParser;
import core.framework.web.exception.BadRequestException;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

final class GatewayNetworkGuard {
    static void validateHttpUrlSyntax(String url) {
        var uri = parse(url);
        var scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new BadRequestException("baseUrl must use http or https");
        }
        var host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BadRequestException("baseUrl must include a host");
        }
    }

    static void validateOutboundUrl(String url, boolean allowPrivateNetwork) {
        var uri = parse(url);
        validateHttpUrlSyntax(url);
        if (allowPrivateNetwork) return;
        var host = uri.getHost();
        try {
            for (var address : InetAddress.getAllByName(host)) {
                if (isBlocked(address)) {
                    throw new BadRequestException("gateway provider URL resolves to a private or local address: " + address.getHostAddress());
                }
            }
        } catch (UnknownHostException e) {
            throw new BadRequestException("gateway provider host cannot be resolved: " + host, "BAD_REQUEST", e);
        }
    }

    static void validatePublicMediaUri(String rawUri, Set<String> allowedHosts) {
        validatePublicMediaUri(rawUri, allowedHosts, null);
    }

    static void validatePublicMediaUri(String rawUri, Set<String> allowedHosts,
                                       Function<String, InetAddress[]> dnsResolver) {
        URI uri;
        try {
            uri = DecisionInputParser.validateUriSchemeAndSource(rawUri);
        } catch (DecisionInputParser.InvalidInputException e) {
            throw new BadRequestException(e.getMessage(), e.code(), e);
        }
        var host = uri.getHost().toLowerCase(Locale.ROOT);
        if (allowedHosts != null && !allowedHosts.isEmpty() && !matchesAllowedHost(host, allowedHosts)) {
            throw new BadRequestException("media uri host is not in the allowed host list", "FORBIDDEN_MEDIA_URI");
        }
        InetAddress[] addresses = resolveAddresses(host, dnsResolver);
        for (var address : addresses) {
            if (isBlocked(address)) {
                throw new BadRequestException("media uri resolves to a private or blocked network address", "FORBIDDEN_MEDIA_URI");
            }
        }
    }

    private static InetAddress[] resolveAddresses(String host, Function<String, InetAddress[]> dnsResolver) {
        if (dnsResolver != null) {
            var resolved = dnsResolver.apply(host);
            if (resolved == null || resolved.length == 0) {
                throw new BadRequestException("media uri host cannot be resolved: " + host, "FORBIDDEN_MEDIA_URI");
            }
            return resolved;
        }
        try {
            return InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new BadRequestException("media uri host cannot be resolved: " + host, "FORBIDDEN_MEDIA_URI", e);
        }
    }

    private static boolean matchesAllowedHost(String host, Set<String> allowedHosts) {
        for (var entry : allowedHosts) {
            var normalized = entry.trim().toLowerCase(Locale.ROOT);
            if (normalized.isEmpty()) continue;
            if (normalized.startsWith("*.")) {
                var suffix = normalized.substring(1);
                if (host.endsWith(suffix) && host.length() > suffix.length()) return true;
            } else if (host.equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private static URI parse(String url) {
        try {
            return URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("invalid gateway provider URL: " + e.getMessage(), "BAD_REQUEST", e);
        }
    }

    private static boolean isBlocked(InetAddress address) {
        return address.isLoopbackAddress() || address.isAnyLocalAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()
                || isUniqueLocalIpv6(address) || isCarrierGradeNat(address);
    }

    // fc00::/7 unique local IPv6, not covered by isSiteLocalAddress (which only matches deprecated fec0::/10)
    private static boolean isUniqueLocalIpv6(InetAddress address) {
        var bytes = address.getAddress();
        return bytes.length == 16 && (bytes[0] & 0xFE) == 0xFC;
    }

    // 100.64.0.0/10 carrier-grade NAT range
    private static boolean isCarrierGradeNat(InetAddress address) {
        var bytes = address.getAddress();
        return bytes.length == 4 && (bytes[0] & 0xFF) == 100 && (bytes[1] & 0xC0) == 64;
    }

    private GatewayNetworkGuard() {
    }
}
