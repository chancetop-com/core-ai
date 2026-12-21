package ai.core.event;

/**
 * Outcome returned by an {@link EventTriggerSink} after attempting to dispatch a trigger.
 *
 * @author stephen
 */
public record TriggerOutcome(Status status, String triggerKind, String triggerRef, String error) {

    public static TriggerOutcome dispatched(String triggerKind, String triggerRef) {
        return new TriggerOutcome(Status.DISPATCHED, triggerKind, triggerRef, null);
    }

    public static TriggerOutcome retryableFailure(String error) {
        return new TriggerOutcome(Status.RETRYABLE_FAILURE, null, null, error);
    }

    public static TriggerOutcome nonRetryableFailure(String error) {
        return new TriggerOutcome(Status.NON_RETRYABLE_FAILURE, null, null, error);
    }

    public enum Status {
        DISPATCHED,
        RETRYABLE_FAILURE,
        NON_RETRYABLE_FAILURE
    }
}
