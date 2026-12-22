package ai.core.server.event;

import ai.core.event.EventTrigger;
import ai.core.event.EventTriggerSink;
import ai.core.event.TriggerOutcome;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.run.AgentRunService;
import ai.core.server.runtime.CapacityExceededException;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

/**
 * {@link EventTriggerSink} launching a new idempotent {@code AgentRun} for an AGENT subscriber.
 *
 * @author stephen
 */
public class AgentRunTriggerSink implements EventTriggerSink {
    public static final String TRIGGER_KIND = "AGENT_RUN";

    private final AgentRunService agentRunService;

    public AgentRunTriggerSink(AgentRunService agentRunService) {
        this.agentRunService = agentRunService;
    }

    @Override
    public TriggerOutcome trigger(EventTrigger trigger) {
        var sub = trigger.subscription();
        try {
            var runId = agentRunService.triggerFromSubscription(
                    sub.subscriberId(), trigger.renderedPrompt(), sub.ownerUserId(), trigger.deliveryId());
            return TriggerOutcome.dispatched(TRIGGER_KIND, runId);
        } catch (CapacityExceededException e) {
            return TriggerOutcome.retryableFailure("CAPACITY_EXCEEDED: " + safeMessage(e));
        } catch (QuotaExceededException e) {
            return TriggerOutcome.nonRetryableFailure("QUOTA_EXCEEDED: " + safeMessage(e));
        } catch (ForbiddenException e) {
            return TriggerOutcome.nonRetryableFailure("SUBSCRIBER_FORBIDDEN: " + safeMessage(e));
        } catch (NotFoundException e) {
            return TriggerOutcome.nonRetryableFailure("SUBSCRIBER_UNAVAILABLE: " + safeMessage(e));
        } catch (BadRequestException | IllegalArgumentException e) {
            return TriggerOutcome.nonRetryableFailure("INVALID_SUBSCRIPTION: " + safeMessage(e));
        }
    }

    private String safeMessage(Throwable e) {
        var msg = e.getMessage();
        return msg == null || msg.isBlank() ? e.getClass().getSimpleName() : msg;
    }
}
