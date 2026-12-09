package ai.core.server.async.kafka;

import ai.core.server.async.AsyncKafkaControl;
import ai.core.server.async.AsyncKafkaControlStore;
import ai.core.server.async.AsyncKafkaPodStore;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.messaging.PodRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link KafkaRuntimeSupervisor}.
 *
 * @author xander
 */
class KafkaRuntimeSupervisorTest {
    @Test
    void performsZeroBrokerProbesWhenDisabledByDefault() {
        var harness = harness();
        when(harness.controlStore.get()).thenReturn(AsyncKafkaControl.defaults());

        harness.supervisor.reconcileOnce();

        assertEquals(KafkaRuntimeSupervisor.PHASE_OFF, harness.supervisor.inboundPhase());
        assertEquals(KafkaRuntimeSupervisor.PHASE_OFF, harness.supervisor.outboundPhase());
        assertEquals(0L, harness.supervisor.appliedRevision());
        verifyNoInteractions(harness.tester, harness.outbound, harness.inbound);
    }

    @Test
    void hotTogglesRunningAndDrainsBackToOffWhenDisabled() {
        var harness = harness();
        var enabled = enabledControl(1L, true, true);
        when(harness.controlStore.get()).thenReturn(enabled);
        when(harness.tester.verifyClusterId(any(), any())).thenReturn("cluster-dev-1");

        harness.supervisor.reconcileOnce();

        assertEquals(KafkaRuntimeSupervisor.PHASE_RUNNING, harness.supervisor.inboundPhase());
        assertEquals(KafkaRuntimeSupervisor.PHASE_RUNNING, harness.supervisor.outboundPhase());
        assertEquals(1L, harness.supervisor.appliedRevision());
        verify(harness.controlStore).lockClusterIdIfUnset("cluster-dev-1");
        verify(harness.outbound).start(any(), any());
        verify(harness.inbound).start(any(), any());

        var disabled = AsyncKafkaControl.defaults();
        disabled.revision = 2L;
        when(harness.controlStore.get()).thenReturn(disabled);

        harness.supervisor.reconcileOnce();

        assertEquals(KafkaRuntimeSupervisor.PHASE_OFF, harness.supervisor.inboundPhase());
        assertEquals(KafkaRuntimeSupervisor.PHASE_OFF, harness.supervisor.outboundPhase());
        assertEquals(2L, harness.supervisor.appliedRevision());
        assertNull(harness.supervisor.safeErrorCode());
        verify(harness.outbound).drainAndStop();
        verify(harness.inbound).drainAndStop();
    }

    @Test
    void entersDegradedStateWithoutCrashingWhenBrokerAuthFails() {
        var harness = harness();
        var enabled = enabledControl(3L, false, true);
        when(harness.controlStore.get()).thenReturn(enabled);
        when(harness.tester.verifyClusterId(any(), any()))
                .thenThrow(new KafkaConnectionTester.KafkaVerificationException("KAFKA_AUTH_FAILED", new RuntimeException("bad")));

        harness.supervisor.reconcileOnce();

        assertEquals(KafkaRuntimeSupervisor.PHASE_OFF, harness.supervisor.inboundPhase());
        assertEquals(KafkaRuntimeSupervisor.PHASE_DEGRADED, harness.supervisor.outboundPhase());
        assertEquals("KAFKA_AUTH_FAILED", harness.supervisor.safeErrorCode());
    }

    private Harness harness() {
        var controlStore = mock(AsyncKafkaControlStore.class);
        var podStore = mock(AsyncKafkaPodStore.class);
        var tester = mock(KafkaConnectionTester.class);
        var outbound = mock(KafkaRuntimeChannel.class);
        var inbound = mock(KafkaRuntimeChannel.class);
        var podRegistry = mock(PodRegistry.class);
        when(podRegistry.podId()).thenReturn("pod-1");

        var supervisor = new KafkaRuntimeSupervisor();
        supervisor.kafkaControlStore = controlStore;
        supervisor.podStore = podStore;
        supervisor.connectionTester = tester;
        supervisor.secretProtector = new GatewaySecretProtector("test-secret");
        supervisor.podRegistry = podRegistry;
        supervisor.setOutboundChannel(outbound);
        supervisor.setInboundChannel(inbound);

        return new Harness(supervisor, controlStore, tester, outbound, inbound);
    }

    private AsyncKafkaControl enabledControl(long revision, boolean inbound, boolean outbound) {
        var control = AsyncKafkaControl.defaults();
        control.revision = revision;
        control.enabled = Boolean.TRUE;
        control.inboundEnabled = inbound;
        control.outboundEnabled = outbound;
        control.bootstrapServers = "kafka:9092";
        control.requestTopic = "core-ai.dev.async.requests";
        control.resultTopic = "core-ai.dev.async.results";
        return control;
    }

    private record Harness(KafkaRuntimeSupervisor supervisor, AsyncKafkaControlStore controlStore,
                           KafkaConnectionTester tester, KafkaRuntimeChannel outbound, KafkaRuntimeChannel inbound) {
    }
}
