package ai.core.server.async.kafka;

import ai.core.api.server.async.AdminKafkaPasswordAction;
import ai.core.api.server.async.TestAdminKafkaRequest;
import ai.core.api.server.async.UpdateAdminKafkaConfigRequest;
import ai.core.server.async.AsyncInboxStore;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.async.AsyncKafkaControl;
import ai.core.server.async.AsyncKafkaControlStore;
import ai.core.server.async.AsyncKafkaPodStore;
import ai.core.server.async.AsyncOutboxStore;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.web.CapabilitiesWebServiceImpl;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AdminKafkaService}.
 *
 * @author xander
 */
class AdminKafkaServiceTest {
    @Test
    void rejectsClientSubmittedFakeEncryptedTokenOnUpdateAndTest() {
        var harness = harness();
        var update = baseUpdateRequest(0L);
        update.securityProtocol = "SASL_SSL";
        update.saslMechanism = "PLAIN";
        update.saslUsername = "user";
        update.passwordAction = AdminKafkaPasswordAction.REPLACE;
        update.saslPassword = "enc:v1:forged-ciphertext";

        assertThrows(BadRequestException.class, () -> harness.service.updateConfig(update, "admin-1"));

        var testReq = new TestAdminKafkaRequest();
        testReq.bootstrapServers = "kafka:9092";
        testReq.securityProtocol = "SASL_SSL";
        testReq.saslMechanism = "PLAIN";
        testReq.saslUsername = "user";
        testReq.saslPassword = "enc:v1:forged-ciphertext";
        assertThrows(BadRequestException.class, () -> harness.service.testConnection(testReq));
    }

    @Test
    void encryptsReplacedPasswordAndPreservesWithKeepAndClearsWithClear() {
        var harness = harness();
        when(harness.controlStore.updateWithRevision(eq(0L), any(), any())).thenReturn(Boolean.TRUE);

        var replaceReq = baseUpdateRequest(0L);
        replaceReq.securityProtocol = "SASL_SSL";
        replaceReq.saslMechanism = "PLAIN";
        replaceReq.saslUsername = "$ConnectionString";
        replaceReq.passwordAction = AdminKafkaPasswordAction.REPLACE;
        replaceReq.saslPassword = "super-secret-value";
        harness.service.updateConfig(replaceReq, "admin-1");

        var savedCaptor = ArgumentCaptor.forClass(AsyncKafkaControl.class);
        verify(harness.controlStore).updateWithRevision(eq(0L), savedCaptor.capture(), any());
        var encrypted = savedCaptor.getValue().saslPasswordEnc;
        assertTrue(encrypted.startsWith("enc:v1:"));
        assertEquals("super-secret-value", harness.protector.unprotect(encrypted));
        verify(harness.supervisor).triggerReconcile();

        var stored = AsyncKafkaControl.defaults();
        stored.revision = 1L;
        stored.saslPasswordEnc = encrypted;
        when(harness.controlStore.get()).thenReturn(stored);
        when(harness.controlStore.updateWithRevision(eq(1L), any(), any())).thenReturn(Boolean.TRUE);

        var clearReq = baseUpdateRequest(1L);
        clearReq.enabled = Boolean.FALSE;
        clearReq.securityProtocol = "SASL_SSL";
        clearReq.saslMechanism = "PLAIN";
        clearReq.passwordAction = AdminKafkaPasswordAction.CLEAR;
        harness.service.updateConfig(clearReq, "admin-1");

        var clearedCaptor = ArgumentCaptor.forClass(AsyncKafkaControl.class);
        verify(harness.controlStore).updateWithRevision(eq(1L), clearedCaptor.capture(), any());
        assertNull(clearedCaptor.getValue().saslPasswordEnc);
    }

