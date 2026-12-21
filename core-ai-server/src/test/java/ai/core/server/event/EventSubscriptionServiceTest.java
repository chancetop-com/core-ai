package ai.core.server.event;

import ai.core.event.EventCatalog;
import ai.core.event.EventTypes;
import ai.core.event.InMemoryEventSubscriptionRuntime;
import ai.core.event.NewEvent;
import ai.core.event.SubscriberKind;
import ai.core.event.SubscriptionMode;
import ai.core.event.SubscriptionState;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class EventSubscriptionServiceTest {
    private static SubscribeRequest endedRequest(String targetRunId) {
        return new SubscribeRequest(
                EventTypes.SUBJECT_AGENT_RUN, targetRunId,
                List.of(EventTypes.AGENT_RUN_ENDED), Map.of(),
                SubscriptionMode.ONCE, "Continue task after target finishes.",
                null, false, false, null, null);
    }

    private static Harness harness() {
        var runtime = new InMemoryEventSubscriptionRuntime();
        var config = new EventSubscriptionConfig();
        var runs = new HashMap<String, FakeRun>();
        var registry = new SubjectTypeRegistry();
        registry.register(new SubjectTypeDescriptor(
                EventTypes.SUBJECT_AGENT_RUN, false,
                runs::containsKey,
                id -> {
                    var r = runs.get(id);
                    return r == null ? null : new SubjectTypeDescriptor.SubjectScope("user", r.ownerUserId(), r.agentId());
                },
                (owner, id) -> {
                    var r = runs.get(id);
                    if (r == null) throw new NotFoundException("run not found");
                    if (!r.ownerUserId().equals(owner)) throw new ForbiddenException("forbidden");
                },
                id -> runs.containsKey(id) ? runs.get(id).status() : null));
        var service = new EventSubscriptionService(
                runtime.eventStore(), runtime.subscriptionStore(), runtime.deliveryStore(),
                EventCatalog.defaultCatalog(), registry, config);
        service.setCoordinator(runtime.coordinator());
        return new Harness(runtime, config, runs, service);
    }

    @Test
    void validatesTargetAccessSelfSubFilterModeAndTtl() {
        var h = harness();
        h.runs.put("run-1", new FakeRun("run-1", "agent-b", "user-1", "RUNNING"));
        h.runs.put("run-other", new FakeRun("run-other", "agent-b", "user-2", "RUNNING"));
        var user1Session = SubscribeResponse.SubscriberIdentity.forSession("sess-1", "user-1");

        assertThrows(NotFoundException.class, () -> h.service.subscribe(endedRequest("missing"), user1Session));
        assertThrows(ForbiddenException.class, () -> h.service.subscribe(endedRequest("run-other"), user1Session));

        var selfRun = SubscribeResponse.SubscriberIdentity.forAgent("agent-b", "user-1", "run-1");
        assertEquals("SELF_SUBSCRIPTION_NOT_ALLOWED",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(endedRequest("run-1"), selfRun)).errorCode());

        var subagentSession = SubscribeResponse.SubscriberIdentity.forSession("subagent:worker-1", "user-1");
        assertEquals("SUBAGENT_NOT_SUPPORTED",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(endedRequest("run-1"), subagentSession)).errorCode());

        var badType = new SubscribeRequest(EventTypes.SUBJECT_AGENT_RUN, "run-1",
                List.of("agent.run.unknown"), Map.of(), SubscriptionMode.ONCE, "go", null, false, false, null, null);
        assertEquals("UNSUPPORTED_EVENT_TYPE",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(badType, user1Session)).errorCode());

        var badFilter = new SubscribeRequest(EventTypes.SUBJECT_AGENT_RUN, "run-1",
                List.of(EventTypes.AGENT_RUN_ENDED), Map.of("unknownKey", List.of("x")),
                SubscriptionMode.ONCE, "go", null, false, false, null, null);
        assertEquals("UNSUPPORTED_FILTER_FIELD",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(badFilter, user1Session)).errorCode());

        var recurring = new SubscribeRequest(EventTypes.SUBJECT_AGENT_RUN, "run-1",
                List.of(EventTypes.AGENT_RUN_ENDED), Map.of(), SubscriptionMode.RECURRING, "go", null, false, false, null, null);
        assertEquals("MODE_NOT_SUPPORTED",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(recurring, user1Session)).errorCode());

        var tooShortTtl = new SubscribeRequest(EventTypes.SUBJECT_AGENT_RUN, "run-1",
                List.of(EventTypes.AGENT_RUN_ENDED), Map.of(), SubscriptionMode.ONCE, "go", null, false, false, 10L, null);
        assertEquals("INVALID_TTL",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(tooShortTtl, user1Session)).errorCode());

        h.config.eventRetentionDays = 2;
        var exceedsRetention = new SubscribeRequest(EventTypes.SUBJECT_AGENT_RUN, "run-1",
                List.of(EventTypes.AGENT_RUN_ENDED), Map.of(), SubscriptionMode.ONCE, "go", null, false, false, 200_000L, null);
        assertEquals("TTL_EXCEEDS_EVENT_RETENTION",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(exceedsRetention, user1Session)).errorCode());
    }

    @Test
    void enforcesCycleDetectionDepthQuotaAndKillSwitch() {
        var h = harness();
        h.runs.put("run-a", new FakeRun("run-a", "agent-a", "user-1", "RUNNING"));
        h.runs.put("run-b", new FakeRun("run-b", "agent-b", "user-1", "RUNNING"));
        h.runs.put("run-c", new FakeRun("run-c", "agent-c", "user-1", "RUNNING"));

        var agentA = SubscribeResponse.SubscriberIdentity.forAgent("agent-a", "user-1", "run-a");
        var agentB = SubscribeResponse.SubscriberIdentity.forAgent("agent-b", "user-1", "run-b");
        h.service.subscribe(endedRequest("run-b"), agentA);
        assertEquals("SUBSCRIPTION_CYCLE_DETECTED",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(endedRequest("run-a"), agentB)).errorCode());

        var deepIdentity = new SubscribeResponse.SubscriberIdentity(SubscriberKind.AGENT, "agent-d", "user-1", "run-d", 4, "corr-1");
        assertEquals("CAUSATION_DEPTH_EXCEEDED",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(endedRequest("run-c"), deepIdentity)).errorCode());

        h.config.maxActivePerOwner = 1;
        assertEquals("SUBSCRIPTION_QUOTA_EXCEEDED",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(endedRequest("run-c"),
                        SubscribeResponse.SubscriberIdentity.forSession("sess-2", "user-1"))).errorCode());

        h.config.subscriptionEnabled = false;
        assertEquals("EVENT_SUBSCRIPTIONS_DISABLED",
                assertThrows(BadRequestException.class, () -> h.service.subscribe(endedRequest("run-c"),
                        SubscribeResponse.SubscriberIdentity.forSession("sess-2", "user-1"))).errorCode());
    }

    @Test
    void supportsIdempotencyImmediateMatchAndCancellation() {
        var h = harness();
        h.runs.put("run-done", new FakeRun("run-done", "agent-b", "user-1", "COMPLETED"));
        h.runs.put("run-live", new FakeRun("run-live", "agent-b", "user-1", "RUNNING"));
        h.runtime.eventStore().append(NewEvent.of(
                EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-done", "ended",
                Instant.now(), Map.of("outcome", "completed")));

        var sess = SubscribeResponse.SubscriberIdentity.forSession("sess-1", "user-1");
        var reqIdem = new SubscribeRequest(
                EventTypes.SUBJECT_AGENT_RUN, "run-done", List.of(EventTypes.AGENT_RUN_ENDED), Map.of(),
                SubscriptionMode.ONCE, "Follow up", null, false, false, null, "idem-key-1");

        var first = h.service.subscribe(reqIdem, sess);
        assertTrue(first.matchedImmediately());
        assertEquals(SubscriptionState.MATCHED, first.state());
        assertEquals("COMPLETED", first.targetState());

        var second = h.service.subscribe(reqIdem, sess);
        assertEquals(first.subscriptionId(), second.subscriptionId());

        var live = h.service.subscribe(endedRequest("run-live"), sess);
        assertFalse(live.matchedImmediately());
        assertEquals(SubscriptionState.ACTIVE, live.state());

        assertThrows(NotFoundException.class, () -> h.service.cancel(live.subscriptionId(), "user-other"));
        h.service.cancel(live.subscriptionId(), "user-1");
        assertEquals(SubscriptionState.CANCELLED, h.service.get(live.subscriptionId(), "user-1").state());
        assertEquals("ALREADY_TERMINAL",
                assertThrows(BadRequestException.class, () -> h.service.cancel(live.subscriptionId(), "user-1")).errorCode());
    }

    private record FakeRun(String id, String agentId, String ownerUserId, String status) {
    }

    private record Harness(InMemoryEventSubscriptionRuntime runtime, EventSubscriptionConfig config,
                           Map<String, FakeRun> runs, EventSubscriptionService service) {
    }
}
