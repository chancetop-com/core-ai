package ai.core.event;

/**
 * @author stephen
 */
public enum DeliveryState {
    PENDING,
    SENDING,
    DISPATCHED,
    FAILED,
    CANCELLED,
    DEAD_LETTER
}
