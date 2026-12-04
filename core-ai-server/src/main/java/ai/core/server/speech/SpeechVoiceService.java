package ai.core.server.speech;

import ai.core.api.server.speech.SpeechVoiceConsentTextView;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.audio.AzureCustomVoiceClient;
import ai.core.server.audio.AzureCustomVoiceClient.ConsentRequest;
import ai.core.server.audio.AzureCustomVoiceClient.Operation;
import ai.core.server.audio.AzureCustomVoiceClient.OperationStatus;
import ai.core.server.audio.AzureCustomVoiceClient.PersonalVoiceRequest;
import ai.core.server.audio.AzureCustomVoiceClient.VoiceAudio;
import ai.core.server.audio.VoiceCloningErrors;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import core.framework.web.service.RemoteServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.function.Supplier;

/**
 * Voice cloning lifecycle on Azure Personal Voice. A profile is inserted first, then the provider is
 * called with ids derived from the profile id, so a crash or retry never leaves an unowned cloud
 * resource. State moves {@code CREATING_CONSENT -> CREATING_VOICE -> READY}; provider consent is tracked
 * separately because it completes asynchronously.
 * <p>
 * Raw consent and sample audio are never stored, so the personal voice can only be created while the
 * create request still holds the samples: the request waits a bounded time for consent verification
 * and creates the voice itself. Later refreshes (lazy {@code GET} and the reconciliation job) go through
 * {@link SpeechVoiceProgress} and can only observe or fail a profile that missed that window.
 *
 * @author stephen
 */
public class SpeechVoiceService {
    public static final String PROVIDER = "azure-speech";
    public static final String DEFAULT_BASE_MODEL = "MAI-Voice-2";
    public static final List<String> SUPPORTED_BASE_MODELS = List.of("MAI-Voice-2", "DragonLatestNeural",
            "DragonHDOmniLatestNeural", "PhoenixLatestNeural");
    public static final List<String> SUPPORTED_REGIONS = List.of("westeurope", "eastus", "eastus2", "westus2", "southeastasia",
            "eastasia", "swedencentral");
    public static final String DEFAULT_LOCALE = "zh-CN";
    public static final List<String> SUPPORTED_LOCALES = List.of("zh-CN", "en-US");
    public static final long MAX_TOTAL_UPLOAD_BYTES = 9L * 1024 * 1024;
    public static final int MAX_SAMPLES = 5;
    public static final int RETRY_AFTER_SECONDS = 2;
    public static final String DEFAULT_PROJECT_ID = "core-ai-personal-voice";
    static final String CLEANUP_FAILED = "AZURE_CLEANUP_FAILED";
    private static final Logger LOGGER = LoggerFactory.getLogger(SpeechVoiceService.class);
    private static final String PROJECT_DESCRIPTION = "core-ai personal voices";
    private static final String ID_ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";
    private static final int ID_LENGTH = 16;
    private static final Duration REFRESH_THROTTLE = Duration.ofSeconds(5);
    private static final Duration RESUME_THROTTLE = Duration.ofSeconds(30);
    private static final Duration DELETE_RETRY_THROTTLE = Duration.ofSeconds(5);
    private static final Duration CLEANUP_ALERT_AFTER = Duration.ofHours(24);

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private final SecureRandom random = new SecureRandom();

    @Inject
    SpeechVoiceStore store;
    @Inject
    AzureCustomVoiceClient azure;
    @Inject
    SystemSettingsService settingsService;
    @Inject
    PermissionService permissionService;
    @Inject
    UserStore userStore;

    public String projectId = DEFAULT_PROJECT_ID;
    public int maxActiveVoices = 5;
    public int maxCreationsPerHour = 5;
    Supplier<ZonedDateTime> clock = ZonedDateTime::now;
    Sleeper sleeper = SpeechVoiceService::sleep;
    Supplier<String> idGenerator = this::randomSuffix;
    Duration consentPollInterval = Duration.ofSeconds(2);
    int consentPollAttempts = 15;

