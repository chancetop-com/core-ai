package ai.core.server.async.kafka;

import ai.core.api.server.async.TestAdminKafkaResponse;
import ai.core.server.async.AsyncKafkaControl;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Runs short-lived {@link Admin} connectivity, cluster-id, and topic metadata preflight checks for
 * both the Admin test endpoint and {@link KafkaRuntimeSupervisor} startup verification.
 *
 * @author xander
 */
public class KafkaConnectionTester {
    private static final int REQUEST_TIMEOUT_MS = 3000;
    private static final int API_TIMEOUT_MS = 4000;
    private static final long FUTURE_TIMEOUT_SECONDS = 5;

    private static TestAdminKafkaResponse.CheckItem check(String name, boolean ok, String detail) {
        var item = new TestAdminKafkaResponse.CheckItem();
        item.name = name;
        item.ok = ok;
        item.detail = detail;
        return item;
    }

    private final Function<Map<String, Object>, Admin> adminFactory;

    public KafkaConnectionTester() {
        this(Admin::create);
    }

    KafkaConnectionTester(Function<Map<String, Object>, Admin> adminFactory) {
        this.adminFactory = adminFactory;
    }

    @SuppressFBWarnings("REC_CATCH_EXCEPTION")
    public TestAdminKafkaResponse test(ConnectionDraft draft, String lockedClusterId) {
        var response = new TestAdminKafkaResponse();
        var checks = new ArrayList<TestAdminKafkaResponse.CheckItem>();
        response.checks = checks;

        Map<String, Object> configs;
        try {
            configs = adminConfigs(draft);
        } catch (RuntimeException e) {
            response.ok = Boolean.FALSE;
            response.errorCode = KafkaClientPropertiesFactory.safeErrorCode(e);
            response.errorMessage = e.getMessage();
            checks.add(check("configuration", false, e.getMessage()));
            return response;
        }

        try (var admin = adminFactory.apply(configs)) {
            var cluster = admin.describeCluster();
            var clusterId = cluster.clusterId().get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            var nodes = cluster.nodes().get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            response.clusterId = clusterId;
            response.brokerCount = nodes != null ? nodes.size() : 0;
            checks.add(check("broker_connection", true, "connected to " + response.brokerCount + " broker(s), cluster_id=" + clusterId));

            boolean clusterOk = verifyClusterMatch(lockedClusterId, clusterId, checks);
            boolean reqTopicOk = verifyTopic(admin, draft.requestTopic(), "request_topic", checks);
            boolean resTopicOk = verifyTopic(admin, draft.resultTopic(), "result_topic", checks);
            boolean allOk = clusterOk && reqTopicOk && resTopicOk;
            response.ok = allOk;
            if (!allOk) {
                response.errorCode = "KAFKA_PREFLIGHT_FAILED";
                response.errorMessage = "one or more Kafka preflight checks failed";
            }
            return response;
        } catch (Exception e) {
            response.ok = Boolean.FALSE;
            response.errorCode = KafkaClientPropertiesFactory.safeErrorCode(e);
            response.errorMessage = "Kafka connection check failed (" + response.errorCode + ")";
            checks.add(check("broker_connection", false, response.errorCode));
            return response;
        }
    }

    public String verifyClusterId(AsyncKafkaControl control, String plainPassword) {
        var configs = KafkaClientPropertiesFactory.fromControl(control, plainPassword);
        applyAdminTimeouts(configs);
        try (var admin = adminFactory.apply(configs)) {
            var clusterId = admin.describeCluster().clusterId().get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (control.clusterId != null && !control.clusterId.isBlank() && !control.clusterId.equals(clusterId)) {
                throw new ClusterIdMismatchException("cluster_id mismatch");
            }
            return clusterId;
        } catch (ClusterIdMismatchException e) {
            throw e;
        } catch (Exception e) {
            throw new KafkaVerificationException(KafkaClientPropertiesFactory.safeErrorCode(e), e);
        }
    }

    private Map<String, Object> adminConfigs(ConnectionDraft draft) {
        var configs = KafkaClientPropertiesFactory.baseClientConfigs(
                draft.bootstrapServers(), draft.securityProtocol(), draft.saslMechanism(),
                draft.saslUsername(), draft.plainPassword());
        applyAdminTimeouts(configs);
        return configs;
    }

    private void applyAdminTimeouts(Map<String, Object> configs) {
        configs.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, REQUEST_TIMEOUT_MS);
        configs.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, API_TIMEOUT_MS);
        configs.put(AdminClientConfig.RETRIES_CONFIG, 0);
        configs.put(AdminClientConfig.CONNECTIONS_MAX_IDLE_MS_CONFIG, (int) Duration.ofSeconds(10).toMillis());
    }

    private boolean verifyClusterMatch(String lockedClusterId, String actualClusterId,
                                       List<TestAdminKafkaResponse.CheckItem> checks) {
        if (lockedClusterId == null || lockedClusterId.isBlank()) return true;
        if (lockedClusterId.equals(actualClusterId)) {
            checks.add(check("cluster_id_lock", true, "matches locked cluster_id " + lockedClusterId));
            return true;
        }
        checks.add(check("cluster_id_lock", false,
                "cluster_id mismatch: expected " + lockedClusterId + ", got " + actualClusterId));
        return false;
    }

    @SuppressFBWarnings("REC_CATCH_EXCEPTION")
    private boolean verifyTopic(Admin admin, String topic, String checkName,
                                List<TestAdminKafkaResponse.CheckItem> checks) {
        if (topic == null || topic.isBlank()) return true;
        try {
            var validated = KafkaClientPropertiesFactory.validateOptionalTopic(topic, checkName);
            var descriptions = admin.describeTopics(List.of(validated))
                    .allTopicNames().get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            var description = descriptions.get(validated);
            if (description == null) {
                checks.add(check(checkName, false, "topic not found: " + validated));
                return false;
            }
            checks.add(check(checkName, true, "topic " + validated + " exists (" + description.partitions().size() + " partitions)"));
            return true;
        } catch (Exception e) {
            var code = KafkaClientPropertiesFactory.safeErrorCode(e);
            checks.add(check(checkName, false, "topic check failed (" + code + ")"));
            return false;
        }
    }

    public record ConnectionDraft(String bootstrapServers, String securityProtocol, String saslMechanism,
                                  String saslUsername, String plainPassword, String requestTopic, String resultTopic) {
    }

    public static class ClusterIdMismatchException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ClusterIdMismatchException(String message) {
            super(message);
        }
    }

    public static class KafkaVerificationException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String safeErrorCode;

        public KafkaVerificationException(String safeErrorCode, Throwable cause) {
            super("Kafka verification failed: " + safeErrorCode, cause);
            this.safeErrorCode = safeErrorCode;
        }

        public String safeErrorCode() {
            return safeErrorCode;
        }
    }
}
