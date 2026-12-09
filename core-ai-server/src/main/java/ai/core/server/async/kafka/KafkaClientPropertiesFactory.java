package ai.core.server.async.kafka;

import ai.core.server.async.AsyncErrorCodes;
import ai.core.server.async.AsyncKafkaControl;
import core.framework.web.exception.BadRequestException;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.errors.AuthenticationException;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;

/**
 * Validates Admin Kafka connection settings and builds Apache Kafka client {@link Properties}
 * without exposing raw credentials in error responses or logs.
 *
 * @author xander
 */
public final class KafkaClientPropertiesFactory {
    public static final Set<String> ALLOWED_PROTOCOLS = Set.of("PLAINTEXT", "SSL", "SASL_PLAINTEXT", "SASL_SSL");
    public static final Set<String> ALLOWED_MECHANISMS = Set.of("PLAIN", "SCRAM-SHA-256", "SCRAM-SHA-512");
    private static final Pattern TOPIC_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{1,249}$");

    public static String normalizeProtocol(String protocol) {
        var value = protocol == null || protocol.isBlank()
                ? AsyncKafkaControl.DEFAULT_SECURITY_PROTOCOL
                : protocol.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_PROTOCOLS.contains(value)) {
            throw new BadRequestException("unsupported security_protocol: " + value, AsyncErrorCodes.INVALID_REQUEST);
        }
        return value;
    }

    public static String normalizeMechanism(String protocol, String mechanism) {
        if (!isSaslProtocol(protocol)) return null;
        if (mechanism == null || mechanism.isBlank()) {
            throw new BadRequestException("sasl_mechanism is required for " + protocol, AsyncErrorCodes.INVALID_REQUEST);
        }
        var value = mechanism.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_MECHANISMS.contains(value)) {
            throw new BadRequestException("unsupported sasl_mechanism: " + value, AsyncErrorCodes.INVALID_REQUEST);
        }
        return value;
    }

    public static boolean isSaslProtocol(String protocol) {
        return protocol != null && protocol.startsWith("SASL_");
    }

    public static String validateOptionalTopic(String topic, String fieldName) {
        if (topic == null || topic.isBlank()) return null;
        var trimmed = topic.trim();
        if (!TOPIC_PATTERN.matcher(trimmed).matches() || ".".equals(trimmed) || "..".equals(trimmed)) {
            throw new BadRequestException("invalid Kafka topic name for " + fieldName, AsyncErrorCodes.INVALID_REQUEST);
        }
        return trimmed;
    }

    public static Map<String, Object> baseClientConfigs(String bootstrapServers, String securityProtocol, String saslMechanism,
                                                        String saslUsername, String plainPassword) {
        if (bootstrapServers == null || bootstrapServers.isBlank()) {
            throw new BadRequestException("bootstrap_servers is required", AsyncErrorCodes.INVALID_REQUEST);
        }
        var protocol = normalizeProtocol(securityProtocol);
        var configs = new LinkedHashMap<String, Object>();
        configs.put(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers.trim());
        configs.put(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, protocol);
        if (isSaslProtocol(protocol)) {
            var mechanism = normalizeMechanism(protocol, saslMechanism);
            if (saslUsername == null || saslUsername.isBlank()) {
                throw new BadRequestException("sasl_username is required for " + protocol, AsyncErrorCodes.INVALID_REQUEST);
            }
            if (plainPassword == null || plainPassword.isBlank()) {
                throw new BadRequestException("sasl_password is required for " + protocol, AsyncErrorCodes.INVALID_REQUEST);
            }
            configs.put(SaslConfigs.SASL_MECHANISM, mechanism);
            configs.put(SaslConfigs.SASL_JAAS_CONFIG, buildJaasConfig(mechanism, saslUsername.trim(), plainPassword));
        }
        return configs;
    }

    public static Map<String, Object> fromControl(AsyncKafkaControl control, String plainPassword) {
        return baseClientConfigs(control.bootstrapServers, control.securityProtocol,
                control.saslMechanism, control.saslUsername, plainPassword);
    }

    public static String safeErrorCode(Throwable error) {
        var root = unwrap(error);
        if (root instanceof AuthenticationException) return "KAFKA_AUTH_FAILED";
        if (root instanceof AuthorizationException) return "KAFKA_AUTHORIZATION_FAILED";
        if (root instanceof UnknownTopicOrPartitionException) return "KAFKA_UNKNOWN_TOPIC";
        if (root instanceof TimeoutException || root instanceof java.util.concurrent.TimeoutException) {
            return "KAFKA_TIMEOUT";
        }
        if (root instanceof IllegalArgumentException || root instanceof BadRequestException) {
            return "KAFKA_CONFIG_INVALID";
        }
        return "KAFKA_BROKER_UNREACHABLE";
    }

    private static String buildJaasConfig(String mechanism, String username, String password) {
        var loginModule = "PLAIN".equals(mechanism)
                ? "org.apache.kafka.common.security.plain.PlainLoginModule"
                : "org.apache.kafka.common.security.scram.ScramLoginModule";
        return loginModule + " required username=\"" + escapeJaas(username)
                + "\" password=\"" + escapeJaas(password) + "\";";
    }

    private static String escapeJaas(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cursor = error;
        while (cursor instanceof ExecutionException && cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        return cursor;
    }

    private KafkaClientPropertiesFactory() {
    }
}
