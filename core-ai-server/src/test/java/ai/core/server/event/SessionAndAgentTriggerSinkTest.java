package ai.core.server.event;

import ai.core.event.DeliveryState;
import ai.core.event.EventCatalog;
import ai.core.event.EventDelivery;
import ai.core.event.EventEnvelope;
import ai.core.event.EventSubscription;
import ai.core.event.EventTrigger;
import ai.core.event.EventTypes;
import ai.core.event.InMemoryEventSubscriptionRuntime;
import ai.core.event.SubscriberKind;
import ai.core.event.SubscriptionMode;
import ai.core.event.SubscriptionState;
import ai.core.event.TriggerOutcome;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.domain.ChatSession;
import ai.core.server.messaging.AgentEventCommandHandler;
import ai.core.server.messaging.CommandType;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.run.AgentRunService;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.SessionRegistry;
import ai.core.session.InProcessAgentSession;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SessionAndAgentTriggerSinkTest {

    private static EventTrigger trigger(SubscriberKind kind, String subscriberId, String deliveryId) {
        var now = Instant.now();
        var sub = new EventSubscription(
                "sub_1", kind, subscriberId, "user-1",
                EventTypes.SUBJECT_AGENT_RUN, "run-target",
                List.of(EventTypes.AGENT_RUN_ENDED), Map.of(),
                SubscriptionMode.ONCE, "Follow up", null, false,
                SubscriptionState.MATCHED, 0, "corr-1",
                0L, 2L, null, null, "evt_1", now, now, now.plusSeconds(3600), now);
        var event = new EventEnvelope(
                "evt_1", EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-target",
                2L, "ended", 1, now, Map.of("outcome", "completed"), Map.of(), 0, "corr-1");
        return new EventTrigger(deliveryId, sub, event, "<event-envelope/>", Map.of());
    }

    @Test
    void sessionSinkPublishesDirectlyToPgQueueAndRejectsMissingOrWrongOwner() {
        var sessionRegistry = mock(SessionRegistry.class);
        var ownership = mock(SessionOwnershipRegistry.class);
        var pgQueue = mock(PgCommandQueue.class);
        var sink = new SessionTriggerSink(sessionRegistry, ownership, pgQueue,
                EventCatalog.defaultCatalog(), new EventSubscriptionConfig());

        assertEquals(TriggerOutcome.Status.NON_RETRYABLE_FAILURE,
                sink.trigger(trigger(SubscriberKind.SESSION, "sess-missing", "dlv_1")).status());

        var otherSession = new ChatSession();
        otherSession.id = "sess-other";
        otherSession.userId = "user-2";
        when(sessionRegistry.get("sess-other")).thenReturn(otherSession);
        assertEquals(TriggerOutcome.Status.NON_RETRYABLE_FAILURE,
                sink.trigger(trigger(SubscriberKind.SESSION, "sess-other", "dlv_2")).status());

        var ownedSession = new ChatSession();
        ownedSession.id = "sess-1";
        ownedSession.userId = "user-1";
        when(sessionRegistry.get("sess-1")).thenReturn(ownedSession);
        when(ownership.getOwner("sess-1")).thenReturn("pod-a");

        var outcome = sink.trigger(trigger(SubscriberKind.SESSION, "sess-1", "dlv_3"));
        assertEquals(TriggerOutcome.Status.DISPATCHED, outcome.status());
        assertEquals(SessionTriggerSink.TRIGGER_KIND, outcome.triggerKind());

        var cmdCaptor = ArgumentCaptor.forClass(SessionCommand.class);
        verify(pgQueue).publish(cmdCaptor.capture(), eq("pod-a"));
        assertEquals(CommandType.AGENT_EVENT_TRIGGER, cmdCaptor.getValue().type());
        assertEquals("dlv_3", cmdCaptor.getValue().requestId());
    }

    @Test
    void commandHandlerDeduplicatesReleasesOnQueueFullAndBlocksCancelledSub() {
        var runtime = new InMemoryEventSubscriptionRuntime();
        var now = Instant.now();
        var trig = trigger(SubscriberKind.SESSION, "sess-1", "dlv_10");
        runtime.subscriptionStore().insertIfAbsent(trig.subscription());
        runtime.deliveryStore().insertIfAbsent(new EventDelivery(
                "dlv_10", "sub_1", "evt_1", 2L, DeliveryState.DISPATCHED, 1, "corr-1", 0,
                now, null, null, SessionTriggerSink.TRIGGER_KIND, "dlv_10",
                null, null, null, now, now));

        var sessionManager = mock(AgentSessionManager.class);
        var ownership = mock(SessionOwnershipRegistry.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.getSession("sess-1", null, "user-1")).thenReturn(session);
        when(session.enqueueEventTrigger("<event-envelope/>")).thenReturn(Boolean.FALSE).thenReturn(Boolean.TRUE);

        var handler = new AgentEventCommandHandler(sessionManager, null, ownership);
        handler.setEventDeliveryStore(runtime.deliveryStore());
        var cmd = SessionCommand.agentEventTrigger("sess-1", "user-1", "dlv_10",
                Map.of("deliveryId", "dlv_10", "prompt", "<event-envelope/>"));

        // First attempt: queue full -> releases consumption and throws for PgCommandQueue retry
        assertThrows(IllegalStateException.class, () -> handler.handle(cmd));
        assertNull(runtime.deliveryStore().get("dlv_10").orElseThrow().consumedAt());

        // Second attempt: succeeds, marks consumed_at and enqueued_at
        handler.handle(cmd);
        var consumed = runtime.deliveryStore().get("dlv_10").orElseThrow();
        assertNotNull(consumed.consumedAt());
        assertNotNull(consumed.enqueuedAt());

        // Third attempt (duplicate command): skipped by consumed_at CAS
        handler.handle(cmd);
        verify(session, times(2)).enqueueEventTrigger("<event-envelope/>");

        // Cancelled subscription intercepts in-flight DISPATCHED delivery (T23)
        runtime.deliveryStore().insertIfAbsent(new EventDelivery(
                "dlv_11", "sub_1", "evt_2", 3L, DeliveryState.DISPATCHED, 1, "corr-1", 0,
                now, null, null, SessionTriggerSink.TRIGGER_KIND, "dlv_11",
                null, null, null, now, now));
        runtime.subscriptionStore().cancel("sub_1", "user-1", now);
        var cancelledCmd = SessionCommand.agentEventTrigger("sess-1", "user-1", "dlv_11",
                Map.of("deliveryId", "dlv_11", "prompt", "<event-envelope/>"));
        handler.handle(cancelledCmd);
        verify(session, never()).enqueueEventTrigger("<event-envelope-cancelled/>");
        assertNull(runtime.deliveryStore().get("dlv_11").orElseThrow().enqueuedAt());
    }

    @Test
    void agentRunSinkClassifiesRetryableAndNonRetryableOutcomes() {
        var runService = mock(AgentRunService.class);
        var sink = new AgentRunTriggerSink(runService);

        when(runService.triggerFromSubscription("agent-1", "<event-envelope/>", "user-1", "dlv_a"))
                .thenReturn("run-new-1");
        var ok = sink.trigger(trigger(SubscriberKind.AGENT, "agent-1", "dlv_a"));
        assertEquals(TriggerOutcome.Status.DISPATCHED, ok.status());
        assertEquals("run-new-1", ok.triggerRef());

        when(runService.triggerFromSubscription("agent-2", "<event-envelope/>", "user-1", "dlv_b"))
                .thenThrow(new CapacityExceededException("run_queue", 30, "queue full"));
        assertEquals(TriggerOutcome.Status.RETRYABLE_FAILURE,
                sink.trigger(trigger(SubscriberKind.AGENT, "agent-2", "dlv_b")).status());

        when(runService.triggerFromSubscription("agent-3", "<event-envelope/>", "user-1", "dlv_c"))
                .thenThrow(new QuotaExceededException("quota exceeded"));
        assertEquals(TriggerOutcome.Status.NON_RETRYABLE_FAILURE,
                sink.trigger(trigger(SubscriberKind.AGENT, "agent-3", "dlv_c")).status());

        when(runService.triggerFromSubscription("agent-4", "<event-envelope/>", "user-1", "dlv_d"))
                .thenThrow(new ForbiddenException("no access"));
        assertEquals(TriggerOutcome.Status.NON_RETRYABLE_FAILURE,
                sink.trigger(trigger(SubscriberKind.AGENT, "agent-4", "dlv_d")).status());
    }
}
