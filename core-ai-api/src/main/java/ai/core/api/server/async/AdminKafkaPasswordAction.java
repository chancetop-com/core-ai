package ai.core.api.server.async;

import core.framework.api.json.Property;

/**
 * Explicit credential mutation action for Admin Kafka SASL password updates.
 *
 * @author xander
 */
public enum AdminKafkaPasswordAction {
    @Property(name = "KEEP")
    KEEP,
    @Property(name = "REPLACE")
    REPLACE,
    @Property(name = "CLEAR")
    CLEAR
}
