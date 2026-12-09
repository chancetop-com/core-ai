package ai.core.server.async.kafka;

import ai.core.api.server.async.AdminKafkaConfigView;
import ai.core.api.server.async.AdminKafkaMaintenanceMessages;
import ai.core.api.server.async.AdminKafkaPasswordAction;
import ai.core.api.server.async.AdminKafkaStatusView;
import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.TestAdminKafkaRequest;
import ai.core.api.server.async.TestAdminKafkaResponse;
import ai.core.api.server.async.UpdateAdminKafkaConfigRequest;
import ai.core.server.async.AsyncErrorCodes;
import ai.core.server.async.AsyncInboxRecord;
import ai.core.server.async.AsyncInboxStore;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.async.AsyncKafkaControl;
import ai.core.server.async.AsyncKafkaControlStore;
import ai.core.server.async.AsyncKafkaPodStatus;
import ai.core.server.async.AsyncKafkaPodStore;
import ai.core.server.async.AsyncOutboxEvent;
import ai.core.server.async.AsyncOutboxStore;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * Business logic for the Admin global Kafka control plane, including credential encryption,
 * optimistic revision locking, audit logging, connection preflight testing, pod convergence
 * reporting, and outbox/inbox maintenance.
 *
 * @author xander
 */
public class AdminKafkaService {
    public static final String CONFIG_VERSION_CONFLICT = "CONFIG_VERSION_CONFLICT";
    private static final int ACTIVE_POD_WINDOW_SECONDS = 35;
    private static final int MAX_LIMIT_VALUE = 100_000;

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    private static AdminKafkaConfigView toConfigView(AsyncKafkaControl control) {
        var view = new AdminKafkaConfigView();
        view.revision = control.revision != null ? control.revision : 0L;
        view.enabled = Boolean.TRUE.equals(control.enabled);
        view.inboundEnabled = Boolean.TRUE.equals(control.inboundEnabled);
        view.outboundEnabled = Boolean.TRUE.equals(control.outboundEnabled);
        view.clusterId = control.clusterId;
        view.bootstrapServers = control.bootstrapServers;
        view.securityProtocol = control.securityProtocol != null
                ? control.securityProtocol
                : AsyncKafkaControl.DEFAULT_SECURITY_PROTOCOL;
        view.saslMechanism = control.saslMechanism;
        view.saslUsername = control.saslUsername;
        view.hasSaslPassword = control.saslPasswordEnc != null && !control.saslPasswordEnc.isBlank();
        view.requestTopic = control.requestTopic;
        view.resultTopic = control.resultTopic;
        view.consumerGroupId = control.consumerGroupId != null
                ? control.consumerGroupId
                : AsyncKafkaControl.DEFAULT_CONSUMER_GROUP_ID;
        view.defaultMaxPendingPerBiz = control.maxPendingPerBiz();
        view.defaultMaxInflightPerBiz = control.maxInflightPerBiz();
        view.updatedBy = control.updatedBy;
        view.updatedAt = control.updatedAt;
        return view;
    }

    private static AdminKafkaStatusView.PodStatus toPodStatusView(AsyncKafkaPodStatus pod) {
        var view = new AdminKafkaStatusView.PodStatus();
        view.podInstance = pod.podInstance;
        view.desiredRevision = pod.desiredRevision;
        view.appliedRevision = pod.appliedRevision;
        view.inboundPhase = pod.inboundPhase;
        view.outboundPhase = pod.outboundPhase;
        view.safeErrorCode = pod.safeErrorCode;
        view.heartbeatAt = pod.heartbeatAt;
        return view;
    }

    private static AdminKafkaMaintenanceMessages.BlockedOutboxItem toBlockedItem(AsyncOutboxEvent event) {
        var item = new AdminKafkaMaintenanceMessages.BlockedOutboxItem();
        item.eventId = event.eventId;
        item.invocationId = event.invocationId;
        item.businessUserId = event.businessUserId;
        item.targetType = event.targetType;
        item.targetId = event.targetId;
        item.destination = event.destination;
        item.eventType = event.eventType;
        item.statusLabel = event.statusLabel;
        item.attempts = event.attempts != null ? event.attempts : 0;
        item.safeErrorCode = event.safeErrorCode;
        item.createdAt = event.createdAt;
        return item;
    }

