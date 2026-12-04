package ai.core.server.speech;

import ai.core.api.server.speech.SpeechVoiceConsentTextView;
import ai.core.server.settings.SystemSettingsService;
import core.framework.log.ErrorCode;
import core.framework.web.exception.BadRequestException;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Stateless validation and naming rules of the voice profile service: the official consent statement,
 * create-request checks, the derived Azure identifiers and the resource-drift guard.
 *
 * @author stephen
 */
final class SpeechVoiceRules {
    private static final String ZH_TEMPLATE = "我（填入你的姓名）确认我的声音将会被（填入公司名称）使用于创建合成版本语音。";
    private static final String EN_TEMPLATE = "I [state your first and last name] am aware that recordings of my voice will be used by"
            + " [state the name of the company] to create and use a synthetic version of my voice.";
    private static final Set<String> BASE_MODELS = Set.copyOf(SpeechVoiceService.SUPPORTED_BASE_MODELS);
    private static final Set<String> LOCALES = Set.copyOf(SpeechVoiceService.SUPPORTED_LOCALES);
    private static final Set<String> REGIONS = Set.copyOf(SpeechVoiceService.SUPPORTED_REGIONS);
    private static final int MAX_NAME_LENGTH = 64;
    private static final int MAX_DESCRIPTION_LENGTH = 256;
    private static final int MAX_MESSAGE_LENGTH = 1000;

    static SpeechVoiceConsentTextView consentText(String locale, String talentName, String companyName) {
        var resolved = hasText(locale) ? locale.trim() : SpeechVoiceService.DEFAULT_LOCALE;
        var talent = hasText(talentName) ? talentName.trim() : "{talentName}";
        var company = hasText(companyName) ? companyName.trim() : "{companyName}";
        var view = new SpeechVoiceConsentTextView();
        view.locale = requireLocale(resolved);
        if ("zh-CN".equals(view.locale)) {
            view.template = ZH_TEMPLATE;
            view.rendered = "我，" + talent + "，确认我的声音将会被 " + company + " 使用于创建合成版本语音。";
        } else {
            view.template = EN_TEMPLATE;
            view.rendered = "I " + talent + " am aware that recordings of my voice will be used by " + company
                    + " to create and use a synthetic version of my voice.";
        }
        view.languageRequirement = "consent audio and voice sample must be recorded in the same language";
        view.supportedBaseModels = SpeechVoiceService.SUPPORTED_BASE_MODELS;
        view.defaultBaseModel = SpeechVoiceService.DEFAULT_BASE_MODEL;
        view.maxTotalUploadBytes = SpeechVoiceService.MAX_TOTAL_UPLOAD_BYTES;
        view.sampleDurationSecondsMin = 5;
        view.sampleDurationSecondsMax = 90;
        view.consentAudioFormats = List.of("wav (16/24/44.1/48 kHz, 16/24/32-bit)", "mp3 (16/24/44.1/48 kHz, 128/192/256/320 kbps)");
        view.sampleAudioFormats = List.of("wav", "mp3");
        return view;
    }

    static String requireLocale(String locale) {
        if (!LOCALES.contains(locale)) {
            throw new BadRequestException("unsupported locale " + locale + ", supported: " + String.join(", ", SpeechVoiceService.SUPPORTED_LOCALES),
                    "UNSUPPORTED_LOCALE");
        }
        return locale;
    }

    static boolean regionSupported(String region) {
        return region != null && REGIONS.contains(region.trim().toLowerCase(Locale.ROOT));
    }

