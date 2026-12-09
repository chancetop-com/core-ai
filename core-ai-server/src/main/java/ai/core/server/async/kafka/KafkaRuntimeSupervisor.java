package ai.core.server.async.kafka;

import ai.core.server.async.AsyncKafkaControl;
import ai.core.server.async.AsyncKafkaControlStore;
import ai.core.server.async.AsyncKafkaPodStatus;
import ai.core.server.async.AsyncKafkaPodStore;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.messaging.PodRegistry;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Supervises hot-toggleable Kafka inbound and outbound runtimes on each pod. Polls
 * {@code app.async_kafka_control} every 5 seconds, performs zero broker probes while disabled,
 * applies revision changes with drain/restart transitions, backs off on broker failures, and
 * heartbeats pod convergence state to {@code app.async_kafka_pod}.
 *
 * @author xander
 */
public class KafkaRuntimeSupervisor {
    public static final String PHASE_OFF = "OFF";
    public static final String PHASE_STARTING = "STARTING";
    public static final String PHASE_RUNNING = "RUNNING";
    public static final String PHASE_DEGRADED = "DEGRADED";
    public static final String PHASE_DRAINING = "DRAINING";

    private static final Logger LOGGER = LoggerFactory.getLogger(KafkaRuntimeSupervisor.class);
    private static final long POLL_INTERVAL_MILLIS = 5000;
    private static final long HEARTBEAT_INTERVAL_MILLIS = 10_000;
    private static final long MIN_BACKOFF_SECONDS = 5;
    private static final long MAX_BACKOFF_SECONDS = 60;

    private final Semaphore reconcileSignal = new Semaphore(0);
    private volatile boolean running;
    private volatile long desiredRevision;
    private volatile long appliedRevision = -1;
    private volatile String inboundPhase = PHASE_OFF;
    private volatile String outboundPhase = PHASE_OFF;
    private volatile String safeErrorCode;
    private volatile long backoffSeconds = MIN_BACKOFF_SECONDS;
    private volatile Instant nextRetryAt = Instant.EPOCH;
    private volatile Instant lastHeartbeatAt = Instant.EPOCH;
    private volatile boolean inboundStarted;
    private volatile boolean outboundStarted;
    private volatile KafkaRuntimeChannel inboundChannel;
    private volatile KafkaRuntimeChannel outboundChannel;
    private Thread supervisorThread;

    @Inject
    AsyncKafkaControlStore kafkaControlStore;
    @Inject
    AsyncKafkaPodStore podStore;
    @Inject
    KafkaConnectionTester connectionTester;
    @Inject
    GatewaySecretProtector secretProtector;
    @Inject
    PodRegistry podRegistry;

    public void setInboundChannel(KafkaRuntimeChannel inboundChannel) {
        this.inboundChannel = inboundChannel;
    }

    public void setOutboundChannel(KafkaRuntimeChannel outboundChannel) {
        this.outboundChannel = outboundChannel;
    }

    public void start() {
        if (running) return;
        running = true;
        supervisorThread = Thread.ofVirtual().name("async-kafka-supervisor").start(this::loop);
        LOGGER.info("async kafka runtime supervisor started, pod={}", podId());
    }

