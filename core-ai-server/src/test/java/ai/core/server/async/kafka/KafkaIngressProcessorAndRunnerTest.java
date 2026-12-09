package ai.core.server.async.kafka;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.server.apiuser.ApiUserService;
import ai.core.server.async.AsyncAdmissionService;
import ai.core.server.async.AsyncErrorCodes;
import ai.core.server.async.AsyncInboxRecord;
import ai.core.server.async.AsyncInboxStore;
import ai.core.server.async.AsyncInvocation;
import ai.core.server.async.AsyncInvocationService;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.async.AsyncInvocationWorker;
import ai.core.server.async.AsyncKafkaControl;
import ai.core.server.async.AsyncOutboxEvent;
import ai.core.server.async.AsyncOutboxStore;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import core.framework.web.exception.ConflictException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetOutOfRangeException;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link KafkaIngressProcessor} and {@link KafkaIngressRunner}.
 *
 * @author xander
 */
class KafkaIngressProcessorAndRunnerTest {
    @Test
    void quarantinesMalformedJsonWithoutThrowing() {
        var harness = harness();
        var incoming = new KafkaIngressProcessor.IncomingRecord(
                "cluster-1", "async.requests", 0, 10L, "{not-valid-json".getBytes(StandardCharsets.UTF_8));

        var disposition = harness.processor.process(incoming, control());

        assertEquals(KafkaIngressProcessor.Disposition.QUARANTINED, disposition);
        var captor = ArgumentCaptor.forClass(AsyncInboxRecord.class);
        verify(harness.inboxStore).insertIfAbsent(captor.capture());
        assertEquals("QUARANTINED", captor.getValue().disposition);
        assertEquals("MALFORMED_JSON", captor.getValue().safeErrorCode);
        verifyNoInteractions(harness.admissionService, harness.outboxStore);
    }

    @Test
    void emitsRequestRejectedOutboxReceiptOnBusinessRejection() {
        var harness = harness();
        when(harness.admissionService.submit(any()))
                .thenThrow(new ConflictException("conflict", AsyncErrorCodes.IDEMPOTENCY_CONFLICT));
        var json = """
                {"schema_version":1,"command":"SUBMIT","business_user_id":"api:biz-a","request_id":"req-1",
                 "correlation_id":"ord-9","target_type":"AGENT","target_id":"agent-1","input":"hi"}
                """;
        var incoming = new KafkaIngressProcessor.IncomingRecord(
                "cluster-1", "async.requests", 0, 11L, json.getBytes(StandardCharsets.UTF_8));

        var disposition = harness.processor.process(incoming, control());

        assertEquals(KafkaIngressProcessor.Disposition.REJECTED, disposition);
        var outboxCaptor = ArgumentCaptor.forClass(AsyncOutboxEvent.class);
        verify(harness.outboxStore).insertIfAbsent(outboxCaptor.capture());
        var outbox = outboxCaptor.getValue();
        assertEquals("REQUEST_REJECTED", outbox.eventType);
        assertEquals("REJECTED", outbox.statusLabel);
        assertEquals("api:biz-a", outbox.businessUserId);
        assertEquals("ord-9", outbox.partitionKey);
        assertEquals("core-ai.dev.async.results", outbox.destination);
    }

    @Test
    void handlesSubmitAndCancelCommandsCleanly() {
        var harness = harness();
        var accepted = new AsyncInvocation();
        accepted.id = "inv-1";
        accepted.runId = "run-1";
        accepted.targetType = AsyncTargetType.AGENT;
        accepted.state = AsyncInvocationStatus.QUEUED;
        when(harness.admissionService.submit(any())).thenReturn(new AsyncAdmissionService.AdmissionResult(accepted, false));

        var submitJson = """
                {"schema_version":1,"command":"SUBMIT","business_user_id":"api:biz-a","request_id":"req-2",
                 "target_type":"AGENT","target_id":"agent-1","input":"hello"}
                """;
        var submitDisp = harness.processor.process(new KafkaIngressProcessor.IncomingRecord(
                "cluster-1", "async.requests", 0, 12L, submitJson.getBytes(StandardCharsets.UTF_8)), control());
        assertEquals(KafkaIngressProcessor.Disposition.ACCEPTED, submitDisp);
        verify(harness.worker).wakePoller();

        when(harness.invocationStore.findByIdempotencyKey("api:biz-a", "api:biz-a", "req-2")).thenReturn(Optional.of(accepted));
        var cancelJson = """
                {"schema_version":1,"command":"CANCEL","business_user_id":"api:biz-a","request_id":"req-2"}
                """;
        var cancelDisp = harness.processor.process(new KafkaIngressProcessor.IncomingRecord(
                "cluster-1", "async.requests", 0, 13L, cancelJson.getBytes(StandardCharsets.UTF_8)), control());
        assertEquals(KafkaIngressProcessor.Disposition.CANCELLED, cancelDisp);
        verify(harness.invocationService).cancelInvocation(accepted);
    }