    private static AdminKafkaMaintenanceMessages.QuarantinedInboxItem toQuarantinedItem(AsyncInboxRecord record) {
        var item = new AdminKafkaMaintenanceMessages.QuarantinedInboxItem();
        item.clusterId = record.clusterId;
        item.topicName = record.topicName;
        item.partitionNo = record.partitionNo;
        item.recordOffset = record.recordOffset;
        item.businessUserId = record.businessUserId;
        item.requestId = record.requestId;
        item.safeErrorCode = record.safeErrorCode;
        item.payloadHash = record.payloadHash;
        item.payloadPreview = record.payloadPreview;
        item.recordedAt = record.recordedAt;
        return item;
    }

    private static int validatePositiveLimit(Integer value, int defaultValue, String fieldName) {
        if (value == null) return defaultValue;
        if (value < 1 || value > MAX_LIMIT_VALUE) {
            throw new BadRequestException(fieldName + " must be between 1 and " + MAX_LIMIT_VALUE,
                    AsyncErrorCodes.INVALID_REQUEST);
        }
        return value;
    }

    private static String buildSafeDiff(AsyncKafkaControl previous, AsyncKafkaControl next, boolean passwordChanged) {
        var changedFields = new ArrayList<String>();
        recordDiff(changedFields, "enabled", previous.enabled, next.enabled);
        recordDiff(changedFields, "inbound_enabled", previous.inboundEnabled, next.inboundEnabled);
        recordDiff(changedFields, "outbound_enabled", previous.outboundEnabled, next.outboundEnabled);
        recordDiff(changedFields, "bootstrap_servers", previous.bootstrapServers, next.bootstrapServers);
        recordDiff(changedFields, "security_protocol", previous.securityProtocol, next.securityProtocol);
        recordDiff(changedFields, "sasl_mechanism", previous.saslMechanism, next.saslMechanism);
        recordDiff(changedFields, "sasl_username", previous.saslUsername, next.saslUsername);
        recordDiff(changedFields, "request_topic", previous.requestTopic, next.requestTopic);
        recordDiff(changedFields, "result_topic", previous.resultTopic, next.resultTopic);
        recordDiff(changedFields, "default_max_pending_per_biz", previous.defaultMaxPendingPerBiz, next.defaultMaxPendingPerBiz);
        recordDiff(changedFields, "default_max_inflight_per_biz", previous.defaultMaxInflightPerBiz, next.defaultMaxInflightPerBiz);
        if (passwordChanged) changedFields.add("sasl_password");

        var diff = new LinkedHashMap<String, Object>();
        diff.put("changed_fields", changedFields);
        diff.put("enabled", next.enabled);
        diff.put("inbound_enabled", next.inboundEnabled);
        diff.put("outbound_enabled", next.outboundEnabled);
        diff.put("password_changed", passwordChanged);
        return JsonUtil.toJson(diff);
    }

    private static void recordDiff(List<String> changed, String name, Object before, Object after) {
        if (!Objects.equals(before, after)) {
            changed.add(name);
        }
    }

    @Inject
    AsyncKafkaControlStore kafkaControlStore;
    @Inject
    AsyncKafkaPodStore podStore;
    @Inject
    AsyncOutboxStore outboxStore;
    @Inject
    AsyncInboxStore inboxStore;
    @Inject
    AsyncInvocationStore invocationStore;
    @Inject
    GatewaySecretProtector secretProtector;
    @Inject
    KafkaConnectionTester connectionTester;
    @Inject
    KafkaRuntimeSupervisor runtimeSupervisor;

    public AdminKafkaConfigView getConfig() {
        return toConfigView(kafkaControlStore.get());
    }

    public AdminKafkaConfigView updateConfig(UpdateAdminKafkaConfigRequest request, String actorId) {
        var current = kafkaControlStore.get();
        var next = buildNextControl(current, request);
        validateEnabledConfiguration(next);

        boolean passwordChanged = !Objects.equals(current.saslPasswordEnc, next.saslPasswordEnc);
        var audit = new AsyncKafkaControlStore.AuditEntry(
                actorId != null && !actorId.isBlank() ? actorId : "admin",
                determineChangeKind(current, next, passwordChanged),
                buildSafeDiff(current, next, passwordChanged));
        boolean updated = kafkaControlStore.updateWithRevision(request.expectedRevision, next, audit);
        if (!updated) {
            throw new ConflictException("Kafka configuration was modified by another administrator; refresh and retry",
                    CONFIG_VERSION_CONFLICT);
        }
        if (runtimeSupervisor != null) {
            runtimeSupervisor.triggerReconcile();
        }
        return toConfigView(kafkaControlStore.get());
    }

