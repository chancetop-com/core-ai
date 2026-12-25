package ai.core.server.async.kafka;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncKafkaCommand;
import ai.core.api.server.async.AsyncKafkaRequestMessage;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncResultEventMessage;
import ai.core.api.server.async.AsyncRunView;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.server.apiuser.ApiUserService;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.async.AsyncAdmissionService;
import ai.core.server.async.AsyncErrorCodes;
import ai.core.server.async.AsyncInboxRecord;
import ai.core.server.async.AsyncInboxStore;
import ai.core.server.async.AsyncInvocationService;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.async.AsyncInvocationWorker;
import ai.core.server.async.AsyncKafkaControl;
import ai.core.server.async.AsyncKafkaDisabledException;
import ai.core.server.async.AsyncOutboxEvent;
import ai.core.server.async.AsyncOutboxStore;
import ai.core.server.async.AsyncRequestHasher;
import ai.core.server.async.AsyncTransactionRunner;
import ai.core.server.async.AsyncViewMapper;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.user.UserStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import core.framework.util.Encodings;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import core.framework.web.exception.UnauthorizedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.UUID;

/**
 * Processes individual Kafka request records into durable asynchronous invocations, deterministic
 * {@code REQUEST_REJECTED} outbox receipts, or {@code QUARANTINED} inbox poison-pill records.
 * Propagates database and infrastructure errors so the consumer pauses without advancing offsets.
 *
 * @author xander
 */
public class KafkaIngressProcessor {
    public static final int MAX_MESSAGE_BYTES = 512 * 1024;
    private static final int PREVIEW_MAX_CHARS = 256;
    private static final Logger LOGGER = LoggerFactory.getLogger(KafkaIngressProcessor.class);

