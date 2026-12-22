package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class SystemSettings {
    public String id;

    public String memoryExtractionModel;

    public String llmModel;

    public String captionImageModel;

    public String summarizePdfModel;

    public String imageGenerationModel;

    public String videoGenerationModel;

    public String videoUnderstandingModel;

    public String speechTranscriptionModel;

    public String speechSynthesisModel;

    public Boolean sandboxSnapshotEnabled;

    public Long sandboxAttachmentMaxBytes;

    public Integer sandboxSnapshotRetentionDays;

    public Boolean skillRepoSyncEnabled;

    public Integer skillRepoSyncIntervalMinutes;

    public Integer traceArchiveIntervalMinutes;

    public String storageProvider;

    public String azureBlobArtifactContainer;

    public String azureBlobPublicArtifactContainer;

    public String azureBlobAccountName;

    public String azureBlobAccountKey;

    public String azureBlobMultimodalContainer;

    public String azureBlobPublicBaseUrl;

    public String azureBlobCdnBaseUrl;

    public String azureSpeechKey;

    public String azureSpeechRegion;

    public String azureSpeechEndpoint;

    public String githubAppId;

    public String githubAppInstallationId;

    public String githubAppPrivateKey;

    // desktop direct conversation policy: inherit | off | all | selected (null/inherit uses the deployment env)
    public String desktopDirectConversationMode;

    // comma-separated agent ids for mode=selected
    public String desktopDirectConversationAgents;

    public String rbacRoles;

    // role -> trace scope mode (self|api|all); non-self entries only, default is self
    public String rbacTraceScopes;

    public Boolean runtimeAdmissionEnabled;

    public Integer runtimeHeapWatermarkPercent;

    public Integer runtimeMaxInFlightTurnsPerPod;

    public Integer runtimeMaxInFlightTurnsGlobal;

    public Integer runtimeMaxSessionsPerPod;

    public Integer runtimeMaxSessionsPerUser;

    public Integer runtimeMaxConcurrentTurnsPerUser;

    public Integer runtimeMaxQueuedMessagesPerSession;

    public Integer runtimeTurnTimeoutSeconds;

    public Integer runtimeSseMaxQueueDepth;

    public Long runtimeSseMaxQueueBytes;

    public Integer runtimeRunQueueCapacity;

    public Integer runtimeMaxConcurrentRunsPerPod;

    public Integer runtimeMaxSandboxesPerPod;

    public Integer runtimeMaxSandboxesPerUser;

    public Integer runtimeMaxSandboxMemoryMbPerUser;

    public Integer runtimeMaxSandboxesPerAgent;

    public Integer runtimeSpanIngestQueueCapacity;

    public Boolean decisionMultimodalEnabled;

    public String decisionMultimodalAllowedUriHosts;

    public Boolean decisionAuditFullMediaPath;

    public String createdBy;

    public String updatedBy;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
