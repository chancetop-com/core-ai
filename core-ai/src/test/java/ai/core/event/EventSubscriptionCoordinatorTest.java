package ai.core.event;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.session.InMemoryToolPermissionStore;
import ai.core.session.InProcessAgentSession;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptMetadata;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.session.transcript.TranscriptStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class EventSubscriptionCoordinatorTest {

    private static EventSubscription newSub(String subId, SubscriberKind kind, String subscriberId,
                                            String targetRunId, Instant now, Instant expiresAt) {
        return new EventSubscription(
                subId, kind, subscriberId, "user-1",
                EventTypes.SUBJECT_AGENT_RUN, targetRunId,
                List.of(EventTypes.AGENT_RUN_ENDED), Map.of(),
                SubscriptionMode.ONCE, "Continue with the target run output.", null, false,
                SubscriptionState.ACTIVE, 0, "corr-" + subId,
                0L, 0L, null, null, null, null, now, expiresAt, now);
    }

    private static EventSubscription newSubWithCorrelation(String subId, String subscriberId,
                                                           String targetRunId, Instant now, String correlationId) {
        return new EventSubscription(
                subId, SubscriberKind.AGENT, subscriberId, "user-1",
                EventTypes.SUBJECT_AGENT_RUN, targetRunId,
                List.of(EventTypes.AGENT_RUN_ENDED), Map.of(),
                SubscriptionMode.ONCE, "Continue with the target run output.", null, false,
                SubscriptionState.ACTIVE, 0, correlationId,
                0L, 0L, null, null, null, null, now, now.plusSeconds(3600), now);
    }

    @TempDir
    Path tempDir;

    @Test
    void matchesOnceAndDispatchesExactlyOnceAcrossScans() {
        var runtime = new InMemoryEventSubscriptionRuntime();
        var dispatchedCount = new AtomicInteger();
        runtime.sinkRegistry().register(SubscriberKind.AGENT, trigger -> {
            dispatchedCount.incrementAndGet();
            return TriggerOutcome.dispatched("AGENT_RUN", "run-followup-1");
        });

        var t0 = Instant.parse("2026-12-21T08:00:00Z");
        runtime.subscriptionStore().insertIfAbsent(newSub("sub_1", SubscriberKind.AGENT, "agent-a", "run-b", t0, t0.plusSeconds(3600)));
        runtime.eventStore().append(NewEvent.of(EventTypes.AGENT_RUN_STARTED, EventTypes.SUBJECT_AGENT_RUN, "run-b", "started", t0, Map.of()));
        runtime.eventStore().append(NewEvent.of(EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-b", "ended", t0.plusSeconds(10),
                Map.of("outcome", "completed", "outputPreview", "done")));

        var first = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), t0.plusSeconds(11));
        assertEquals(1, first.matched());
        assertEquals(1, first.dispatched());
        assertEquals(SubscriptionState.MATCHED, runtime.subscriptionStore().get("sub_1").orElseThrow().state());

        var second = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), t0.plusSeconds(12));
        assertEquals(0, second.matched());
        assertEquals(0, second.dispatched());
        assertEquals(1, dispatchedCount.get());
    }

    @Test
    void lateSubscriptionMatchesImmediatelyAndExpiryPreservesPendingDelivery() {
        var runtime = new InMemoryEventSubscriptionRuntime();
        var dispatchedCount = new AtomicInteger();
        runtime.sinkRegistry().register(SubscriberKind.AGENT, trigger -> {
            dispatchedCount.incrementAndGet();
            return TriggerOutcome.dispatched("AGENT_RUN", "run-2");
        });

        var t0 = Instant.parse("2026-12-21T08:00:00Z");
        runtime.eventStore().append(NewEvent.of(EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-finished", "ended", t0,
                Map.of("outcome", "completed")));

        runtime.subscriptionStore().insertIfAbsent(newSub("sub_late", SubscriberKind.AGENT, "agent-a", "run-finished", t0.plusSeconds(5), t0.plusSeconds(60)));
        assertTrue(runtime.coordinator().matchSingleSubscription("sub_late", t0.plusSeconds(5)));
        assertEquals(SubscriptionState.MATCHED, runtime.subscriptionStore().get("sub_late").orElseThrow().state());

        var summary = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), t0.plusSeconds(120));
        assertEquals(1, summary.dispatched());
        assertEquals(1, dispatchedCount.get());

        runtime.subscriptionStore().insertIfAbsent(newSub("sub_exp", SubscriberKind.AGENT, "agent-a", "run-never", t0, t0.plusSeconds(30)));
        var expSummary = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), t0.plusSeconds(31));
        assertEquals(1, expSummary.expired());
        assertEquals(SubscriptionState.EXPIRED, runtime.subscriptionStore().get("sub_exp").orElseThrow().state());
    }

    @Test
    void retriesWithBackoffAndDeadLettersAfterMaxAttempts() {
        var runtime = new InMemoryEventSubscriptionRuntime();
        runtime.sinkRegistry().register(SubscriberKind.AGENT, trigger -> TriggerOutcome.retryableFailure("queue_full"));

        var t0 = Instant.parse("2026-12-21T08:00:00Z");
        runtime.subscriptionStore().insertIfAbsent(newSub("sub_retry", SubscriberKind.AGENT, "agent-a", "run-r", t0, t0.plusSeconds(3600)));
        runtime.eventStore().append(NewEvent.of(EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-r", "ended", t0,
                Map.of("outcome", "failed")));

        var now = t0;
        var s1 = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), now);
        assertEquals(1, s1.retried());
        var dlv = runtime.deliveryStore().listBySubscription("sub_retry", 10).getFirst();
        assertEquals(DeliveryState.PENDING, dlv.state());
        assertEquals(now.plusSeconds(5), dlv.availableAt());

        now = dlv.availableAt();
        assertEquals(1, runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), now).retried());
        dlv = runtime.deliveryStore().get(dlv.deliveryId()).orElseThrow();
        assertEquals(now.plusSeconds(30), dlv.availableAt());

        now = dlv.availableAt();
        assertEquals(1, runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), now).retried());
        dlv = runtime.deliveryStore().get(dlv.deliveryId()).orElseThrow();
        assertEquals(now.plusSeconds(120), dlv.availableAt());

        now = dlv.availableAt();
        assertEquals(1, runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), now).retried());
        dlv = runtime.deliveryStore().get(dlv.deliveryId()).orElseThrow();
        assertEquals(now.plusSeconds(600), dlv.availableAt());

        now = dlv.availableAt();
        var finalSummary = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), now);
        assertEquals(1, finalSummary.deadLettered());
        assertEquals(DeliveryState.DEAD_LETTER, runtime.deliveryStore().get(dlv.deliveryId()).orElseThrow().state());
    }

    @Test
    void nonRetryableFailureMarksFailedImmediatelyAndStormBreakerDeadLetters() {
        var runtime = new InMemoryEventSubscriptionRuntime(
                EventCatalog.defaultCatalog(), new EventTriggerSinkRegistry(),
                new EventSubscriptionCoordinator.CoordinatorConfig("in-memory", 5, Duration.ofSeconds(30), 4, 1));
        runtime.sinkRegistry().register(SubscriberKind.AGENT, trigger ->
                "sub_bad".equals(trigger.subscription().subscriptionId())
                        ? TriggerOutcome.nonRetryableFailure("SUBSCRIBER_FORBIDDEN")
                        : TriggerOutcome.dispatched("AGENT_RUN", "run-ok"));

        var t0 = Instant.parse("2026-12-21T08:00:00Z");
        runtime.subscriptionStore().insertIfAbsent(newSubWithCorrelation("sub_bad", "agent-bad", "run-1", t0, "corr-bad"));
        runtime.eventStore().append(NewEvent.of(EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-1", "ended", t0, Map.of("outcome", "completed")));
        var sBad = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), t0);
        assertEquals(1, sBad.failed());
        assertEquals(DeliveryState.FAILED, runtime.deliveryStore().listBySubscription("sub_bad", 5).getFirst().state());

        runtime.subscriptionStore().insertIfAbsent(newSubWithCorrelation("sub_ok1", "agent-1", "run-2", t0, "corr-storm"));
        runtime.subscriptionStore().insertIfAbsent(newSubWithCorrelation("sub_ok2", "agent-2", "run-2", t0, "corr-storm"));
        runtime.eventStore().append(NewEvent.of(EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-2", "ended", t0, Map.of("outcome", "completed")));

        var stormSummary = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), t0);
        assertEquals(1, stormSummary.dispatched());
        assertEquals(1, stormSummary.deadLettered());
        var dlv1 = runtime.deliveryStore().listBySubscription("sub_ok1", 5).getFirst();
        var dlv2 = runtime.deliveryStore().listBySubscription("sub_ok2", 5).getFirst();
        var deadLettered = dlv1.state() == DeliveryState.DEAD_LETTER ? dlv1 : dlv2;
        assertEquals(DeliveryState.DEAD_LETTER, deadLettered.state());
        assertEquals("CORRELATION_STORM_BREAKER", deadLettered.lastError());
    }

    @Test
    void inMemoryRuntimeWakesSessionAWithZeroLlmCallsWhileWaiting() throws InterruptedException {
        var provider = new MockLLMProvider();
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "followed up after B ended"))),
                new Usage(5, 5, 10)));
        var llmCalls = new AtomicInteger();
        var agentA = Agent.builder().llmProvider(provider).maxTurn(2).build();
        agentA.addLifecycle(new AbstractLifecycle() {
            @Override
            public void beforeModel(CompletionRequest request, ExecutionContext context) {
                llmCalls.incrementAndGet();
            }
        });
        var recordedSources = new CopyOnWriteArrayList<String>();
        var store = TranscriptStore.open(tempDir, "session-a");
        var metadata = new TranscriptMetadata(tempDir.toString(), "test", "cli", agentA::getModel, () -> "off");
        var recorder = new TranscriptRecorder(store, metadata, () -> 0, record -> {
            if (TranscriptKinds.TURN_START.equals(record.kind) && record.payload() != null) {
                var source = record.payload().get("source");
                if (source != null) recordedSources.add(String.valueOf(source));
            }
        });
        recorder.sessionStart(agentA.getMessages());

        var sessionA = new InProcessAgentSession("session-a", agentA, true, new InMemoryToolPermissionStore(), false, recorder);
        var turnDone = new CountDownLatch(1);
        var turnOutputs = new CopyOnWriteArrayList<String>();
        sessionA.onEvent(new AgentEventListener() {
            @Override
            public void onTurnComplete(TurnCompleteEvent event) {
                turnOutputs.add(event.output);
                turnDone.countDown();
            }
        });

        try {
            var runtime = new InMemoryEventSubscriptionRuntime();
            runtime.sinkRegistry().register(SubscriberKind.SESSION, trigger -> {
                assertTrue(sessionA.enqueueEventTrigger(trigger.renderedPrompt()));
                return TriggerOutcome.dispatched("SESSION_COMMAND", trigger.deliveryId());
            });

            var t0 = Instant.parse("2026-12-21T08:00:00Z");
            runtime.subscriptionStore().insertIfAbsent(
                    newSub("sub_a_watches_b", SubscriberKind.SESSION, "session-a", "run-b", t0, t0.plusSeconds(3600)));

            runtime.eventStore().append(NewEvent.of(EventTypes.AGENT_RUN_STARTED, EventTypes.SUBJECT_AGENT_RUN, "run-b", "started", t0, Map.of()));
            runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), t0.plusSeconds(1));
            assertEquals(0, llmCalls.get(), "session A must make zero LLM calls while waiting");
            assertFalse(turnDone.await(100, TimeUnit.MILLISECONDS));

            runtime.eventStore().append(NewEvent.of(EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-b", "ended", t0.plusSeconds(5),
                    Map.of("outcome", "completed", "outputPreview", "report ready")));
            var summary = runtime.coordinator().runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), t0.plusSeconds(6));
            assertEquals(1, summary.dispatched());

            assertTrue(turnDone.await(10, TimeUnit.SECONDS), "session A should finish its event trigger turn");
            assertEquals(1, llmCalls.get());
            assertEquals(List.of("followed up after B ended"), turnOutputs);
            assertEquals(List.of(TranscriptKinds.SOURCE_AGENT_EVENT), recordedSources);
        } finally {
            sessionA.close();
        }
    }
}
