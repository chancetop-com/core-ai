package ai.core.api.server.gateway;

import core.framework.api.json.Property;

import java.util.Map;

/**
 * @author stephen
 */
public class GatewayProviderRequest {
    @Property(name = "name")
    public String name;

    @Property(name = "type")
    public String type;

    @Property(name = "baseUrl")
    public String baseUrl;

    @Property(name = "apiKey")
    public String apiKey;

    @Property(name = "apiVersion")
    public String apiVersion;

    @Property(name = "enabled")
    public Boolean enabled;

    @Property(name = "allowPrivateNetwork")
    public Boolean allowPrivateNetwork;

    @Property(name = "modelPrefix")
    public String modelPrefix;

    @Property(name = "defaultChatModel")
    public String defaultChatModel;

    @Property(name = "defaultResponsesModel")
    public String defaultResponsesModel;

    @Property(name = "defaultImageModel")
    public String defaultImageModel;

    @Property(name = "defaultVideoModel")
    public String defaultVideoModel;

    @Property(name = "defaultDecisionModel")
    public String defaultDecisionModel;

    @Property(name = "mediaProtocol")
    public String mediaProtocol;

    @Property(name = "decisionProtocol")
    public String decisionProtocol;

    @Property(name = "mediaAuthType")
    public String mediaAuthType;

    @Property(name = "googleCredentialsJson")
    public String googleCredentialsJson;

    @Property(name = "vertexProjectId")
    public String vertexProjectId;

    @Property(name = "vertexLocation")
    public String vertexLocation;

    @Property(name = "vertexGcsBucket")
    public String vertexGcsBucket;

    @Property(name = "requestExtraBody")
    public String requestExtraBody;

    @Property(name = "timeoutSeconds")
    public Long timeoutSeconds;

    @Property(name = "connectTimeoutSeconds")
    public Long connectTimeoutSeconds;

    @Property(name = "creditUsdRate")
    public Double creditUsdRate;

    @Property(name = "pool")
    public String pool;

    @Property(name = "poolPriority")
    public Long poolPriority;

    @Property(name = "billingMode")
    public String billingMode;

    @Property(name = "monthlyFixedCostUsd")
    public Double monthlyFixedCostUsd;

    @Property(name = "modelManagementMode")
    public String modelManagementMode;

    @Property(name = "modelBindings")
    public Map<String, String> modelBindings;
}