    public void stop() {
        running = false;
        triggerReconcile();
        if (supervisorThread != null) {
            supervisorThread.interrupt();
            try {
                supervisorThread.join(TimeUnit.SECONDS.toMillis(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        drainChannels();
        inboundPhase = PHASE_OFF;
        outboundPhase = PHASE_OFF;
        try {
            podStore.delete(podId());
        } catch (RuntimeException e) {
            LOGGER.warn("failed to delete kafka pod status on shutdown, pod={}", podId(), e);
        }
        LOGGER.info("async kafka runtime supervisor stopped, pod={}", podId());
    }

    public void triggerReconcile() {
        if (reconcileSignal.availablePermits() == 0) {
            reconcileSignal.release();
        }
    }

    public String inboundPhase() {
        return inboundPhase;
    }

    public String outboundPhase() {
        return outboundPhase;
    }

    public long appliedRevision() {
        return appliedRevision;
    }

    public String safeErrorCode() {
        return safeErrorCode;
    }

    void reconcileOnce() {
        var control = kafkaControlStore.get();
        long targetRevision = control.revision != null ? control.revision : 0L;
        desiredRevision = targetRevision;

        boolean revisionChanged = targetRevision != appliedRevision;
        boolean degradedRetryDue = isDegraded() && !Instant.now().isBefore(nextRetryAt);

        if (!Boolean.TRUE.equals(control.enabled)) {
            if (revisionChanged || inboundStarted || outboundStarted || !PHASE_OFF.equals(inboundPhase) || !PHASE_OFF.equals(outboundPhase)) {
                transitionToOff(targetRevision);
            }
            maybeHeartbeat();
            return;
        }

        if (revisionChanged || degradedRetryDue) {
            applyEnabledConfig(control, targetRevision);
        }
        maybeHeartbeat();
    }

    private void loop() {
        while (running) {
            try {
                reconcileOnce();
            } catch (Exception e) {
                LOGGER.warn("async kafka supervisor reconcile cycle failed", e);
            }
            try {
                reconcileSignal.tryAcquire(POLL_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void transitionToOff(long targetRevision) {
        if (inboundStarted || outboundStarted) {
            inboundPhase = inboundStarted ? PHASE_DRAINING : PHASE_OFF;
            outboundPhase = outboundStarted ? PHASE_DRAINING : PHASE_OFF;
            publishHeartbeatNow();
            drainChannels();
        }
        inboundPhase = PHASE_OFF;
        outboundPhase = PHASE_OFF;
        safeErrorCode = null;
        appliedRevision = targetRevision;
        backoffSeconds = MIN_BACKOFF_SECONDS;
        nextRetryAt = Instant.EPOCH;
        publishHeartbeatNow();
        LOGGER.info("async kafka runtime transitioned to OFF, revision={}, pod={}", targetRevision, podId());
    }

    private void applyEnabledConfig(AsyncKafkaControl control, long targetRevision) {
        if (inboundStarted || outboundStarted) {
            inboundPhase = inboundStarted ? PHASE_DRAINING : PHASE_OFF;
            outboundPhase = outboundStarted ? PHASE_DRAINING : PHASE_OFF;
            publishHeartbeatNow();
            drainChannels();
        }

        boolean wantInbound = Boolean.TRUE.equals(control.inboundEnabled);
        boolean wantOutbound = Boolean.TRUE.equals(control.outboundEnabled);
        inboundPhase = wantInbound ? PHASE_STARTING : PHASE_OFF;
        outboundPhase = wantOutbound ? PHASE_STARTING : PHASE_OFF;
        safeErrorCode = null;
        publishHeartbeatNow();

        try {
            var plainPassword = decryptPassword(control);
            var clusterId = connectionTester.verifyClusterId(control, plainPassword);
            if (control.clusterId == null || control.clusterId.isBlank()) {
                kafkaControlStore.lockClusterIdIfUnset(clusterId);
                control.clusterId = clusterId;
            }
            if (wantOutbound && outboundChannel != null) {
                outboundChannel.start(control, plainPassword);
                outboundStarted = true;
            }
            if (wantInbound && inboundChannel != null) {
                inboundChannel.start(control, plainPassword);
                inboundStarted = true;
            }
            inboundPhase = wantInbound ? PHASE_RUNNING : PHASE_OFF;
            outboundPhase = wantOutbound ? PHASE_RUNNING : PHASE_OFF;
            appliedRevision = targetRevision;
            safeErrorCode = null;
            backoffSeconds = MIN_BACKOFF_SECONDS;
            nextRetryAt = Instant.EPOCH;
            publishHeartbeatNow();
            LOGGER.info("async kafka runtime converged, revision={}, inbound={}, outbound={}, pod={}",
                    targetRevision, inboundPhase, outboundPhase, podId());
        } catch (Exception e) {
            drainChannels();
            safeErrorCode = resolveSafeErrorCode(e);
            inboundPhase = wantInbound ? PHASE_DEGRADED : PHASE_OFF;
            outboundPhase = wantOutbound ? PHASE_DEGRADED : PHASE_OFF;
            nextRetryAt = Instant.now().plusSeconds(backoffSeconds);
            backoffSeconds = Math.min(MAX_BACKOFF_SECONDS, backoffSeconds * 2);
            publishHeartbeatNow();
            LOGGER.warn("async kafka runtime degraded, revision={}, errorCode={}, nextRetrySeconds={}, pod={}",
                    targetRevision, safeErrorCode, backoffSeconds, podId());
        }
    }

    private void drainChannels() {
        if (inboundStarted && inboundChannel != null) {
            try {
                inboundChannel.drainAndStop();
            } catch (RuntimeException e) {
                LOGGER.warn("error draining kafka inbound channel", e);
            }
        }
        inboundStarted = false;
        if (outboundStarted && outboundChannel != null) {
            try {
                outboundChannel.drainAndStop();
            } catch (RuntimeException e) {
                LOGGER.warn("error draining kafka outbound channel", e);
            }
        }
        outboundStarted = false;
    }

    private String decryptPassword(AsyncKafkaControl control) {
        if (control.saslPasswordEnc == null || control.saslPasswordEnc.isBlank()) return null;
        return secretProtector.unprotect(control.saslPasswordEnc);
    }

    private String resolveSafeErrorCode(Exception error) {
        if (error instanceof KafkaConnectionTester.ClusterIdMismatchException) {
            return "KAFKA_CLUSTER_MISMATCH";
        }
        if (error instanceof KafkaConnectionTester.KafkaVerificationException verification) {
            return verification.safeErrorCode();
        }
        return KafkaClientPropertiesFactory.safeErrorCode(error);
    }

    private boolean isDegraded() {
        return PHASE_DEGRADED.equals(inboundPhase) || PHASE_DEGRADED.equals(outboundPhase);
    }

    private void maybeHeartbeat() {
        if (Instant.now().toEpochMilli() - lastHeartbeatAt.toEpochMilli() >= HEARTBEAT_INTERVAL_MILLIS) {
            publishHeartbeatNow();
        }
    }

    private void publishHeartbeatNow() {
        var status = new AsyncKafkaPodStatus();
        status.podInstance = podId();
        status.desiredRevision = desiredRevision;
        status.appliedRevision = Math.max(0L, appliedRevision);
        status.inboundPhase = inboundPhase;
        status.outboundPhase = outboundPhase;
        status.safeErrorCode = safeErrorCode;
        try {
            podStore.upsertHeartbeat(status);
            lastHeartbeatAt = Instant.now();
        } catch (RuntimeException e) {
            LOGGER.warn("failed to publish async kafka pod heartbeat, pod={}", podId(), e);
        }
    }

    private String podId() {
        return podRegistry != null ? podRegistry.podId() : "local";
    }
}