    public SpeechVoiceConsentTextView consentText(String locale, String talentName, String companyName) {
        return SpeechVoiceRules.consentText(locale, talentName, companyName);
    }

    public boolean azureConfigured() {
        return SpeechVoiceRules.hasText(settingsService.azureSpeechKey()) && SpeechVoiceRules.hasText(settingsService.azureSpeechRegion());
    }

    public boolean regionSupported() {
        return SpeechVoiceRules.regionSupported(settingsService.azureSpeechRegion());
    }

    public PgSpeechVoiceRow create(String userId, CreateCommand command) {
        requireHuman(userId);
        requireCloningConfigured();
        SpeechVoiceRules.validate(command);
        var target = insertOrResume(newRow(userId, command));
        return upload(target, command);
    }

    public List<PgSpeechVoiceRow> list(String userId, SpeechVoiceStatus status, boolean all) {
        if (all && !isAdmin(userId)) throw forbidden();
        return store.list(all ? null : userId, status, 200);
    }

    public PgSpeechVoiceRow get(String userId, String id) {
        var row = load(id, false);
        requireAccess(userId, row);
        return refreshIfDue(row);
    }

    /** The profile a synthesis request may use: it exists, belongs to the caller, is READY and matches the configured Azure resource. */
    public PgSpeechVoiceRow resolveReadyVoice(String id, String userId) {
        var row = load(id, false);
        requireAccess(userId, row);
        if (row.status == SpeechVoiceStatus.CREATING_CONSENT || row.status == SpeechVoiceStatus.CREATING_VOICE) {
            row = refreshIfDue(row);
        }
        switch (row.status) {
            case READY -> {
                SpeechVoiceRules.requireSameResource(row, settingsService);
                if (!SpeechVoiceRules.hasText(row.speakerProfileId)) throw new IllegalStateException("voice profile has no speaker profile: " + row.id);
                return row;
            }
            case FAILED -> throw new BadRequestException("voice profile " + row.id + " failed: " + row.failureCode + ": "
                    + row.failureMessage, "VOICE_PROFILE_FAILED");
            case CREATING_CONSENT, CREATING_VOICE -> throw new ConflictException("voice profile " + row.id
                    + " is still being created; retry after status becomes READY", "VOICE_PROFILE_NOT_READY");
            default -> throw notFound(id);
        }
    }

    /** Marks the profile DELETING (single winner) and cascades the provider cleanup; the returned row says whether it finished. */
    public PgSpeechVoiceRow delete(String userId, String id) {
        requireHuman(userId);
        var row = load(id, false);
        requireAccess(userId, row);
        if (row.status != SpeechVoiceStatus.DELETING) {
            var now = clock.get();
            var won = store.updateIf(id, current -> deletable(current.status), current -> {
                current.status = SpeechVoiceStatus.DELETING;
                current.updatedAt = now;
                current.lastRefreshedAt = now;
            });
            if (won) return cascadeDelete(load(id, true));
            row = load(id, false);
        }
        if (row.status != SpeechVoiceStatus.DELETING || !store.claimRefresh(id, DELETE_RETRY_THROTTLE)) return row;
        return cascadeDelete(row);
    }

    PgSpeechVoiceRow refreshIfDue(PgSpeechVoiceRow row) {
        if (row.status != SpeechVoiceStatus.CREATING_CONSENT && row.status != SpeechVoiceStatus.CREATING_VOICE) return row;
        if (!store.claimRefresh(row.id, REFRESH_THROTTLE)) return row;
        return advance(row);
    }

    PgSpeechVoiceRow advance(PgSpeechVoiceRow row) {
        return progress().advance(row);
    }

    /** Retries the provider cleanup of a DELETING profile; flags it once it has been failing for a day. */
    PgSpeechVoiceRow retryDelete(PgSpeechVoiceRow row) {
        try {
            return cascadeDelete(row);
        } catch (RuntimeException e) {
            if (row.updatedAt != null && row.updatedAt.isBefore(clock.get().minus(CLEANUP_ALERT_AFTER))
                    && !CLEANUP_FAILED.equals(row.failureCode)) {
                store.updateIf(row.id, current -> current.status == SpeechVoiceStatus.DELETING, current -> current.failureCode = CLEANUP_FAILED);
                LOGGER.warn("voice profile cleanup has been failing for over 24h, needs manual intervention, id={}", row.id, e);
            }
            throw e;
        }
    }

