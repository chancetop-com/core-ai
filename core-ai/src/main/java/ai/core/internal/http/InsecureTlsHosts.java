package ai.core.internal.http;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Hosts whose TLS certificate is accepted without verification. Empty by default: every certificate is
 * verified. An entry is an explicit opt-out for a self-signed endpoint, and it never weakens the
 * connections to any other host.
 * <p>
 * Hosts are looked up on every handshake, so clients built before the configuration was read still honor it.
 *
 * @author stephen
 */
public final class InsecureTlsHosts {
    /** Comma separated host names, {@code *} matches any characters: {@code my-service,*.internal}. */
    public static final String PROPERTY = "tls.insecure.hosts";

    private static final Logger LOGGER = LoggerFactory.getLogger(InsecureTlsHosts.class);
    private static final Set<String> ALLOWED = ConcurrentHashMap.newKeySet();
    private static volatile List<Pattern> configured = List.of();
    private static volatile Supplier<? extends Collection<String>> source = List::of;

    public static void configure(@Nullable String hosts) {
        var entries = hosts == null ? List.<String>of() : Arrays.stream(hosts.split(","))
                .map(InsecureTlsHosts::normalize)
                .filter(host -> !host.isEmpty())
                .toList();
        configured = entries.stream().map(InsecureTlsHosts::glob).toList();
        if (!entries.isEmpty()) LOGGER.info("tls certificate verification is disabled for hosts: {}", entries);
    }

    /** Hosts that can change at runtime, such as servers the user signed in to with an insecure opt-in. */
    public static void source(Supplier<? extends Collection<String>> hosts) {
        source = hosts;
    }

    public static void allow(@Nullable String host) {
        if (host != null && !host.isBlank()) ALLOWED.add(normalize(host));
    }

    /** The host of a URL in the form a TLS session reports it, or null when the URL has none. */
    @Nullable
    public static String hostOf(@Nullable String url) {
        if (url == null) return null;
        try {
            var host = URI.create(url.trim()).getHost();
            return host == null ? null : normalize(host);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static boolean matches(@Nullable String host) {
        if (host == null) return false;
        var name = normalize(host);
        return ALLOWED.contains(name)
                || configured.stream().anyMatch(pattern -> pattern.matcher(name).matches())
                || source.get().contains(name);
    }

    static void reset() {
        ALLOWED.clear();
        configured = List.of();
        source = List::of;
    }

    private static String normalize(String host) {
        var name = host.trim().toLowerCase(Locale.ROOT);
        return name.startsWith("[") && name.endsWith("]") ? name.substring(1, name.length() - 1) : name;
    }

    private static Pattern glob(String host) {
        return Pattern.compile(Arrays.stream(host.split("\\*", -1)).map(Pattern::quote).reduce((left, right) -> left + ".*" + right).orElseThrow());
    }

    private InsecureTlsHosts() {
    }
}