    static void validate(SpeechVoiceService.CreateCommand command) {
        if (command == null) throw new BadRequestException("request is required", "BAD_REQUEST");
        var name = command.displayName();
        if (!hasText(name) || name.trim().length() > MAX_NAME_LENGTH) {
            throw new BadRequestException("displayName is required (1-" + MAX_NAME_LENGTH + " characters)", "BAD_REQUEST");
        }
        if (!hasText(command.voiceTalentName()) || !hasText(command.companyName())) {
            throw new BadRequestException("voiceTalentName and companyName are required", "BAD_REQUEST");
        }
        if (command.description() != null && command.description().length() > MAX_DESCRIPTION_LENGTH) {
            throw new BadRequestException("description must be at most " + MAX_DESCRIPTION_LENGTH + " characters", "BAD_REQUEST");
        }
        requireLocale(hasText(command.locale()) ? command.locale().trim() : SpeechVoiceService.DEFAULT_LOCALE);
        if (hasText(command.baseModel()) && !BASE_MODELS.contains(command.baseModel().trim())) {
            throw new BadRequestException("unsupported baseModel " + command.baseModel() + ", supported: "
                    + String.join(", ", SpeechVoiceService.SUPPORTED_BASE_MODELS), "BAD_REQUEST");
        }
        validateAudio(command);
    }

    static long totalBytes(SpeechVoiceService.CreateCommand command) {
        long total = command.consent().data().length;
        for (var sample : command.samples()) total += sample.data().length;
        return total;
    }

    static void requireSameResource(PgSpeechVoiceRow row, SystemSettingsService settings) {
        var region = settings.azureSpeechRegion();
        var endpoint = normalizeEndpoint(settings.azureSpeechEndpoint());
        var regionChanged = region != null && row.azureRegion != null && !row.azureRegion.equalsIgnoreCase(region.trim());
        var endpointChanged = row.azureEndpoint != null && endpoint != null && !row.azureEndpoint.equalsIgnoreCase(endpoint);
        if (regionChanged || endpointChanged) {
            throw new BadRequestException("voice profile was created in region " + row.azureRegion + ", but server is now configured for "
                    + region, "VOICE_PROFILE_REGION_MISMATCH");
        }
    }

    static String personalVoiceId(PgSpeechVoiceRow row) {
        return hasText(row.azurePersonalVoiceId) ? row.azurePersonalVoiceId : "vp-" + row.id.substring("vp_".length());
    }

    static String normalizeEndpoint(String endpoint) {
        if (!hasText(endpoint)) return null;
        var trimmed = endpoint.trim();
        while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        return trimmed;
    }

    static String errorCode(RuntimeException error) {
        return error instanceof ErrorCode code ? code.errorCode() : "INTERNAL_ERROR";
    }

    static String message(String message, String fallback) {
        var text = hasText(message) ? message : fallback;
        return text.length() > MAX_MESSAGE_LENGTH ? text.substring(0, MAX_MESSAGE_LENGTH) : text;
    }

    static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static void validateAudio(SpeechVoiceService.CreateCommand command) {
        if (command.consent() == null || command.consent().data() == null || command.consent().data().length == 0) {
            throw new BadRequestException("consent audio is required", "INVALID_VOICE_AUDIO");
        }
        if (command.samples() == null || command.samples().isEmpty() || command.samples().size() > SpeechVoiceService.MAX_SAMPLES) {
            throw new BadRequestException("between 1 and " + SpeechVoiceService.MAX_SAMPLES + " voice samples are required", "INVALID_VOICE_AUDIO");
        }
        for (var sample : command.samples()) {
            if (sample == null || sample.data() == null || sample.data().length == 0) {
                throw new BadRequestException("voice sample is empty", "INVALID_VOICE_AUDIO");
            }
        }
        if (totalBytes(command) > SpeechVoiceService.MAX_TOTAL_UPLOAD_BYTES) {
            throw new BadRequestException("audio is too large: " + totalBytes(command) + " bytes (max " + SpeechVoiceService.MAX_TOTAL_UPLOAD_BYTES
                    + "); downsample with ffmpeg -i input.wav -ac 1 -ar 16000 -c:a pcm_s16le sample_16k.wav", "AUDIO_TOO_LARGE");
        }
    }

    private SpeechVoiceRules() {
    }
}