    void cleanupConsent(PgSpeechVoiceRow row) {
        progress().cleanupConsent(row);
    }

    private SpeechVoiceProgress progress() {
        return new SpeechVoiceProgress(store, azure, settingsService, clock);
    }

    private PgSpeechVoiceRow upload(PgSpeechVoiceRow row, CreateCommand command) {
        var progress = progress();
        Operation consent;
        try {
            azure.ensureProject(row.azureProjectId, PROJECT_DESCRIPTION);
            consent = azure.createConsent(new ConsentRequest(row.azureProjectId, row.azureConsentId, row.voiceTalentName,
                    row.companyName, row.locale, row.description, command.consent()));
        } catch (BadRequestException | ForbiddenException e) {
            progress.failIf(row.id, SpeechVoiceStatus.CREATING_CONSENT, SpeechVoiceRules.errorCode(e), e.getMessage(), null, null);
            throw e;
        } catch (RemoteServiceException e) {
            rememberUploadFailure(row.id, e);
            throw VoiceCloningErrors.recorded(e, row.id);
        } catch (RuntimeException e) {
            rememberUploadFailure(row.id, e);
            throw e;
        }
        var now = clock.get();
        var consentStatus = consentStatus(consent.status());
        store.updateIf(row.id, current -> current.status == SpeechVoiceStatus.CREATING_CONSENT, current -> {
            current.consentStatus = consentStatus;
            current.failureMessage = null;
            current.lastRefreshedAt = now;
            current.updatedAt = now;
        });
        var settled = awaitConsent(row, consent);
        switch (settled.status()) {
            case SUCCEEDED -> createVoice(row, command.samples());
            case FAILED -> progress.failConsent(row, settled);
            default -> progress.failIf(row.id, SpeechVoiceStatus.CREATING_CONSENT, "CONSENT_VERIFICATION_TIMEOUT",
                    "consent verification did not finish within " + consentPollInterval.multipliedBy(consentPollAttempts).toSeconds()
                            + "s; audio is not retained, create the voice profile again", null, null);
        }
        return load(row.id, true);
    }

    private Operation awaitConsent(PgSpeechVoiceRow row, Operation initial) {
        var current = initial;
        for (int attempt = 0; attempt < consentPollAttempts && pending(current.status()); attempt++) {
            sleeper.sleep(consentPollInterval);
            try {
                current = azure.getConsent(row.azureConsentId);
            } catch (RuntimeException e) {
                LOGGER.warn("consent poll failed, id={}", row.id, e);
                break;
            }
        }
        return current;
    }

    private void createVoice(PgSpeechVoiceRow row, List<VoiceAudio> samples) {
        var personalVoiceId = SpeechVoiceRules.personalVoiceId(row);
        Operation voice;
        try {
            voice = azure.createPersonalVoice(new PersonalVoiceRequest(row.azureProjectId, row.azureConsentId, personalVoiceId, samples));
        } catch (RuntimeException e) {
            progress().failIf(row.id, SpeechVoiceStatus.CREATING_CONSENT, SpeechVoiceRules.errorCode(e), e.getMessage(),
                    SpeechVoiceConsentStatus.SUCCEEDED, null);
            throw e;
        }
        var now = clock.get();
        store.updateIf(row.id, current -> current.status == SpeechVoiceStatus.CREATING_CONSENT, current -> {
            current.status = SpeechVoiceStatus.CREATING_VOICE;
            current.consentStatus = SpeechVoiceConsentStatus.SUCCEEDED;
            current.azurePersonalVoiceId = personalVoiceId;
            current.speakerProfileId = voice.speakerProfileId();
            current.lastRefreshedAt = now;
            current.updatedAt = now;
        });
        progress().applyVoice(row.id, voice);
    }