    private static String sha256Hex(byte[] bytes) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return Encodings.hex(digest.digest(bytes != null ? bytes : new byte[0])).toLowerCase(Locale.ROOT);
        } catch (NoSuchAlgorithmException e) {
            throw new Error("SHA-256 not available", e);
        }
    }

    private static String safePreview(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        int len = Math.min(bytes.length, PREVIEW_MAX_CHARS);
        var text = new String(bytes, 0, len, StandardCharsets.UTF_8);
        return text.replace('\0', ' ');
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    private static RejectionDetail classifyRejection(RuntimeException error) {
        if (error instanceof ConflictException conflict) {
            return new RejectionDetail(conflict.errorCode(), conflict.getMessage(), false, null);
        }
        if (error instanceof QuotaExceededException quota) {
            return new RejectionDetail(quota.errorCode(), quota.getMessage(), true, 60);
        }
        if (error instanceof CapacityExceededException capacity) {
            return new RejectionDetail(capacity.errorCode(), capacity.getMessage(), true, capacity.retryAfterSeconds());
        }
        if (error instanceof AsyncKafkaDisabledException disabled) {
            return new RejectionDetail(disabled.errorCode(), disabled.getMessage(), true, 30);
        }
        if (error instanceof BadRequestException bad) {
            return new RejectionDetail(bad.errorCode(), bad.getMessage(), false, null);
        }
        if (error instanceof ForbiddenException forbidden) {
            return new RejectionDetail(forbidden.errorCode(), forbidden.getMessage(), false, null);
        }
        if (error instanceof UnauthorizedException unauthorized) {
            return new RejectionDetail(unauthorized.errorCode(), unauthorized.getMessage(), false, null);
        }
        if (error instanceof NotFoundException notFound) {
            return new RejectionDetail(notFound.errorCode(), notFound.getMessage(), false, null);
        }
        return new RejectionDetail(AsyncErrorCodes.INVALID_REQUEST, error.getMessage(), false, null);
    }

    @Inject
    AsyncInboxStore inboxStore;
    @Inject
    AsyncOutboxStore outboxStore;
    @Inject
    AsyncInvocationStore invocationStore;
    @Inject
    AsyncAdmissionService admissionService;
    @Inject
    AsyncInvocationService invocationService;
    @Inject
    AsyncInvocationWorker worker;
    @Inject
    AsyncOutboxDispatcher outboxDispatcher;
    @Inject
    UserStore userStore;
    @Inject
    AsyncTransactionRunner transactionRunner;

    public Disposition process(IncomingRecord record, AsyncKafkaControl control) {
        if (inboxStore.exists(record.clusterId(), record.topic(), record.partition(), record.offset())) {
            return Disposition.ALREADY_PROCESSED;
        }
        var payloadHash = sha256Hex(record.value());
        var parsed = parseOrQuarantine(record, payloadHash);
        if (parsed == null) {
            return Disposition.QUARANTINED;
        }

        var businessUserId = trimToNull(parsed.businessUserId);
        var requestId = trimToNull(parsed.requestId);
        if (businessUserId == null || requestId == null) {
            quarantine(record, businessUserId, requestId, "MISSING_ROUTING_KEYS", payloadHash);
            return Disposition.QUARANTINED;
        }

        try {
            var effectiveUserId = validateTrustedIdentity(businessUserId, trimToNull(parsed.subUserId));
            var command = parsed.command != null ? parsed.command : AsyncKafkaCommand.SUBMIT;
            if (command == AsyncKafkaCommand.CANCEL) {
                return handleCancel(record, businessUserId, effectiveUserId, requestId, payloadHash);
            }
            return handleSubmit(record, parsed, businessUserId, effectiveUserId, requestId, payloadHash);
        } catch (BadRequestException | UnauthorizedException | ForbiddenException | NotFoundException
                 | ConflictException | QuotaExceededException | CapacityExceededException
                 | AsyncKafkaDisabledException e) {
            var context = new RecordContext(record, parsed, businessUserId, requestId, payloadHash);
            recordRejectionWithReceipt(context, classifyRejection(e), control);
            return Disposition.REJECTED;
        }
    }

    private AsyncKafkaRequestMessage parseOrQuarantine(IncomingRecord record, String payloadHash) {
        if (record.value() == null || record.value().length == 0) {
            quarantine(record, null, null, "EMPTY_PAYLOAD", payloadHash);
            return null;
        }
        if (record.value().length > MAX_MESSAGE_BYTES) {
            quarantine(record, null, null, "PAYLOAD_TOO_LARGE", payloadHash);
            return null;
        }
        try {
            var json = new String(record.value(), StandardCharsets.UTF_8);
            var parsed = JsonUtil.fromJson(AsyncKafkaRequestMessage.class, json);
            if (parsed == null) {
                quarantine(record, null, null, "MALFORMED_JSON", payloadHash);
                return null;
            }
            return parsed;
        } catch (RuntimeException e) {
            quarantine(record, null, null, "MALFORMED_JSON", payloadHash);
            return null;
        }
    }

    private String validateTrustedIdentity(String businessUserId, String subUserId) {
        var manager = userStore.get(businessUserId).orElse(null);
        if (manager == null || !ApiUserService.USER_TYPE_API.equals(manager.userType) || manager.ownerId != null) {
            throw new ForbiddenException("invalid business_user_id", AsyncErrorCodes.FORBIDDEN);
        }
        if (!"active".equals(manager.status)) {
            throw new UnauthorizedException("business user is disabled");
        }
        if (subUserId == null) {
            return manager.id;
        }
        var subUser = userStore.get(subUserId).orElse(null);
        if (subUser == null || !ApiUserService.USER_TYPE_API.equals(subUser.userType)
                || !businessUserId.equals(subUser.ownerId)) {
            throw new ForbiddenException("invalid sub_user_id for business", AsyncErrorCodes.FORBIDDEN);
        }
        if (!"active".equals(subUser.status)) {
            throw new UnauthorizedException("sub user is disabled");
        }
        return subUser.id;
    }

    private Disposition handleCancel(IncomingRecord record, String businessUserId, String effectiveUserId,
                                     String requestId, String payloadHash) {
        var existing = invocationStore.findByIdempotencyKey(businessUserId, effectiveUserId, requestId).orElse(null);
        if (existing != null) {
            invocationService.cancelInvocation(existing);
        }
        inboxStore.insertIfAbsent(inboxEntry(record, businessUserId, requestId, "CANCELLED", null, payloadHash));
        return Disposition.CANCELLED;
    }

    private Disposition handleSubmit(IncomingRecord record, AsyncKafkaRequestMessage parsed, String businessUserId,
                                     String effectiveUserId, String requestId, String payloadHash) {
        var command = new AsyncAdmissionService.AdmissionCommand(
                AsyncAdmissionService.SOURCE_KAFKA,
                businessUserId,
                effectiveUserId,
                parsed.schemaVersion,
                requestId,
                parsed.correlationId,
                parsed.targetType,
                parsed.targetId,
                null,
                parsed.input,
                parsed.attachments,
                AsyncNotifyMode.KAFKA,
                parsed.timeoutSeconds,
                parsed.deadlineAt,
                parsed.metadata);
        var result = admissionService.submit(command);
        var disposition = result.deduplicated() ? "DUPLICATE" : "ACCEPTED";
        inboxStore.insertIfAbsent(inboxEntry(record, businessUserId, requestId, disposition, null, payloadHash));
        if (worker != null && !result.deduplicated()) {
            worker.wakePoller();
        }
        return result.deduplicated() ? Disposition.DUPLICATE : Disposition.ACCEPTED;
    }

    private void recordRejectionWithReceipt(RecordContext context, RejectionDetail rejection, AsyncKafkaControl control) {
        var now = ZonedDateTime.now();
        var inbox = inboxEntry(context.record(), context.businessUserId(), context.requestId(),
                "REJECTED", rejection.code(), context.payloadHash());
        var outbox = buildRejectionOutbox(context, rejection, control, now);
        transactionRunner.runInTransaction(() -> {
            inboxStore.insertIfAbsent(inbox);
            if (outbox != null) {
                outboxStore.insertIfAbsent(outbox);
            }
            return true;
        });
        if (outbox != null && outboxDispatcher != null) {
            outboxDispatcher.wake();
        }
        LOGGER.info("rejected kafka async request with outbox receipt, businessId={}, requestId={}, code={}",
                context.businessUserId(), context.requestId(), rejection.code());
    }

    private AsyncOutboxEvent buildRejectionOutbox(RecordContext context, RejectionDetail rejection,
                                                  AsyncKafkaControl control, ZonedDateTime now) {
        if (control == null || control.resultTopic == null || control.resultTopic.isBlank()) {
            return null;
        }
        var record = context.record();
        var message = buildRejectionMessage(context, rejection, now);
        var outbox = new AsyncOutboxEvent();
        outbox.eventId = message.eventId;
        outbox.dedupeKey = AsyncViewMapper.EVENT_REQUEST_REJECTED + ":" + record.clusterId() + ":"
                + record.topic() + ":" + record.partition() + ":" + record.offset();
        outbox.invocationId = message.invocationId;
        outbox.businessUserId = message.businessUserId;
        outbox.targetType = message.targetType.name();
        outbox.targetId = message.targetId;
        outbox.destination = control.resultTopic;
        outbox.partitionKey = message.correlationId != null ? message.correlationId : message.requestId;
        outbox.eventType = AsyncViewMapper.EVENT_REQUEST_REJECTED;
        outbox.statusLabel = AsyncInvocationStatus.REJECTED.name();
        outbox.payloadJson = JsonUtil.toJson(message);
        outbox.state = AsyncOutboxStore.STATE_PENDING;
        outbox.epoch = 0L;
        outbox.attempts = 0;
        outbox.availableAt = now;
        outbox.createdAt = now;
        return outbox;
    }

    private AsyncResultEventMessage buildRejectionMessage(RecordContext context, RejectionDetail rejection, ZonedDateTime now) {
        var parsed = context.parsed();
        var targetType = parsed.targetType != null ? parsed.targetType : AsyncTargetType.AGENT;
        var targetId = trimToNull(parsed.targetId) != null ? parsed.targetId.trim() : "unknown";
        var effectiveUserId = trimToNull(parsed.subUserId) != null ? parsed.subUserId.trim() : context.businessUserId();
        var correlationId = trimToNull(parsed.correlationId);
        var requestHash = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                parsed.schemaVersion != null ? parsed.schemaVersion : AsyncViewMapper.SCHEMA_VERSION,
                targetType, targetId, parsed.input, parsed.attachments, parsed.timeoutSeconds,
                AsyncNotifyMode.KAFKA, correlationId));

        var message = new AsyncResultEventMessage();
        message.schemaVersion = AsyncViewMapper.SCHEMA_VERSION;
        message.eventId = UUID.randomUUID().toString();
        message.eventType = AsyncViewMapper.EVENT_REQUEST_REJECTED;
        message.stateVersion = 1;
        message.businessUserId = context.businessUserId();
        message.effectiveUserId = effectiveUserId;
        message.invocationId = "rej-" + UUID.randomUUID();
        message.runId = null;
        message.requestId = context.requestId();
        message.requestHash = requestHash;
        message.correlationId = correlationId;
        message.targetType = targetType;
        message.targetId = targetId;
        message.status = AsyncInvocationStatus.REJECTED;
        message.metadata = parsed.metadata;
        message.occurredAt = now;
        message.error = toRejectionError(rejection);
        return message;
    }

    private AsyncRunView.AsyncErrorView toRejectionError(RejectionDetail rejection) {
        var error = new AsyncRunView.AsyncErrorView();
        error.code = rejection.code();
        error.message = rejection.message() != null ? rejection.message() : rejection.code();
        error.retryable = rejection.retryable();
        error.retryAfterSeconds = rejection.retryAfterSeconds();
        error.effectsMayHaveOccurred = Boolean.FALSE;
        return error;
    }

    private void quarantine(IncomingRecord record, String businessUserId, String requestId,
                            String errorCode, String payloadHash) {
        var entry = inboxEntry(record, businessUserId, requestId, "QUARANTINED", errorCode, payloadHash);
        entry.payloadPreview = safePreview(record.value());
        inboxStore.insertIfAbsent(entry);
        LOGGER.warn("quarantined malformed kafka request, topic={}, partition={}, offset={}, errorCode={}",
                record.topic(), record.partition(), record.offset(), errorCode);
    }

    private AsyncInboxRecord inboxEntry(IncomingRecord record, String businessUserId, String requestId,
                                        String disposition, String errorCode, String payloadHash) {
        var entry = new AsyncInboxRecord();
        entry.clusterId = record.clusterId();
        entry.topicName = record.topic();
        entry.partitionNo = record.partition();
        entry.recordOffset = record.offset();
        entry.businessUserId = businessUserId;
        entry.requestId = requestId;
        entry.disposition = disposition;
        entry.safeErrorCode = errorCode;
        entry.payloadHash = payloadHash;
        return entry;
    }

    public enum Disposition {
        ACCEPTED,
        DUPLICATE,
        CANCELLED,
        REJECTED,
        QUARANTINED,
        ALREADY_PROCESSED
    }

    public record IncomingRecord(String clusterId, String topic, int partition, long offset, byte[] value) {
    }

    private record RejectionDetail(String code, String message, boolean retryable, Integer retryAfterSeconds) {
    }

    private record RecordContext(IncomingRecord record, AsyncKafkaRequestMessage parsed, String businessUserId,
                                 String requestId, String payloadHash) {
    }
}