    public TestAdminKafkaResponse testConnection(TestAdminKafkaRequest request) {
        var current = kafkaControlStore.get();
        var protocol = KafkaClientPropertiesFactory.normalizeProtocol(request.securityProtocol);
        String plainPassword = resolveTestPassword(request, current, protocol);
        var draft = new KafkaConnectionTester.ConnectionDraft(
                request.bootstrapServers,
                protocol,
                request.saslMechanism,
                request.saslUsername,
                plainPassword,
                request.requestTopic,
                request.resultTopic);
        return connectionTester.test(draft, current.clusterId);
    }

    public AdminKafkaStatusView status() {
        var control = kafkaControlStore.get();
        var view = new AdminKafkaStatusView();
        view.desiredRevision = control.revision != null ? control.revision : 0L;
        view.enabled = Boolean.TRUE.equals(control.enabled);
        view.inboundEnabled = Boolean.TRUE.equals(control.inboundEnabled);
        view.outboundEnabled = Boolean.TRUE.equals(control.outboundEnabled);
        view.pods = podStore.listActive(ACTIVE_POD_WINDOW_SECONDS).stream()
                .map(AdminKafkaService::toPodStatusView)
                .toList();
        view.outboxPendingCount = outboxStore.countByState(AsyncOutboxStore.STATE_PENDING);
        view.outboxBlockedCount = outboxStore.countByState(AsyncOutboxStore.STATE_BLOCKED);
        view.outboxOldestPendingAgeSeconds = outboxStore.oldestPendingAgeSeconds().orElse(null);
        view.inboxQuarantinedCount = inboxStore.countQuarantined();
        view.queuedInvocationCount = invocationStore.countByStates(List.of(AsyncInvocationStatus.QUEUED));
        view.runningInvocationCount = invocationStore.countByStates(List.of(
                AsyncInvocationStatus.LEASED, AsyncInvocationStatus.RUNNING, AsyncInvocationStatus.CANCEL_REQUESTED));
        return view;
    }

    public AdminKafkaMaintenanceMessages.ListBlockedOutboxResponse listBlockedOutbox(int limit) {
        var response = new AdminKafkaMaintenanceMessages.ListBlockedOutboxResponse();
        response.items = outboxStore.listBlocked(limit).stream()
                .map(AdminKafkaService::toBlockedItem)
                .toList();
        response.total = outboxStore.countByState(AsyncOutboxStore.STATE_BLOCKED);
        return response;
    }

    public AdminKafkaMaintenanceMessages.RedriveOutboxResponse redriveOutbox(
            AdminKafkaMaintenanceMessages.RedriveOutboxRequest request) {
        int redriven;
        if (request != null && request.eventIds != null && !request.eventIds.isEmpty()) {
            redriven = outboxStore.redriveByEventIds(request.eventIds);
        } else {
            int limit = request != null && request.limit != null ? request.limit : 100;
            redriven = outboxStore.redriveBlockedBatch(limit);
        }
        var response = new AdminKafkaMaintenanceMessages.RedriveOutboxResponse();
        response.redrivenCount = redriven;
        return response;
    }

    public AdminKafkaMaintenanceMessages.ListQuarantinedInboxResponse listQuarantinedInbox(int limit) {
        var response = new AdminKafkaMaintenanceMessages.ListQuarantinedInboxResponse();
        response.items = inboxStore.listQuarantined(limit).stream()
                .map(AdminKafkaService::toQuarantinedItem)
                .toList();
        response.total = inboxStore.countQuarantined();
        return response;
    }

    private AsyncKafkaControl buildNextControl(AsyncKafkaControl current, UpdateAdminKafkaConfigRequest request) {
        var protocol = KafkaClientPropertiesFactory.normalizeProtocol(request.securityProtocol);
        var mechanism = KafkaClientPropertiesFactory.normalizeMechanism(protocol, request.saslMechanism);
        var next = new AsyncKafkaControl();
        next.enabled = Boolean.TRUE.equals(request.enabled);
        next.inboundEnabled = Boolean.TRUE.equals(request.inboundEnabled);
        next.outboundEnabled = Boolean.TRUE.equals(request.outboundEnabled);
        next.bootstrapServers = trimToNull(request.bootstrapServers);
        next.securityProtocol = protocol;
        next.saslMechanism = mechanism;
        next.saslUsername = KafkaClientPropertiesFactory.isSaslProtocol(protocol) ? trimToNull(request.saslUsername) : null;
        next.saslPasswordEnc = resolveUpdatedPasswordEnc(current.saslPasswordEnc, request, protocol);
        next.requestTopic = KafkaClientPropertiesFactory.validateOptionalTopic(request.requestTopic, "request_topic");
        next.resultTopic = KafkaClientPropertiesFactory.validateOptionalTopic(request.resultTopic, "result_topic");
        next.clusterId = Objects.equals(current.bootstrapServers, next.bootstrapServers) ? current.clusterId : null;
        next.consumerGroupId = current.consumerGroupId;
        next.defaultMaxPendingPerBiz = validatePositiveLimit(
                request.defaultMaxPendingPerBiz, current.maxPendingPerBiz(), "default_max_pending_per_biz");
        next.defaultMaxInflightPerBiz = validatePositiveLimit(
                request.defaultMaxInflightPerBiz, current.maxInflightPerBiz(), "default_max_inflight_per_biz");
        return next;
    }

