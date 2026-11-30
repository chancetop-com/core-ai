package ai.core.server.domain;

/**
 * Resource-level access permission for API users (resourceType + resourceId).
 * P1 supports resourceType=agent with concrete agent ids.
 *
 * @author stephen
 */
public class ResourcePermission {
    public String resourceType;

    public String resourceId;
}
