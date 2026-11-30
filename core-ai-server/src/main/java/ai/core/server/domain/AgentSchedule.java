package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * @author stephen
 */
public class AgentSchedule {
    public String id;

    @NotNull
    public String agentId;

    public String name;

    public String remark;

    @NotNull
    public String userId;

    @NotNull
    public String cronExpression;

    public String timezone;

    @NotNull
    public Boolean enabled;

    public String input;

    public Map<String, String> variables;

    public String channelId;

    public String channelRecipientId;

    // optional project binding: runs fired by this schedule (and the artifacts they submit) are
    // attributed to this subject deterministically, no LLM attribution involved
    public String projectId;

    public String subjectId;

    @NotNull
    public ConcurrencyPolicy concurrencyPolicy;

    public ZonedDateTime nextRunAt;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;

    /**
     * Delivery target for run output — shared by the cron fire and manual trigger
     * so both paths behave identically.
     */
    public ChannelTarget channelTarget() {
        return new ChannelTarget(channelId, channelRecipientId);
    }
}
