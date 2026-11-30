package ai.core.server.domain;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * API key record for API users. Covers both temporary call keys (ctk_, scope=call)
 * and management keys (cmk_, scope=manage).
 *
 * @author stephen
 */
public class ApiKey {
    public String id;

    public String keyHash;

    public String keyPrefix;

    public String userId;

    public String scope;

    public Map<String, String> metadata;

    public String status;

    public ZonedDateTime expiresAt;

    public ZonedDateTime createdAt;

    public ZonedDateTime lastUsedAt;

    public ZonedDateTime revokedAt;
}