    private PgSpeechVoiceRow cascadeDelete(PgSpeechVoiceRow row) {
        SpeechVoiceRules.requireSameResource(row, settingsService);
        try {
            azure.deletePersonalVoice(SpeechVoiceRules.personalVoiceId(row));
            azure.deleteConsent(row.azureConsentId);
        } catch (ConflictException e) {
            rememberDeleteFailure(row.id, e);
            return load(row.id, true);
        } catch (RuntimeException e) {
            rememberDeleteFailure(row.id, e);
            throw e;
        }
        var now = clock.get();
        store.updateIf(row.id, current -> current.status == SpeechVoiceStatus.DELETING, current -> {
            current.status = SpeechVoiceStatus.DELETED;
            current.deletedAt = now;
            current.updatedAt = now;
            current.speakerProfileId = null;
            current.azurePersonalVoiceId = null;
            current.failureCode = null;
            current.failureMessage = null;
        });
        return load(row.id, true);
    }

    private void rememberUploadFailure(String id, RuntimeException error) {
        var now = clock.get();
        store.updateIf(id, current -> current.status == SpeechVoiceStatus.CREATING_CONSENT
                && current.consentStatus == SpeechVoiceConsentStatus.NOT_STARTED, current -> {
                    current.failureMessage = SpeechVoiceRules.message(error.getMessage(), SpeechVoiceRules.errorCode(error));
                    current.lastRefreshedAt = null;
                    current.updatedAt = now;
                });
    }

    private void rememberDeleteFailure(String id, RuntimeException error) {
        store.updateIf(id, current -> current.status == SpeechVoiceStatus.DELETING,
                current -> current.failureMessage = SpeechVoiceRules.message(error.getMessage(), SpeechVoiceRules.errorCode(error)));
    }

    private PgSpeechVoiceRow insertOrResume(PgSpeechVoiceRow row) {
        return switch (store.insert(row, maxActiveVoices, maxCreationsPerHour)) {
            case INSERTED -> row;
            case QUOTA_EXCEEDED -> throw VoiceCloningErrors.rateLimited("VOICE_QUOTA_EXCEEDED", "voice profile quota exceeded ("
                    + maxActiveVoices + " active profiles per user); delete an unused profile first");
            case RATE_LIMITED -> throw VoiceCloningErrors.rateLimited("VOICE_CREATION_RATE_LIMITED",
                    "too many voice creation attempts; retry later");
            case NAME_DUPLICATE -> resume(row);
        };
    }

    private PgSpeechVoiceRow resume(PgSpeechVoiceRow attempted) {
        var existing = store.findActiveByName(attempted.ownerUserId, attempted.displayName).orElse(null);
        if (existing != null && existing.status == SpeechVoiceStatus.CREATING_CONSENT
                && existing.consentStatus == SpeechVoiceConsentStatus.NOT_STARTED && store.claimRefresh(existing.id, RESUME_THROTTLE)) {
            return existing;
        }
        throw new ConflictException("a voice profile with this name already exists; choose another --name", "VOICE_NAME_DUPLICATE");
    }

