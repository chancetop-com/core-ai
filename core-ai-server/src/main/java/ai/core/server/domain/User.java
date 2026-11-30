package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class User {
    public String id;

    @NotNull
    public String name;

    public String email;

    public String passwordHash;

    public String apiKey;

    public ZonedDateTime apiKeyCreatedAt;

    @NotNull
    public String role = "user";

    @NotNull
    public String status = "pending";

    @NotNull
    public String userType = "internal";

    public String ownerId;

    public String externalId;

    public Map<String, String> metadata;

    public List<OutboundCallerHeaderConfig> outboundCallerHeaders;

    // Session completion notifications: where this user wants to be told that a chat session
    // finished, and how long a turn must run before it is worth a message. All null = disabled.
    public String notifyChannelId;

    public String notifyRecipient;

    public Integer notifyMinMinutes;

    public List<String> favoriteAgentIds;

    public String createdBy;

    public List<ResourcePermission> permissions;

    public Long quotaInputTokens;

    public Long quotaOutputTokens;

    public ZonedDateTime quotaWindowStart;

    public Long quotaConsumedInputTokens;

    public Long quotaConsumedOutputTokens;

    @NotNull
    public ZonedDateTime createdAt;

    public ZonedDateTime lastLoginAt;
}