    private String resolveUpdatedPasswordEnc(String currentEnc, UpdateAdminKafkaConfigRequest request, String protocol) {
        if (!KafkaClientPropertiesFactory.isSaslProtocol(protocol)) {
            return null;
        }
        var action = request.passwordAction != null ? request.passwordAction : AdminKafkaPasswordAction.KEEP;
        return switch (action) {
            case KEEP -> currentEnc;
            case CLEAR -> null;
            case REPLACE -> encryptPlainPassword(request.saslPassword);
        };
    }

    private String encryptPlainPassword(String plainPassword) {
        if (plainPassword == null || plainPassword.isBlank()) {
            throw new BadRequestException("sasl_password is required when password_action is REPLACE",
                    AsyncErrorCodes.INVALID_REQUEST);
        }
        if (secretProtector.isProtected(plainPassword)) {
            throw new BadRequestException("sasl_password must be plaintext, not an encrypted token",
                    AsyncErrorCodes.INVALID_REQUEST);
        }
        return secretProtector.protect(plainPassword);
    }

    private String resolveTestPassword(TestAdminKafkaRequest request, AsyncKafkaControl current, String protocol) {
        if (!KafkaClientPropertiesFactory.isSaslProtocol(protocol)) return null;
        if (request.saslPassword != null && !request.saslPassword.isBlank()) {
            if (secretProtector.isProtected(request.saslPassword)) {
                throw new BadRequestException("sasl_password must be plaintext, not an encrypted token",
                        AsyncErrorCodes.INVALID_REQUEST);
            }
            return request.saslPassword;
        }
        if (current.saslPasswordEnc != null && Boolean.TRUE.equals(request.useStoredPassword)) {
            return secretProtector.unprotect(current.saslPasswordEnc);
        }
        return null;
    }

    private void validateEnabledConfiguration(AsyncKafkaControl next) {
        if (!Boolean.TRUE.equals(next.enabled)) return;
        if (next.bootstrapServers == null) {
            throw new BadRequestException("bootstrap_servers is required when Kafka is enabled",
                    AsyncErrorCodes.INVALID_REQUEST);
        }
        if (KafkaClientPropertiesFactory.isSaslProtocol(next.securityProtocol)) {
            if (next.saslUsername == null) {
                throw new BadRequestException("sasl_username is required for " + next.securityProtocol,
                        AsyncErrorCodes.INVALID_REQUEST);
            }
            if (next.saslPasswordEnc == null) {
                throw new BadRequestException("sasl_password is required for " + next.securityProtocol,
                        AsyncErrorCodes.INVALID_REQUEST);
            }
        }
        if (next.requestTopic == null && Boolean.TRUE.equals(next.inboundEnabled)) {
            throw new BadRequestException("request_topic is required when inbound Kafka is enabled",
                    AsyncErrorCodes.INVALID_REQUEST);
        }
        if (next.resultTopic == null && Boolean.TRUE.equals(next.outboundEnabled)) {
            throw new BadRequestException("result_topic is required when outbound Kafka is enabled",
                    AsyncErrorCodes.INVALID_REQUEST);
        }
    }

    private String determineChangeKind(AsyncKafkaControl previous, AsyncKafkaControl next, boolean passwordChanged) {
        boolean connectionChanged = passwordChanged
                || !Objects.equals(previous.bootstrapServers, next.bootstrapServers)
                || !Objects.equals(previous.securityProtocol, next.securityProtocol)
                || !Objects.equals(previous.saslMechanism, next.saslMechanism)
                || !Objects.equals(previous.saslUsername, next.saslUsername)
                || !Objects.equals(previous.requestTopic, next.requestTopic)
                || !Objects.equals(previous.resultTopic, next.resultTopic);
        return connectionChanged ? "CONFIG_UPDATE" : "TOGGLE";
    }
}
