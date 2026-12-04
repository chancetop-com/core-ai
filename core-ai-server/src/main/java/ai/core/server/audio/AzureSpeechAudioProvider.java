package ai.core.server.audio;

import ai.core.media.audio.AsrPhrase;
import ai.core.media.audio.AsrResult;
import ai.core.media.audio.AsrSpec;
import ai.core.media.audio.AudioProvider;
import ai.core.media.audio.TtsResult;
import ai.core.media.audio.TtsSpec;
import ai.core.media.audio.WordTimestamp;
import ai.core.server.settings.SystemSettingsService;
import ai.core.utils.JsonUtil;
import core.framework.http.ContentType;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Azure Speech over REST, reusing the existing SystemSettings credentials (design §5). REST TTS has
 * no word-boundary events (SDK/websocket only) — TtsResult.words is empty; the pipeline transcribes
 * synthesized narration through the same ASR path used for clip dialogue, so subtitles get one
 * consistent timestamp source. ASR uses the fast transcription API (word-level offsets).
 *
 * @author stephen
 */
public class AzureSpeechAudioProvider implements AudioProvider {
    private static final String TTS_OUTPUT_FORMAT = "audio-48khz-96kbitrate-mono-mp3";
    private static final String DEFAULT_PERSONAL_BASE_MODEL = "MAI-Voice-2";
    private static final Pattern LOCALE = Pattern.compile("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*");
    private static final Pattern VOICE_NAME = Pattern.compile("[A-Za-z0-9._:-]{1,100}");
    private static final Pattern SPEAKER_PROFILE = Pattern.compile("[A-Za-z0-9-]{1,100}");
    private final HTTPClient httpClient = HTTPClient.builder()
        .connectTimeout(Duration.ofSeconds(10))
        .timeout(Duration.ofMinutes(3))
        .build();

    @Inject
    SystemSettingsService settingsService;

    @Override
    public TtsResult synthesize(TtsSpec spec) {
        var region = requireRegion();
        var request = new HTTPRequest(HTTPMethod.POST, "https://" + region + ".tts.speech.microsoft.com/cognitiveservices/v1");
        request.headers.put("Ocp-Apim-Subscription-Key", requireKey());
        request.headers.put("X-Microsoft-OutputFormat", TTS_OUTPUT_FORMAT);
        request.body(ssml(spec).getBytes(StandardCharsets.UTF_8), ContentType.parse("application/ssml+xml"));
        var response = httpClient.execute(request);
        if (response.statusCode < 200 || response.statusCode >= 300) {
            if (hasVoiceProfile(spec)) throw voiceProfileError(response.statusCode);
            throw new BadRequestException("azure tts failed: HTTP " + response.statusCode + " " + new String(response.body, StandardCharsets.UTF_8));
        }
        return new TtsResult(response.body, "audio/mpeg", List.of());
    }

    @Override
    public AsrResult transcribe(AsrSpec spec) {
        var region = requireRegion();
        var boundary = "----asr" + System.nanoTime();
        var request = new HTTPRequest(HTTPMethod.POST,
            "https://" + region + ".api.cognitive.microsoft.com/speechtotext/transcriptions:transcribe?api-version=2024-11-15");
        request.headers.put("Ocp-Apim-Subscription-Key", requireKey());
        request.body(multipart(boundary, spec), ContentType.parse("multipart/form-data; boundary=" + boundary));
        var response = httpClient.execute(request);
        var body = new String(response.body, StandardCharsets.UTF_8);
        if (response.statusCode < 200 || response.statusCode >= 300)
            throw new BadRequestException("azure fast transcription failed: HTTP " + response.statusCode + " " + body);
        return parseTranscription(body);
    }

    /** Builds SSML honoring voiceId/style/speed/pitch unless caller supplied full SSML already. */
    String ssml(TtsSpec spec) {
        if (spec.ssml() != null && !spec.ssml().isBlank()) return spec.ssml();
        if (hasVoiceProfile(spec)) return personalVoiceSsml(spec);
        var locale = spec.locale() == null ? "zh-CN" : spec.locale();
        var voice = spec.voiceId() == null ? "zh-CN-XiaoxiaoNeural" : spec.voiceId();
        var builder = new StringBuilder(512);
        builder.append("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xmlns:mstts='https://www.w3.org/2001/mstts' xml:lang='")
            .append(locale).append("'><voice name='").append(voice).append("'>");
        var hasStyle = spec.style() != null && !spec.style().isBlank();
        if (hasStyle) builder.append("<mstts:express-as style='").append(spec.style()).append("'>");
        var hasProsody = spec.speed() != null || spec.pitch() != null;
        if (hasProsody) {
            builder.append("<prosody");
            if (spec.speed() != null) builder.append(" rate='").append(Math.round((spec.speed() - 1) * 100)).append("%'");
            if (spec.pitch() != null) builder.append(" pitch='").append(Math.round((spec.pitch() - 1) * 100)).append("%'");
            builder.append('>');
        }
        builder.append(escapeXml(spec.text()));
        if (hasProsody) builder.append("</prosody>");
        if (hasStyle) builder.append("</mstts:express-as>");
        builder.append("</voice></speak>");
        return builder.toString();
    }

