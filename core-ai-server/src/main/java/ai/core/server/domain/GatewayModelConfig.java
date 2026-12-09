package ai.core.server.domain;

import java.time.ZonedDateTime;
import java.util.List;

public class GatewayModelConfig {
    public String id;

    public String modelId;

    public String displayName;

    public String providerId;

    public String upstreamModel;

    public List<String> endpointTypes;

    public Boolean enabled;

    public Boolean isDefault;

    // route /messages requests whose model id is not registered to this model; only one model carries it
    public Boolean messagesFallback;

    // ordered gateway model ids tried when this model fails before producing any output;
    // an empty list disables failover for this model
    public List<String> fallbackModelIds;

    public Long priority;

    public Long contextWindow;

    public Boolean supportsStream;

    public Boolean supportsTools;

    public Boolean supportsVision;

    public Boolean supportsVideo;

    public Boolean supportsAudio;

    public Boolean supportsFile;

    // response_format type the model accepts: null/"json_schema" = structured outputs, "json_object" = JSON mode only
    public String responseFormat;

    public List<String> reasoningEfforts;

    // whether the upstream accepts the reasoning_effort parameter; null/true = allowed, false = stripped before forwarding
    public Boolean supportsReasoningEffort;

    // temperature forced onto every request to this model; null = the caller's temperature passes through.
    // Some deployments accept only the default value (e.g. Azure gpt-5/gpt-6 need 1)
    public Double temperature;

    // reference capability registry (media models): how many references of each modality the model
    // takes, and how its prompt addresses them. Seeded from the code-level family table; a null field
    // keeps the family default, so adding a model stays one admin row.
    public Integer maxImageReferences;

    public Integer maxVideoReferences;

    public Integer maxAudioReferences;

    public Integer maxMixedReferences;

    // AT_TOKEN | BRACKET | ANGLE_SUBJECT | REF_TAG | NONE
    public String addressingSyntax;

    public Boolean acceptsAudioReference;

    // video render facts the drama pipeline reports to its agent (design §9.1): whether the model
    // emits its own audio track, and the longest clip it can produce
    public Boolean nativeAudio;

    public Double maxOutputDurationSec;

    public Long maxVideoBytes;

    public Long maxVideoSeconds;

    public Double inputPricePer1MTokens;

    public Double outputPricePer1MTokens;

    // price per 1M cached input tokens; null = model has no cache pricing (all input billed at input_price_per_1m_tokens)
    public Double cacheReadInputPricePer1MTokens;

    // peak-hour multiplier applied to all prices (e.g. DeepSeek 2026-08 peak/off-peak pricing); null/1.0 = flat pricing
    public Double peakPriceMultiplier;

    public Double imagePricePerImage;

    public Double videoPricePerSecond;

    public String pricingSource;

    public ZonedDateTime pricingUpdatedAt;

    public String createdBy;

    public String updatedBy;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