    private PgSpeechVoiceRow newRow(String userId, CreateCommand command) {
        var now = clock.get();
        var row = new PgSpeechVoiceRow();
        row.id = "vp_" + idGenerator.get();
        row.ownerUserId = userId;
        row.displayName = command.displayName().trim();
        row.description = SpeechVoiceRules.hasText(command.description()) ? command.description().trim() : null;
        row.provider = PROVIDER;
        row.azureRegion = settingsService.azureSpeechRegion().trim();
        row.azureEndpoint = SpeechVoiceRules.normalizeEndpoint(settingsService.azureSpeechEndpoint());
        row.azureProjectId = projectId;
        row.azureConsentId = SpeechVoiceRules.personalVoiceId(row) + "-consent";
        row.consentStatus = SpeechVoiceConsentStatus.NOT_STARTED;
        row.baseModel = SpeechVoiceRules.hasText(command.baseModel()) ? command.baseModel().trim() : DEFAULT_BASE_MODEL;
        row.locale = SpeechVoiceRules.hasText(command.locale()) ? command.locale().trim() : DEFAULT_LOCALE;
        row.voiceTalentName = command.voiceTalentName().trim();
        row.companyName = command.companyName().trim();
        row.sampleCount = command.samples().size();
        row.sampleTotalBytes = SpeechVoiceRules.totalBytes(command);
        row.status = SpeechVoiceStatus.CREATING_CONSENT;
        row.lastRefreshedAt = now;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    private void requireHuman(String userId) {
        if (userId == null || userId.isBlank()) throw forbidden();
        if (permissionService.isApiUser(userId)) {
            throw new ForbiddenException("voice cloning is not available to API-key users", "VOICE_CLONING_API_USER_FORBIDDEN");
        }
    }

    private void requireCloningConfigured() {
        if (!azureConfigured()) throw new BadRequestException("Azure Speech is not configured on this server", "SPEECH_NOT_CONFIGURED");
        if (!SpeechVoiceRules.hasText(settingsService.azureSpeechEndpoint())) {
            throw new BadRequestException("set the Azure Speech endpoint (https://<resource>.cognitiveservices.azure.com) before using"
                    + " voice cloning", "VOICE_CLONING_ENDPOINT_REQUIRED");
        }
        if (!regionSupported()) {
            throw new BadRequestException("Azure region " + settingsService.azureSpeechRegion().trim() + " does not support Personal Voice"
                    + " (supported: " + String.join(", ", SUPPORTED_REGIONS) + ")", "VOICE_CLONING_REGION_UNSUPPORTED");
        }
    }

    private PgSpeechVoiceRow load(String id, boolean includeDeleted) {
        var row = id == null ? null : store.get(id).orElse(null);
        var gone = row == null || !includeDeleted && (row.deletedAt != null || row.status == SpeechVoiceStatus.DELETED);
        if (gone) throw notFound(id);
        return row;
    }

    private void requireAccess(String userId, PgSpeechVoiceRow row) {
        if (userId != null && userId.equals(row.ownerUserId)) return;
        if (!isAdmin(userId)) throw forbidden();
    }

    private boolean isAdmin(String userId) {
        if (userId == null) return false;
        return userStore.get(userId).map(user -> "admin".equals(user.role)).orElse(Boolean.FALSE);
    }

    private ForbiddenException forbidden() {
        return new ForbiddenException("you do not have access to this voice profile", "VOICE_PROFILE_FORBIDDEN");
    }

    private NotFoundException notFound(String id) {
        return new NotFoundException("voice profile not found: " + id, "VOICE_PROFILE_NOT_FOUND");
    }

    private boolean deletable(SpeechVoiceStatus status) {
        return status == SpeechVoiceStatus.CREATING_CONSENT || status == SpeechVoiceStatus.CREATING_VOICE
                || status == SpeechVoiceStatus.READY || status == SpeechVoiceStatus.FAILED;
    }

    private boolean pending(OperationStatus status) {
        return status == OperationStatus.NOT_STARTED || status == OperationStatus.RUNNING;
    }

    private SpeechVoiceConsentStatus consentStatus(OperationStatus status) {
        return switch (status) {
            case SUCCEEDED -> SpeechVoiceConsentStatus.SUCCEEDED;
            case FAILED -> SpeechVoiceConsentStatus.FAILED;
            default -> SpeechVoiceConsentStatus.RUNNING;
        };
    }

    private String randomSuffix() {
        var builder = new StringBuilder(ID_LENGTH);
        for (int i = 0; i < ID_LENGTH; i++) builder.append(ID_ALPHABET.charAt(random.nextInt(ID_ALPHABET.length())));
        return builder.toString();
    }

    public record CreateCommand(String displayName, String voiceTalentName, String companyName, String locale, String baseModel,
                                String description, VoiceAudio consent, List<VoiceAudio> samples) {
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration);
    }
}
