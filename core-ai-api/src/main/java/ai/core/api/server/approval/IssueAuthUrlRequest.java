package ai.core.api.server.approval;

import core.framework.api.json.Property;

/**
 * @author Stephen
 */
public class IssueAuthUrlRequest {
    @Property(name = "rotate")
    public Boolean rotate;

    @Property(name = "token_ttl_seconds")
    public Integer tokenTtlSeconds;
}