    /**
     * Personal Voice SSML: the voice is the base model and the cloned speaker is selected by the
     * ttsembedding element. Prosody wraps the embedding rather than nesting inside it, since only the
     * plain embedding form is documented. Identifiers are charset-checked before being embedded.
     */
    private String personalVoiceSsml(TtsSpec spec) {
        var locale = spec.locale() == null || spec.locale().isBlank() ? "en-US" : spec.locale();
        var baseModel = spec.voiceId() == null || spec.voiceId().isBlank() ? DEFAULT_PERSONAL_BASE_MODEL : spec.voiceId();
        if (!LOCALE.matcher(locale).matches()) throw new BadRequestException("invalid locale: " + locale, "BAD_REQUEST");
        if (!VOICE_NAME.matcher(baseModel).matches()) throw new BadRequestException("invalid base model: " + baseModel, "BAD_REQUEST");
        if (!SPEAKER_PROFILE.matcher(spec.voiceProfileRef()).matches()) {
            throw new BadRequestException("invalid voice profile reference", "BAD_REQUEST");
        }
        var builder = new StringBuilder(512);
        builder.append("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xmlns:mstts='http://www.w3.org/2001/mstts' xml:lang='")
            .append(escapeXml(locale)).append("'><voice name='").append(escapeXml(baseModel)).append("'>");
        var hasProsody = spec.speed() != null || spec.pitch() != null;
        if (hasProsody) {
            builder.append("<prosody");
            if (spec.speed() != null) builder.append(" rate='").append(Math.round((spec.speed() - 1) * 100)).append("%'");
            if (spec.pitch() != null) builder.append(" pitch='").append(Math.round((spec.pitch() - 1) * 100)).append("%'");
            builder.append('>');
        }
        builder.append("<mstts:ttsembedding speakerProfileId='").append(escapeXml(spec.voiceProfileRef())).append("'>")
            .append(escapeXml(spec.text())).append("</mstts:ttsembedding>");
        if (hasProsody) builder.append("</prosody>");
        builder.append("</voice></speak>");
        return builder.toString();
    }

    private boolean hasVoiceProfile(TtsSpec spec) {
        return spec.voiceProfileRef() != null && !spec.voiceProfileRef().isBlank();
    }

    private RuntimeException voiceProfileError(int status) {
        if (status == 401) return VoiceCloningErrors.authFailed();
        if (status == 403) {
            return new ForbiddenException("Azure Speech resource is not approved for Personal Voice (Limited Access required, F0 tier"
                + " unsupported)", "AZURE_VOICE_CLONING_NOT_APPROVED");
        }
        if (status == 429) return VoiceCloningErrors.rateLimited("AZURE_SPEECH_RATE_LIMITED", "Azure Speech rate limit exceeded; retry later");
        if (status >= 500) return VoiceCloningErrors.upstream("Azure Speech upstream error (HTTP " + status + "), please retry later");
        return new BadRequestException("azure tts failed for the voice profile: HTTP " + status, "AZURE_SPEECH_BAD_REQUEST");
    }

    @SuppressWarnings("unchecked")
    AsrResult parseTranscription(String json) {
        var root = JsonUtil.toMap(json);
        var text = "";
        if (root.get("combinedPhrases") instanceof List<?> combined && !combined.isEmpty() && combined.getFirst() instanceof Map<?, ?> first) {
            text = String.valueOf(first.get("text"));
        }
        var words = new ArrayList<WordTimestamp>();
        var phrases = new ArrayList<AsrPhrase>();
        if (root.get("phrases") instanceof List<?> phraseList) {
            for (var phraseObj : phraseList) {
                if (!(phraseObj instanceof Map<?, ?> phrase)) continue;
                var offset = millis(phrase.get("offsetMilliseconds"));
                var duration = millis(phrase.get("durationMilliseconds"));
                phrases.add(new AsrPhrase(string(phrase.get("text")), speaker(phrase.get("speaker")), offset, offset + duration));
                if (!(phrase.get("words") instanceof List<?> phraseWords)) continue;
                for (var wordObj : phraseWords) {
                    if (!(wordObj instanceof Map<?, ?> word)) continue;
                    var wordOffset = millis(word.get("offsetMilliseconds"));
                    var wordDuration = millis(word.get("durationMilliseconds"));
                    words.add(new WordTimestamp(String.valueOf(word.get("text")), wordOffset, wordOffset + wordDuration));
                }
            }
        }
        return new AsrResult(text, words, phrases);
    }

    private String speaker(Object value) {
        return value instanceof Number number ? String.valueOf(number.intValue()) : null;
    }

    private String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private double millis(Object value) {
        return value instanceof Number number ? number.doubleValue() / 1000 : 0;
    }

    String definition(AsrSpec spec) {
        var locale = spec.locale() == null ? "zh-CN" : spec.locale();
        return "{\"locales\":[\"" + locale + "\"],\"diarization\":{\"enabled\":true,\"maxSpeakers\":"
                + spec.maxSpeakers() + "}}";
    }

    private byte[] multipart(String boundary, AsrSpec spec) {
        var definition = definition(spec);
        var head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"definition\"\r\n\r\n" + definition + "\r\n"
            + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"audio.bin\"\r\n"
            + "Content-Type: " + (spec.contentType() == null ? "application/octet-stream" : spec.contentType()) + "\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8);
        var tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        var body = new byte[head.length + spec.audio().length + tail.length];
        System.arraycopy(head, 0, body, 0, head.length);
        System.arraycopy(spec.audio(), 0, body, head.length, spec.audio().length);
        System.arraycopy(tail, 0, body, head.length + spec.audio().length, tail.length);
        return body;
    }

    private String requireKey() {
        var key = settingsService.azureSpeechKey();
        if (key == null || key.isBlank()) throw new BadRequestException("Azure Speech key is not configured in system settings");
        return key;
    }

    private String requireRegion() {
        var region = settingsService.azureSpeechRegion();
        if (region == null || region.isBlank()) throw new BadRequestException("Azure Speech region is not configured in system settings");
        return region;
    }

    private String escapeXml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&apos;").replace("\"", "&quot;");
    }
}
