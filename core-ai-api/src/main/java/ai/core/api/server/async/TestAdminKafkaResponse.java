package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * Result of an Admin Kafka connection and topic preflight check.
 *
 * @author xander
 */
public class TestAdminKafkaResponse {
    @NotNull
    @Property(name = "ok")
    public Boolean ok;

    @Property(name = "cluster_id")
    public String clusterId;

    @Property(name = "broker_count")
    public Integer brokerCount;

    @NotNull
    @Property(name = "checks")
    public List<CheckItem> checks;

    @Property(name = "error_code")
    public String errorCode;

    @Property(name = "error_message")
    public String errorMessage;

    public static class CheckItem {
        @NotNull
        @Property(name = "name")
        public String name;

        @NotNull
        @Property(name = "ok")
        public Boolean ok;

        @Property(name = "detail")
        public String detail;
    }
}
