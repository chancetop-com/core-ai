package ai.core.api.server.async;

import core.framework.api.json.Property;

/**
 * Command carried by a Kafka request record.
 *
 * @author xander
 */
public enum AsyncKafkaCommand {
    @Property(name = "SUBMIT")
    SUBMIT,
    @Property(name = "CANCEL")
    CANCEL
}
