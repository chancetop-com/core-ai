package ai.core.server.domain;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.time.ZonedDateTime;
import java.util.Map;

public class GatewayProviderConfig {
    public String id;

    public String name;

    public String type;

    public String baseUrl;

    @SuppressFBWarnings("UWF_NULL_FIELD")
    public String apiKey;

    public String apiKeyEncrypted;

    public String apiVersion;

    public Boolean enabled;

    public Boolean allowPrivateNetwork;

    public String modelPrefix;

    public String defaultChatModel;

    public String defaultResponsesModel;

    public String defaultImageModel;

    public String defaultVideoModel;

    public String defaultDecisionModel;

    public String mediaProtocol;

    public String decisionProtocol;

    public String mediaAuthType;

    public String googleCredentialsEncrypted;

    public String vertexProjectId;

    public String vertexLocation;

    public String vertexGcsBucket;

    public String requestExtraBody;

    public Long timeoutSeconds;

    public Long connectTimeoutSeconds;

    // USD per upstream credit (e.g. KIE credits); null = not configured, credits are recorded but not converted
    public Double creditUsdRate;

    public String pool;

    public Long poolPriority;

    public String billingMode;

    public Double monthlyFixedCostUsd;

    public String modelManagementMode;

    public Map<String, String> modelBindings;

    public String createdBy;

    public String updatedBy;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;

    public String lastTestStatus;

    public String lastTestMessage;

    public ZonedDateTime lastTestAt;
}
