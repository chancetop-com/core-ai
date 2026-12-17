package ai.core.server.settings;

import ai.core.api.server.settings.SystemSettingsRequest;
import ai.core.api.server.settings.SystemSettingsView;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.SystemSettings;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.memory.AgentMemoryConsolidationJob;
import ai.core.server.skill.SkillRepoSyncJob;
import ai.core.server.gateway.GatewayModelStore;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author stephen
 */
public class SystemSettingsService {
    private static final String SETTINGS_ID = "default";
    // the sync job wakes every tick, an interval below that would silently run at tick cadence
    static final int MIN_SKILL_REPO_SYNC_INTERVAL_MINUTES = SkillRepoSyncJob.TICK_MINUTES;
    static final int MAX_SKILL_REPO_SYNC_INTERVAL_MINUTES = 7 * 24 * 60;

    public String defaultMemoryExtractionModel = AgentMemoryConsolidationJob.DEFAULT_EXTRACTION_MODEL;
    public String defaultLlmModel;

    @Inject
    SystemSettingsStore systemSettingsStore;
    @Inject
    GatewayModelStore gatewayModelStore;
    @Inject
    GatewayRoutingEngine gatewayRoutingEngine;
    @Inject
    UserStore userStore;
    @Inject
    GatewaySecretProtector secretProtector;

    // wired by ObjectStorageModule, which owns the resolver; absent in unit tests that never touch storage
    public ObjectStorageServiceResolver storageResolver;

    public SystemSettingsView get(String userId) {
        requireAdmin(userId);
        return toView(entity());
    }

    public SystemSettingsView update(SystemSettingsRequest request, String userId) {
        requireAdmin(userId);
        if (request == null) throw new BadRequestException("request is required");
        var models = normalizeAndValidate(request);
        SystemSettingsValidation.validateIntegrations(request);

        var now = ZonedDateTime.now();
        var entity = entity();
        SystemSettingsStorageGuard.validate(this, request);
        if (entity == null) {
            entity = new SystemSettings();
            entity.id = SETTINGS_ID;
            entity.createdBy = userId;
            entity.createdAt = now;
            applyAll(entity, models, request, userId, now);
            systemSettingsStore.insert(entity);
        } else {
            applyAll(entity, models, request, userId, now);
            systemSettingsStore.replace(entity);
        }
        return toView(entity);
    }

    private void applyAll(SystemSettings entity, NormalizedSettings models, SystemSettingsRequest request, String userId, ZonedDateTime now) {
        applyModels(entity, models);
        applyIntegrations(entity, request);
        applySkillRepoSync(entity, request);
        DesktopConversationPolicy.apply(entity, request);
        TraceArchiveSettings.apply(entity, request);
        entity.updatedBy = userId;
        entity.updatedAt = now;
    }

    private NormalizedSettings normalizeAndValidate(SystemSettingsRequest request) {
        var memoryExtractionModel = normalizeModel(request.memoryExtractionModel);
        validateMemoryExtractionModel(memoryExtractionModel);
        var llmModel = normalizeModel(request.llmModel);
        validateChatModel(llmModel);
        var captionImageModel = normalizeModel(request.captionImageModel);
        validateChatModel(captionImageModel);
        var summarizePdfModel = normalizeModel(request.summarizePdfModel);
        validateModelExists(summarizePdfModel, "summarizePdfModel");
        var imageGenerationModel = normalizeModel(request.imageGenerationModel);
        validateModelExists(imageGenerationModel, "imageGenerationModel");
        var videoGenerationModel = normalizeModel(request.videoGenerationModel);
        validateModelExists(videoGenerationModel, "videoGenerationModel");
        var videoUnderstandingModel = normalizeModel(request.videoUnderstandingModel);
        validateModelExists(videoUnderstandingModel, "videoUnderstandingModel");
        var speechTranscriptionModel = normalizeModel(request.speechTranscriptionModel);
        SpeechSettingsSupport.validate(speechTranscriptionModel, "audio.transcriptions",
                request, entity(), gatewayModelStore, secretProtector);
        var speechSynthesisModel = normalizeModel(request.speechSynthesisModel);
        SpeechSettingsSupport.validate(speechSynthesisModel, "audio.speech",
                request, entity(), gatewayModelStore, secretProtector);
        return new NormalizedSettings(memoryExtractionModel, llmModel, captionImageModel,
                summarizePdfModel, imageGenerationModel, videoGenerationModel, videoUnderstandingModel,
                speechTranscriptionModel, speechSynthesisModel);
    }

