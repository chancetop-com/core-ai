package ai.core.server.costalert;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * Fired cost alert event. Unique index (rule_id, scope, scope_value, date)
 * guarantees each rule fires at most once per scope per day.
 *
 * @author stephen
 */
public class CostAlertEvent {
    public String id;

    @NotNull
    public String ruleId;

    @NotNull
    public String ruleName;

    @NotNull
    public ZonedDateTime date;

    @NotNull
    public String scope;

    @NotNull
    public String scopeValue;

    @NotNull
    public String metric;

    @NotNull
    public Double threshold;

    @NotNull
    public Double actualValue;

    @NotNull
    public String detail;

    @NotNull
    public String status = "sent";

    @NotNull
    public ZonedDateTime createdAt;
}
