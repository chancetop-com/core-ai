package ai.core.server.sandbox.kubernetes;

import ai.core.internal.http.PatchedHTTPClientBuilder;
import core.framework.http.HTTPClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * HTTP client for the Kubernetes API server. Its certificate is signed by the cluster's private CA, which
 * Kubernetes mounts next to the service account token, so that CA is trusted on top of the public ones.
 * An API server reached from outside its cluster has to be listed in {@code tls.insecure.hosts}.
 *
 * @author stephen
 */
public final class KubernetesHttpClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(KubernetesHttpClient.class);
    private static final Path CLUSTER_CA_PATH = Path.of("/var/run/secrets/kubernetes.io/serviceaccount/ca.crt");
    private static final Pattern CERTIFICATE = Pattern.compile("-----BEGIN CERTIFICATE-----[^-]+-----END CERTIFICATE-----");

    public static HTTPClient create(int timeoutSeconds) {
        return create(timeoutSeconds, CLUSTER_CA_PATH);
    }

    static HTTPClient create(int timeoutSeconds, Path caPath) {
        var builder = new PatchedHTTPClientBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .timeout(Duration.ofSeconds(timeoutSeconds));
        certificates(caPath).forEach(builder::trust);
        return builder.build();
    }

    /** The file is a bundle: it carries both the old and the new CA while the cluster rotates it. */
    private static List<String> certificates(Path caPath) {
        if (!Files.isReadable(caPath)) {
            LOGGER.debug("no cluster ca certificate, path={}", caPath);
            return List.of();
        }
        try {
            return CERTIFICATE.matcher(Files.readString(caPath)).results().map(MatchResult::group).toList();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read cluster ca certificate: " + caPath, e);
        }
    }

    private KubernetesHttpClient() {
    }
}
