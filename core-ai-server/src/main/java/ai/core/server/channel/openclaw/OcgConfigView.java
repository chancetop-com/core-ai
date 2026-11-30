package ai.core.server.channel.openclaw;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class OcgConfigView {
    public String id;

    @NotNull
    public String channelId;

    @NotNull
    public String configJson;

    public String callbackSecret;

    @NotNull
    public Boolean enabled = Boolean.TRUE;

    public String sandboxId;

    public String sandboxIp;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
