package ai.core.api.server.async;

/**
 * Standard Kafka record header names attached to asynchronous result events so consumers can filter
 * without deserializing the JSON payload.
 *
 * @author xander
 */
public final class AsyncKafkaHeaders {
    public static final String SCHEMA_VERSION = "x-coreai-schema-version";
    public static final String BUSINESS_ID = "x-coreai-business-id";
    public static final String TARGET_ID = "x-coreai-target-id";
    public static final String TARGET_TYPE = "x-coreai-target-type";
    public static final String EVENT_TYPE = "x-coreai-event-type";
    public static final String STATUS = "x-coreai-status";

    private AsyncKafkaHeaders() {
    }
}