    private void applyModels(SystemSettings entity, NormalizedSettings models) {
        entity.memoryExtractionModel = models.memoryExtractionModel();
        entity.llmModel = models.llmModel();
        entity.captionImageModel = models.captionImageModel();
        entity.summarizePdfModel = models.summarizePdfModel();
        entity.imageGenerationModel = models.imageGenerationModel();
        entity.videoGenerationModel = models.videoGenerationModel();
        entity.videoUnderstandingModel = models.videoUnderstandingModel();
        entity.speechTranscriptionModel = models.speechTranscriptionModel();
        entity.speechSynthesisModel = models.speechSynthesisModel();
    }

    private void applyIntegrations(SystemSettings entity, SystemSettingsRequest request) {
        if (request.sandboxSnapshotEnabled != null) entity.sandboxSnapshotEnabled = request.sandboxSnapshotEnabled;
        // null clears the override, so the deployment default applies again
        entity.sandboxAttachmentMaxBytes = request.sandboxAttachmentMaxBytes;
        entity.storageProvider = normalizeModel(request.storageProvider);
        entity.azureBlobArtifactContainer = normalizeModel(request.azureBlobArtifactContainer);
        entity.azureBlobPublicArtifactContainer = normalizeModel(request.azureBlobPublicArtifactContainer);
        entity.azureBlobAccountName = normalizeModel(request.azureBlobAccountName);
        if (request.azureBlobAccountKey != null && !request.azureBlobAccountKey.isBlank()) {
            entity.azureBlobAccountKey = secretProtector.protect(request.azureBlobAccountKey.trim());
        }
        entity.azureBlobMultimodalContainer = normalizeModel(request.azureBlobMultimodalContainer);
        entity.azureBlobPublicBaseUrl = normalizeModel(request.azureBlobPublicBaseUrl);
        entity.azureBlobCdnBaseUrl = normalizeModel(request.azureBlobCdnBaseUrl);
        if (request.azureSpeechKey != null && !request.azureSpeechKey.isBlank()) {
            entity.azureSpeechKey = secretProtector.protect(request.azureSpeechKey.trim());
        }
        entity.azureSpeechRegion = normalizeModel(request.azureSpeechRegion);
        entity.azureSpeechEndpoint = normalizeModel(request.azureSpeechEndpoint);
        entity.githubAppId = normalizeModel(request.githubAppId);
        entity.githubAppInstallationId = normalizeModel(request.githubAppInstallationId);
        if (request.githubAppPrivateKey != null && !request.githubAppPrivateKey.isBlank()) {
            entity.githubAppPrivateKey = secretProtector.protect(request.githubAppPrivateKey.trim());
        }
        if (request.decisionMultimodalEnabled != null) entity.decisionMultimodalEnabled = request.decisionMultimodalEnabled;
        entity.decisionMultimodalAllowedUriHosts = normalizeModel(request.decisionMultimodalAllowedUriHosts);
        if (request.decisionAuditFullMediaPath != null) entity.decisionAuditFullMediaPath = request.decisionAuditFullMediaPath;
    }

    private void applySkillRepoSync(SystemSettings entity, SystemSettingsRequest request) {
        if (request.skillRepoSyncEnabled != null) entity.skillRepoSyncEnabled = request.skillRepoSyncEnabled;
        if (request.skillRepoSyncIntervalMinutes != null) entity.skillRepoSyncIntervalMinutes = request.skillRepoSyncIntervalMinutes;
    }

    public String desktopDirectConversationMode() {
        return DesktopConversationPolicy.mode(entity());
    }

    public List<String> desktopDirectConversationAgents() {
        return DesktopConversationPolicy.agents(entity());
    }

