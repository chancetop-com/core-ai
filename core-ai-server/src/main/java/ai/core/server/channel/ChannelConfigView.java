package ai.core.server.channel;

import core.framework.api.validate.NotNull;

import java.util.Map;

/**
 * @author stephen
 */
public class ChannelConfigView {
    public String channelId;
    public String channelType;
    public String mode;
    public Boolean enabled;
    public String agentId;
    public String userId;
    @NotNull
    public Boolean requireAuth = Boolean.TRUE;
    public Map<String, String> config;
    public Map<String, String> filterConfig;
    public Integer sessionTtlMinutes;
}
