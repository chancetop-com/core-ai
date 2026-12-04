package ai.core.server.speech;

import ai.core.server.audio.AzureCustomVoiceClient;
import ai.core.server.audio.AzureCustomVoiceClient.Operation;
import ai.core.server.audio.AzureCustomVoiceClient.OperationStatus;
import ai.core.server.settings.SystemSettingsService;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.function.Supplier;

/**
 * Moves a profile forward after the create request has returned, from what Azure reports. It never
 * creates anything: the samples are gone by then, so a profile that missed the create request's wait
 * window can only be observed or failed here.
 *
 * @author stephen
 */
class SpeechVoiceProgress {
    private static final Logger LOGGER = LoggerFactory.getLogger(SpeechVoiceProgress.class);
    private static final Duration INFLIGHT_GRACE = Duration.ofMinutes(2);
    private static final Duration ABANDON_AFTER = Duration.ofMinutes(10);

    private final SpeechVoiceStore store;
    private final AzureCustomVoiceClient azure;
    private final SystemSettingsService settingsService;
    private final Supplier<ZonedDateTime> clock;

    SpeechVoiceProgress(SpeechVoiceStore store, AzureCustomVoiceClient azure, SystemSettingsService settingsService,
                        Supplier<ZonedDateTime> clock) {
        this.store = store;
        this.azure = azure;
        this.settingsService = settingsService;
        this.clock = clock;
    }

    PgSpeechVoiceRow advance(PgSpeechVoiceRow row) {
        return switch (row.status) {
            case CREATING_CONSENT -> advanceConsent(row);
            case CREATING_VOICE -> advanceVoice(row);
            default -> row;
        };
    }

    void applyVoice(String id, Operation voice) {
        var now = clock.get();
        switch (voice.status()) {
            case SUCCEEDED -> store.updateIf(id, current -> current.status == SpeechVoiceStatus.CREATING_VOICE, current -> {
                if (!SpeechVoiceRules.hasText(current.speakerProfileId)) current.speakerProfileId = voice.speakerProfileId();
                current.updatedAt = now;
                if (SpeechVoiceRules.hasText(current.speakerProfileId) && SpeechVoiceRules.hasText(current.azurePersonalVoiceId)) {
                    current.status = SpeechVoiceStatus.READY;
                } else {
                    current.status = SpeechVoiceStatus.FAILED;
                    current.failureCode = "SPEAKER_PROFILE_MISSING";
                    current.failureMessage = "Azure reported the voice as ready without a speaker profile";
                }
            });
            case FAILED -> {
                var speaker = "SpeakerVerificationFailed".equals(voice.errorCode());
                failIf(id, SpeechVoiceStatus.CREATING_VOICE,
                        speaker ? "SPEAKER_VERIFICATION_FAILED" : voice.errorCode() == null ? "PERSONAL_VOICE_FAILED" : voice.errorCode(),
                        speaker ? "Speaker verification failed: consent audio and voice sample(s) must be recorded by the same speaker"
                                + " in a quiet environment" : SpeechVoiceRules.message(voice.errorMessage(), "Azure failed to create the personal voice"),
                        null, null);
            }
            default -> store.updateIf(id, current -> current.status == SpeechVoiceStatus.CREATING_VOICE, current -> current.updatedAt = now);
        }
    }

    void failConsent(PgSpeechVoiceRow row, Operation consent) {
        var code = consent.errorCode() == null ? "ConsentFailed" : consent.errorCode();
        failIf(row.id, SpeechVoiceStatus.CREATING_CONSENT, "CONSENT_VERIFICATION_FAILED",
                "Consent audio verification failed; run 'core-ai-cli speech voice consent-text' and re-record in the same language"
                        + " as the sample" + (consent.errorMessage() == null ? "" : " (" + consent.errorMessage() + ")"),
                SpeechVoiceConsentStatus.FAILED, code);
        try {
            cleanupConsent(row);
        } catch (RuntimeException e) {
            LOGGER.warn("consent cleanup deferred to reconciliation, id={}", row.id, e);
        }
    }

    void cleanupConsent(PgSpeechVoiceRow row) {
        if (row.consentStatus == SpeechVoiceConsentStatus.SUCCEEDED) {
            azure.deletePersonalVoice(SpeechVoiceRules.personalVoiceId(row));
        }
        azure.deleteConsent(row.azureConsentId);
        var now = clock.get();
        store.updateIf(row.id, current -> current.status == SpeechVoiceStatus.FAILED, current -> current.consentCleanedAt = now);
    }

    void failIf(String id, SpeechVoiceStatus expected, String code, String message, SpeechVoiceConsentStatus consentStatus,
                String consentFailureCode) {
        var now = clock.get();
        store.updateIf(id, current -> current.status == expected, current -> {
            current.status = SpeechVoiceStatus.FAILED;
            current.failureCode = code;
            current.failureMessage = SpeechVoiceRules.message(message, code);
            if (consentStatus != null) current.consentStatus = consentStatus;
            if (consentFailureCode != null) current.consentFailureCode = consentFailureCode;
            current.updatedAt = now;
        });
    }

    private PgSpeechVoiceRow advanceConsent(PgSpeechVoiceRow row) {
        SpeechVoiceRules.requireSameResource(row, settingsService);
        if (row.consentStatus == null || row.consentStatus == SpeechVoiceConsentStatus.NOT_STARTED) {
            if (older(row, ABANDON_AFTER)) {
                failIf(row.id, SpeechVoiceStatus.CREATING_CONSENT, "UPLOAD_ABANDONED",
                        "the consent upload never completed; create the voice profile again", null, null);
            }
            return reload(row.id);
        }
        var consent = azure.getConsent(row.azureConsentId);
        if (consent.status() == OperationStatus.FAILED) {
            failConsent(row, consent);
        } else if (consent.status() == OperationStatus.SUCCEEDED && older(row, INFLIGHT_GRACE)) {
            failIf(row.id, SpeechVoiceStatus.CREATING_CONSENT, "VOICE_SAMPLE_UNAVAILABLE",
                    "consent was verified but the voice sample is no longer available; audio is not retained, create the voice"
                            + " profile again", SpeechVoiceConsentStatus.SUCCEEDED, null);
        }
        return reload(row.id);
    }

    private PgSpeechVoiceRow advanceVoice(PgSpeechVoiceRow row) {
        SpeechVoiceRules.requireSameResource(row, settingsService);
        try {
            applyVoice(row.id, azure.getPersonalVoice(SpeechVoiceRules.personalVoiceId(row)));
        } catch (NotFoundException e) {
            failIf(row.id, SpeechVoiceStatus.CREATING_VOICE, SpeechVoiceRules.errorCode(e), e.getMessage(), null, null);
        }
        return reload(row.id);
    }

    private PgSpeechVoiceRow reload(String id) {
        return store.get(id).orElseThrow(() -> new NotFoundException("voice profile not found: " + id, "VOICE_PROFILE_NOT_FOUND"));
    }

    private boolean older(PgSpeechVoiceRow row, Duration age) {
        return row.updatedAt == null || row.updatedAt.isBefore(clock.get().minus(age));
    }
}