    public String memoryExtractionModel() {
        var entity = entity();
        var configured = entity == null ? null : normalizeModel(entity.memoryExtractionModel);
        return configured == null ? defaultMemoryExtractionModel : configured;
    }

    /**
     * Default chat model explicitly chosen on the settings page, null when never configured here.
     * Callers prefer this choice over gateway routing defaults, while {@link #llmModel()} keeps the
     * agent.properties fallback for deployments without a gateway. A disabled gateway model reads as
     * unset as well, so disabling a model degrades every run to the gateway default instead of failing.
     * A model only a pool the agent runtime never uses reads as unset for the same reason.
     */
    public String configuredLlmModel() {
        var entity = entity();
        var model = entity == null ? null : normalizeModel(entity.llmModel);
        return isRoutableChatModelInPlane(model, GatewayTrafficPlane.AGENT) ? model : null;
    }

    public String llmModel() {
        var configured = configuredLlmModel();
        return configured == null ? defaultLlmModel : configured;
    }

    public String captionImageModel() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.captionImageModel);
    }

    public String summarizePdfModel() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.summarizePdfModel);
    }

    /**
     * Configured default image model, resolved per call so admin changes apply without a restart.
     * A model that has been disabled in the gateway reads as unset, which keeps it out of the agent
     * variables; callers then fall back to the gateway's own default.
     */
    public String imageGenerationModel() {
        var entity = entity();
        return entity == null ? null : enabledModel(normalizeModel(entity.imageGenerationModel));
    }

    /** Configured default video model, disabled models read as unset - see {@link #imageGenerationModel()}. */
    public String videoGenerationModel() {
        var entity = entity();
        return entity == null ? null : enabledModel(normalizeModel(entity.videoGenerationModel));
    }

    /**
     * Model id while the gateway still routes it, null once it is disabled.
     * Only an explicit false hides a model: legacy documents without the enabled field keep routing.
     */
    private String enabledModel(String model) {
        if (model == null) return null;
        return gatewayModelStore.existsEnabledModel(model) ? model : null;
    }

    /**
     * The one criterion for a chat-model setting, shared by write validation and read resolution: an enabled
     * chat model (chat.completions or responses) that the plane can route. The store answers "enabled and
     * chat-capable", the routing engine answers "this plane can serve it" (enabled provider, plus pool
     * membership once plane routing is on); neither half alone is the answer, and a setting that one side
     * accepts while the other drops it is silently ignored at run time.
     */
    private boolean isRoutableChatModelInPlane(String model, GatewayTrafficPlane plane) {
        if (model == null) return false;
        return gatewayModelStore.existsEnabledChatModel(model) && gatewayRoutingEngine.isRoutableInPlane(model, plane);
    }

    public String videoUnderstandingModel() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.videoUnderstandingModel);
    }

    /** Configured ASR model, or azure-speech while the Azure credential is usable. */
    public String speechTranscriptionModel() {
        var entity = entity();
        return entity == null ? null : SpeechSettingsSupport.resolve(normalizeModel(entity.speechTranscriptionModel),
                "audio.transcriptions", entity, gatewayModelStore, secretProtector);
    }
    /** Configured TTS model, or azure-speech while the Azure credential is usable. */
    public String speechSynthesisModel() {
        var entity = entity();
        return entity == null ? null : SpeechSettingsSupport.resolve(normalizeModel(entity.speechSynthesisModel),
                "audio.speech", entity, gatewayModelStore, secretProtector);
    }
    public boolean sandboxSnapshotEnabled() {
        var entity = entity();
        return entity != null && Boolean.TRUE.equals(entity.sandboxSnapshotEnabled);
    }

    public SystemSettings current() {
        return entity();
    }

    /** Scheduled repo sync is on unless explicitly disabled; legacy documents without the field keep it on. */
    public boolean skillRepoSyncEnabled() {
        return skillRepoSyncEnabled(entity());
    }

    private boolean skillRepoSyncEnabled(SystemSettings entity) {
        return entity == null || !Boolean.FALSE.equals(entity.skillRepoSyncEnabled);
    }

    /** Interval between scheduled repo sweeps, defaulted when never configured. */
    public int skillRepoSyncIntervalMinutes() {
        return skillRepoSyncIntervalMinutes(entity());
    }

    private int skillRepoSyncIntervalMinutes(SystemSettings entity) {
        var configured = entity == null ? null : entity.skillRepoSyncIntervalMinutes;
        return configured == null ? SkillRepoSyncJob.DEFAULT_SYNC_INTERVAL_MINUTES : configured;
    }

    public String storageProvider() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.storageProvider);
    }

    public ObjectStorageServiceResolver.Settings objectStorageSettings() {
        var entity = entity();
        return entity == null ? null : new ObjectStorageServiceResolver.Settings(normalizeModel(entity.storageProvider), normalizeModel(entity.azureBlobAccountName),
                unprotect(entity.azureBlobAccountKey), normalizeModel(entity.azureBlobPublicBaseUrl), normalizeModel(entity.azureBlobCdnBaseUrl));
    }

    public String azureBlobArtifactContainer() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.azureBlobArtifactContainer);
    }

    public String azureBlobPublicArtifactContainer() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.azureBlobPublicArtifactContainer);
    }

    public String azureBlobAccountName() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.azureBlobAccountName);
    }

    public String azureBlobAccountKey() {
        var entity = entity();
        return entity == null ? null : unprotect(entity.azureBlobAccountKey);
    }

    public String azureBlobMultimodalContainer() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.azureBlobMultimodalContainer);
    }

    public String azureBlobPublicBaseUrl() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.azureBlobPublicBaseUrl);
    }

    public String azureBlobCdnBaseUrl() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.azureBlobCdnBaseUrl);
    }

    public String azureSpeechKey() {
        var entity = entity();
        return entity == null ? null : unprotect(entity.azureSpeechKey);
    }

    public String azureSpeechRegion() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.azureSpeechRegion);
    }

    public String azureSpeechEndpoint() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.azureSpeechEndpoint);
    }

    public String githubAppId() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.githubAppId);
    }

    public String githubAppInstallationId() {
        var entity = entity();
        return entity == null ? null : normalizeModel(entity.githubAppInstallationId);
    }

    public String githubAppPrivateKey() {
        var entity = entity();
        return entity == null ? null : unprotect(entity.githubAppPrivateKey);
    }

    private String unprotect(String value) {
        if (value == null) return null;
        return secretProtector.unprotect(value);
    }

    SystemSettings entity() {
        return systemSettingsStore.get(SETTINGS_ID).orElse(null);
    }

    private void validateMemoryExtractionModel(String model) {
        if (model != null && !isRoutableChatModelInPlane(model, GatewayTrafficPlane.AGENT)) {
            throw new BadRequestException("memoryExtractionModel must be an enabled chat gateway model (chat.completions or responses) routable in the agent plane: " + model);
        }
    }

    private void validateChatModel(String model) {
        if (model != null && !isRoutableChatModelInPlane(model, GatewayTrafficPlane.AGENT)) {
            throw new BadRequestException("llm model must be an enabled chat gateway model (chat.completions or responses) routable in the agent plane: " + model);
        }
    }

    private void validateModelExists(String model, String field) {
        if (model != null && !gatewayModelStore.existsEnabledModel(model)) {
            throw new BadRequestException(field + " must be an enabled gateway model: " + model);
        }
    }

    @SuppressFBWarnings("CC_CYCLOMATIC_COMPLEXITY")
    private SystemSettingsView toView(SystemSettings entity) {
        var view = new SystemSettingsView();
        view.memoryExtractionModel = entity == null ? null : normalizeModel(entity.memoryExtractionModel);
        view.defaultMemoryExtractionModel = defaultMemoryExtractionModel;
        view.llmModel = entity == null ? null : normalizeModel(entity.llmModel);
        view.defaultLlmModel = defaultLlmModel;
        view.captionImageModel = entity == null ? null : normalizeModel(entity.captionImageModel);
        view.summarizePdfModel = entity == null ? null : normalizeModel(entity.summarizePdfModel);
        view.imageGenerationModel = entity == null ? null : normalizeModel(entity.imageGenerationModel);
        view.videoGenerationModel = entity == null ? null : normalizeModel(entity.videoGenerationModel);
        view.videoUnderstandingModel = entity == null ? null : normalizeModel(entity.videoUnderstandingModel);
        view.speechTranscriptionModel = entity == null ? null : normalizeModel(entity.speechTranscriptionModel);
        view.speechSynthesisModel = entity == null ? null : normalizeModel(entity.speechSynthesisModel);
        view.sandboxSnapshotEnabled = entity != null && Boolean.TRUE.equals(entity.sandboxSnapshotEnabled);
        view.sandboxAttachmentMaxBytes = entity == null ? null : entity.sandboxAttachmentMaxBytes;
        view.defaultSandboxAttachmentMaxBytes = SandboxAttachmentLimit.DEFAULT_BYTES;
        view.skillRepoSyncEnabled = skillRepoSyncEnabled(entity);
        view.skillRepoSyncIntervalMinutes = skillRepoSyncIntervalMinutes(entity);
        view.traceArchiveIntervalMinutes = TraceArchiveSettings.resolveIntervalMinutes(entity);
        view.storageProvider = entity == null ? null : normalizeModel(entity.storageProvider);
        view.azureBlobArtifactContainer = entity == null ? null : normalizeModel(entity.azureBlobArtifactContainer);
        view.azureBlobPublicArtifactContainer = entity == null ? null : normalizeModel(entity.azureBlobPublicArtifactContainer);
        view.azureBlobAccountName = entity == null ? null : normalizeModel(entity.azureBlobAccountName);
        view.hasAzureBlobAccountKey = entity != null && entity.azureBlobAccountKey != null;
        view.azureBlobMultimodalContainer = entity == null ? null : normalizeModel(entity.azureBlobMultimodalContainer);
        view.azureBlobPublicBaseUrl = entity == null ? null : normalizeModel(entity.azureBlobPublicBaseUrl);
        view.azureBlobCdnBaseUrl = entity == null ? null : normalizeModel(entity.azureBlobCdnBaseUrl);
        view.hasAzureSpeechKey = entity != null && entity.azureSpeechKey != null;
        view.azureSpeechRegion = entity == null ? null : normalizeModel(entity.azureSpeechRegion);
        view.azureSpeechEndpoint = entity == null ? null : normalizeModel(entity.azureSpeechEndpoint);
        view.githubAppId = entity == null ? null : normalizeModel(entity.githubAppId);
        view.githubAppInstallationId = entity == null ? null : normalizeModel(entity.githubAppInstallationId);
        view.hasGithubAppPrivateKey = entity != null && entity.githubAppPrivateKey != null;
        view.desktopDirectConversationMode = DesktopConversationPolicy.mode(entity);
        view.desktopDirectConversationAgents = DesktopConversationPolicy.agents(entity);
        populateDecisionSettingsView(view, entity);
        view.createdBy = entity == null ? null : entity.createdBy;
        view.updatedBy = entity == null ? null : entity.updatedBy;
        view.createdAt = entity == null ? null : entity.createdAt;
        view.updatedAt = entity == null ? null : entity.updatedAt;
        return view;
    }

    private void populateDecisionSettingsView(SystemSettingsView view, SystemSettings entity) {
        view.decisionMultimodalEnabled = entity != null && Boolean.TRUE.equals(entity.decisionMultimodalEnabled);
        view.decisionMultimodalAllowedUriHosts = entity == null ? null : normalizeModel(entity.decisionMultimodalAllowedUriHosts);
        view.decisionAuditFullMediaPath = entity != null && Boolean.TRUE.equals(entity.decisionAuditFullMediaPath);
    }

    private void requireAdmin(String userId) {
        if (userId == null) throw new ForbiddenException("admin required");
        var user = userStore.get(userId).orElseThrow(() -> new ForbiddenException("admin required"));
        if (!"admin".equals(user.role)) throw new ForbiddenException("admin required");
    }

    private String normalizeModel(String value) {
        if (value == null) return null;
        var trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record NormalizedSettings(String memoryExtractionModel, String llmModel, String captionImageModel,
                                      String summarizePdfModel, String imageGenerationModel, String videoGenerationModel,
                                      String videoUnderstandingModel, String speechTranscriptionModel, String speechSynthesisModel) { }
}