    @Test
    void throwsConflictOnExpectedRevisionMismatch() {
        var harness = harness();
        when(harness.controlStore.updateWithRevision(eq(0L), any(), any())).thenReturn(Boolean.FALSE);

        var req = baseUpdateRequest(0L);
        var error = assertThrows(ConflictException.class, () -> harness.service.updateConfig(req, "admin-1"));
        assertEquals(AdminKafkaService.CONFIG_VERSION_CONFLICT, error.errorCode());
    }

    @Test
    void requiresResultTopicWhenEnabledWithOutbound() {
        var harness = harness();
        var req = baseUpdateRequest(0L);
        req.enabled = Boolean.TRUE;
        req.outboundEnabled = Boolean.TRUE;
        req.resultTopic = null;

        assertThrows(BadRequestException.class, () -> harness.service.updateConfig(req, "admin-1"));
    }

    @Test
    void capabilitiesExposeTopicsOnlyWhenEnabledAndNeverSecrets() {
        var controlStore = mock(AsyncKafkaControlStore.class);
        var impl = new CapabilitiesWebServiceImpl();
        impl.setAsyncKafkaControlStore(controlStore);

        var disabled = AsyncKafkaControl.defaults();
        disabled.requestTopic = "draft.requests";
        disabled.resultTopic = "draft.results";
        when(controlStore.get()).thenReturn(disabled);

        var offCaps = impl.get().asyncKafka;
        assertEquals(Boolean.FALSE, offCaps.enabled);
        assertNull(offCaps.requestTopic);
        assertNull(offCaps.resultTopic);

        var enabled = AsyncKafkaControl.defaults();
        enabled.enabled = Boolean.TRUE;
        enabled.inboundEnabled = Boolean.TRUE;
        enabled.outboundEnabled = Boolean.TRUE;
        enabled.requestTopic = "core-ai.dev.async.requests";
        enabled.resultTopic = "core-ai.dev.async.results";
        when(controlStore.get()).thenReturn(enabled);

        var onCaps = impl.get().asyncKafka;
        assertEquals(Boolean.TRUE, onCaps.enabled);
        assertEquals(Boolean.TRUE, onCaps.inboundEnabled);
        assertEquals(Boolean.TRUE, onCaps.outboundEnabled);
        assertEquals("core-ai.dev.async.requests", onCaps.requestTopic);
        assertEquals("core-ai.dev.async.results", onCaps.resultTopic);
    }

    private Harness harness() {
        var controlStore = mock(AsyncKafkaControlStore.class);
        when(controlStore.get()).thenReturn(AsyncKafkaControl.defaults());
        var protector = new GatewaySecretProtector("test-secret-key-for-admin-kafka");
        var supervisor = mock(KafkaRuntimeSupervisor.class);

        var service = new AdminKafkaService();
        service.kafkaControlStore = controlStore;
        service.podStore = mock(AsyncKafkaPodStore.class);
        service.outboxStore = mock(AsyncOutboxStore.class);
        service.inboxStore = mock(AsyncInboxStore.class);
        service.invocationStore = mock(AsyncInvocationStore.class);
        service.secretProtector = protector;
        service.connectionTester = mock(KafkaConnectionTester.class);
        service.runtimeSupervisor = supervisor;
        return new Harness(service, controlStore, protector, supervisor);
    }

    private UpdateAdminKafkaConfigRequest baseUpdateRequest(long expectedRevision) {
        var req = new UpdateAdminKafkaConfigRequest();
        req.expectedRevision = expectedRevision;
        req.enabled = Boolean.TRUE;
        req.inboundEnabled = Boolean.FALSE;
        req.outboundEnabled = Boolean.TRUE;
        req.bootstrapServers = "kafka-0:9092";
        req.securityProtocol = "PLAINTEXT";
        req.resultTopic = "core-ai.dev.async.results";
        req.passwordAction = AdminKafkaPasswordAction.KEEP;
        return req;
    }

    private record Harness(AdminKafkaService service, AsyncKafkaControlStore controlStore,
                           GatewaySecretProtector protector, KafkaRuntimeSupervisor supervisor) {
    }
}