    @Test
    void runnerCommitsOnlyContiguousSucceededOffsetsAndRewindsOnDatabaseFailure() {
        var processor = mock(KafkaIngressProcessor.class);
        var runner = new KafkaIngressRunner();
        runner.setConsumerFactory((c, p) -> new MockConsumer<>("none"));
        runner.processor = processor;
        var tp = new TopicPartition("async.requests", 0);
        var consumer = new MockConsumer<byte[], byte[]>("none");
        consumer.assign(List.of(tp));
        consumer.updateBeginningOffsets(Map.of(tp, 0L));
        consumer.seek(tp, 0L);

        when(processor.process(any(), any()))
                .thenReturn(KafkaIngressProcessor.Disposition.ACCEPTED)
                .thenThrow(new RuntimeException("pg unavailable"));

        var r0 = new ConsumerRecord<byte[], byte[]>("async.requests", 0, 0L, null, "m0".getBytes(StandardCharsets.UTF_8));
        var r1 = new ConsumerRecord<byte[], byte[]>("async.requests", 0, 1L, null, "m1".getBytes(StandardCharsets.UTF_8));
        var r2 = new ConsumerRecord<byte[], byte[]>("async.requests", 0, 2L, null, "m2".getBytes(StandardCharsets.UTF_8));
        var batch = new ConsumerRecords<>(Map.of(tp, List.of(r0, r1, r2)), Map.of());

        var ctrl = control();
        runner.start(ctrl, null);
        try {
            boolean healthy = runner.processBatch(consumer, batch, ctrl);
            assertFalse(healthy);
            var committed = consumer.committed(Set.of(tp)).get(tp);
            assertEquals(1L, committed.offset());
            assertEquals(1L, consumer.position(tp));
        } finally {
            runner.drainAndStop();
        }
        assertTrue(consumer.committed(Set.of(tp)).containsKey(tp));
    }

    @Test
    void pollSafelyInitializesEmptyPartitionsAtZeroAndPausesNonEmptyPartitions() {
        var runner = new KafkaIngressRunner();
        var emptyPartition = new TopicPartition("async.requests", 0);
        var nonEmptyPartition = new TopicPartition("async.requests", 1);
        var consumer = new MockConsumer<byte[], byte[]>("none");
        consumer.assign(List.of(emptyPartition, nonEmptyPartition));
        consumer.updateBeginningOffsets(Map.of(emptyPartition, 0L, nonEmptyPartition, 0L));
        consumer.updateEndOffsets(Map.of(emptyPartition, 0L, nonEmptyPartition, 5L));

        assertNull(runner.pollSafely(consumer));
        assertNull(runner.pollSafely(consumer));

        var committed = consumer.committed(Set.of(emptyPartition, nonEmptyPartition));
        assertNotNull(committed.get(emptyPartition));
        assertEquals(0L, committed.get(emptyPartition).offset());
        assertEquals(0L, consumer.position(emptyPartition));
        assertFalse(consumer.paused().contains(emptyPartition));

        assertNull(committed.get(nonEmptyPartition));
        assertTrue(consumer.paused().contains(nonEmptyPartition));

        var nextBatch = runner.pollSafely(consumer);
        assertNotNull(nextBatch);
        assertTrue(nextBatch.isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void pollSafelyAlwaysPausesOnOffsetOutOfRange() {
        var runner = new KafkaIngressRunner();
        var tp = new TopicPartition("async.requests", 0);
        Consumer<byte[], byte[]> consumer = mock(Consumer.class);
        when(consumer.poll(any())).thenThrow(new OffsetOutOfRangeException(Map.of(tp, 99L)));

        assertNull(runner.pollSafely(consumer));

        verify(consumer).pause(Set.of(tp));
        verify(consumer, never()).commitSync(any(Map.class));
    }

    private Harness harness() {
        var inboxStore = mock(AsyncInboxStore.class);
        var outboxStore = mock(AsyncOutboxStore.class);
        var invocationStore = mock(AsyncInvocationStore.class);
        var admissionService = mock(AsyncAdmissionService.class);
        var invocationService = mock(AsyncInvocationService.class);
        var worker = mock(AsyncInvocationWorker.class);
        var dispatcher = mock(AsyncOutboxDispatcher.class);
        var userStore = mock(UserStore.class);

        var biz = new User();
        biz.id = "api:biz-a";
        biz.userType = ApiUserService.USER_TYPE_API;
        biz.status = "active";
        when(userStore.get("api:biz-a")).thenReturn(Optional.of(biz));

        var processor = new KafkaIngressProcessor();
        processor.inboxStore = inboxStore;
        processor.outboxStore = outboxStore;
        processor.invocationStore = invocationStore;
        processor.admissionService = admissionService;
        processor.invocationService = invocationService;
        processor.worker = worker;
        processor.outboxDispatcher = dispatcher;
        processor.userStore = userStore;
        processor.transactionRunner = BooleanSupplier::getAsBoolean;

        return new Harness(processor, inboxStore, outboxStore, invocationStore, admissionService, invocationService, worker);
    }

    private AsyncKafkaControl control() {
        var control = AsyncKafkaControl.defaults();
        control.enabled = Boolean.TRUE;
        control.inboundEnabled = Boolean.TRUE;
        control.outboundEnabled = Boolean.TRUE;
        control.clusterId = "cluster-1";
        control.requestTopic = "async.requests";
        control.resultTopic = "core-ai.dev.async.results";
        return control;
    }

    private record Harness(KafkaIngressProcessor processor, AsyncInboxStore inboxStore, AsyncOutboxStore outboxStore,
                           AsyncInvocationStore invocationStore, AsyncAdmissionService admissionService,
                           AsyncInvocationService invocationService, AsyncInvocationWorker worker) {
    }
}
