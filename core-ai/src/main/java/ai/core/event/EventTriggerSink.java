package ai.core.event;

/**
 * SPI for delivering a matched event trigger to a subscriber endpoint.
 *
 * @author stephen
 */
public interface EventTriggerSink {
    TriggerOutcome trigger(EventTrigger trigger);
}
