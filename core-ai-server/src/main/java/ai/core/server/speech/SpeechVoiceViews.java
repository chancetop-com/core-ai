package ai.core.server.speech;

import ai.core.api.server.speech.SpeechVoiceDeleteView;
import ai.core.api.server.speech.SpeechVoiceStatusView;
import ai.core.api.server.speech.SpeechVoiceView;

/**
 * Maps internal voice records to API views. The mapping is explicit field by field so provider
 * handles (Azure ids, speaker profile) can never leak through a future column addition.
 *
 * @author stephen
 */
public final class SpeechVoiceViews {
    public static SpeechVoiceView view(PgSpeechVoiceRow row) {
        var view = new SpeechVoiceView();
        view.id = row.id;
        view.displayName = row.displayName;
        view.description = row.description;
        view.provider = row.provider;
        view.region = row.azureRegion;
        view.baseModel = row.baseModel;
        view.locale = row.locale;
        view.voiceTalentName = row.voiceTalentName;
        view.companyName = row.companyName;
        view.sampleCount = row.sampleCount;
        view.status = statusView(row.status);
        view.consentFailureCode = row.consentFailureCode;
        view.failureCode = row.failureCode;
        view.failureMessage = row.failureMessage;
        view.retryAfterSeconds = inProgress(row.status) ? SpeechVoiceService.RETRY_AFTER_SECONDS : null;
        view.ownerUserId = row.ownerUserId;
        view.createdAt = row.createdAt;
        view.updatedAt = row.updatedAt;
        return view;
    }

    public static SpeechVoiceDeleteView deleteView(PgSpeechVoiceRow row) {
        var view = new SpeechVoiceDeleteView();
        view.id = row.id;
        view.status = statusView(row.status);
        return view;
    }

    public static SpeechVoiceStatusView statusView(SpeechVoiceStatus status) {
        return switch (status) {
            case CREATING_CONSENT -> SpeechVoiceStatusView.CREATING_CONSENT;
            case CREATING_VOICE -> SpeechVoiceStatusView.CREATING_VOICE;
            case READY -> SpeechVoiceStatusView.READY;
            case FAILED -> SpeechVoiceStatusView.FAILED;
            case DELETING -> SpeechVoiceStatusView.DELETING;
            case DELETED -> SpeechVoiceStatusView.DELETED;
        };
    }

    public static SpeechVoiceStatus status(SpeechVoiceStatusView view) {
        return switch (view) {
            case CREATING_CONSENT -> SpeechVoiceStatus.CREATING_CONSENT;
            case CREATING_VOICE -> SpeechVoiceStatus.CREATING_VOICE;
            case READY -> SpeechVoiceStatus.READY;
            case FAILED -> SpeechVoiceStatus.FAILED;
            case DELETING -> SpeechVoiceStatus.DELETING;
            case DELETED -> SpeechVoiceStatus.DELETED;
        };
    }

    private static boolean inProgress(SpeechVoiceStatus status) {
        return status == SpeechVoiceStatus.CREATING_CONSENT || status == SpeechVoiceStatus.CREATING_VOICE
                || status == SpeechVoiceStatus.DELETING;
    }

    private SpeechVoiceViews() {
    }
}