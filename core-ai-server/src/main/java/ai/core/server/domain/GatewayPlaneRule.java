package ai.core.server.domain;

import java.util.List;

/**
 * Per-plane routing configuration stored inside {@link GatewayRoutingPolicyConfig}.
 *
 * @author stephen
 */
public class GatewayPlaneRule {
    public String plane;

    public List<String> primaryPools;

    public Boolean overflowEnabled;

    public List<String> overflowPools;

    public String overflowTrigger;

    public String missingModelPolicy;

    public String messagesFallbackModelId;

    public String defaultChatModelId;
}
