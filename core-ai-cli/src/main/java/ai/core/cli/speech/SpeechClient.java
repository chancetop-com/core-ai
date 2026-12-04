package ai.core.cli.speech;

import ai.core.api.server.speech.ListSpeechModelsResponse;
import ai.core.api.server.speech.ListSpeechSynthesisModelsResponse;
import ai.core.api.server.speech.ListSpeechVoicesResponse;
import ai.core.api.server.speech.SpeechTranscriptionView;
import ai.core.api.server.speech.SpeechVoiceConsentTextView;
import ai.core.api.server.speech.SpeechVoiceDeleteView;
import ai.core.api.server.speech.SpeechVoiceView;
import ai.core.cli.http.RemoteApiClient;
import ai.core.tool.tools.TranscribeAudioTool;
import ai.core.utils.JsonUtil;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Typed client over {@code /api/speech/models}, {@code /api/speech/transcriptions},
 * {@code /api/speech/synthesis} and {@code /api/speech/voices}. The {@code speech} command and the
 * {@code transcribe_audio} builtin tool both use it, so the CLI and the desktop engine reach the
 * server through exactly the same path.
 *
 * @author stephen
 */
public class SpeechClient implements TranscribeAudioTool.AudioTranscriptionService {
    private static final Duration TRANSCRIBE_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration MODEL_TIMEOUT = Duration.ofSeconds(8);
    private static final Duration VOICE_TIMEOUT = Duration.ofSeconds(60);
    private static final String CLIENT_HEADER = "X-Core-AI-Client";
    private static final String VOICES_PATH = "/api/speech/voices";
    private static final long MAX_AUDIO_BYTES = 9L * 1024 * 1024;
    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
            Map.entry("wav", "audio/wav"), Map.entry("wave", "audio/wav"),
            Map.entry("mp3", "audio/mpeg"), Map.entry("mpeg", "audio/mpeg"),
            Map.entry("m4a", "audio/mp4"), Map.entry("mp4", "audio/mp4"),
            Map.entry("ogg", "audio/ogg"), Map.entry("opus", "audio/ogg"),
            Map.entry("webm", "audio/webm"), Map.entry("flac", "audio/flac"),
            Map.entry("aac", "audio/aac"));

    public static String contentType(Path audio) {
        var name = fileName(audio).toLowerCase(Locale.ROOT);
        var dot = name.lastIndexOf('.');
        var extension = dot >= 0 ? name.substring(dot + 1) : "";
        return CONTENT_TYPES.getOrDefault(extension, "application/octet-stream");
    }

    private static String fileName(Path audio) {
        var path = audio.getFileName();
        return path == null ? "" : path.toString();
    }

    private final RemoteApiClient client;
    private final RemoteApiClient modelClient;
    private final RemoteApiClient voiceClient;

    public SpeechClient(String serverUrl, String apiKey, boolean insecure) {
        var headers = Map.of(CLIENT_HEADER, "cli");
        this.client = new RemoteApiClient(serverUrl, apiKey, TRANSCRIBE_TIMEOUT, headers, insecure);
        // catalog reads happen on the engine dispatch thread during connect: never let a dead server hold it
        this.modelClient = new RemoteApiClient(serverUrl, apiKey, MODEL_TIMEOUT, headers, insecure);
        // voice reads refresh upstream state and deletes cascade to the provider, so they get a longer budget
        this.voiceClient = new RemoteApiClient(serverUrl, apiKey, VOICE_TIMEOUT, headers, insecure);
    }

    public ListSpeechModelsResponse models() {
        return JsonUtil.fromJson(ListSpeechModelsResponse.class,
                modelClient.getRequired("/api/speech/models"));
    }

    public ListSpeechSynthesisModelsResponse synthesisModels() {
        return JsonUtil.fromJson(ListSpeechSynthesisModelsResponse.class,
                modelClient.getRequired("/api/speech/synthesis/models"));
    }

    public SpeechAudio synthesize(String text, String model, String voice, String language, String format, Double speed) {
        return synthesize(new SynthesisRequest(text, model, voice, null, language, format, speed));
    }

    public SpeechAudio synthesize(SynthesisRequest request) {
        var body = new LinkedHashMap<String, Object>();
        body.put("text", request.text());
        putObject(body, "model", request.model());
        putObject(body, "voice", request.voice());
        putObject(body, "voiceProfileId", request.voiceProfileId());
        putObject(body, "language", request.language());
        putObject(body, "format", request.format());
        if (request.speed() != null) body.put("speed", request.speed());
        var response = client.postBytes("/api/speech/synthesis", body);
        return new SpeechAudio(response.body(), response.headers().get("content-type"),
                response.headers().get("x-speech-model"), response.headers().get("x-speech-provider"),
                response.headers().get("x-speech-voice"), response.headers().get("x-speech-voice-profile-id"));
    }

    public SpeechVoiceConsentTextView consentText(String locale, String talentName, String company) {
        var query = new LinkedHashMap<String, String>();
        put(query, "locale", locale);
        put(query, "talentName", talentName);
        put(query, "companyName", company);
        return JsonUtil.fromJson(SpeechVoiceConsentTextView.class,
                voiceClient.getRequired(VOICES_PATH + "/consent-template" + queryString(query)));
    }

    public SpeechVoiceView createVoice(VoiceUpload upload) {
        var fields = new LinkedHashMap<String, String>();
        put(fields, "displayName", upload.displayName());
        put(fields, "voiceTalentName", upload.talentName());
        put(fields, "companyName", upload.company());
        put(fields, "locale", upload.locale());
        put(fields, "baseModel", upload.baseModel());
        put(fields, "description", upload.description());
        var files = new LinkedHashMap<String, RemoteApiClient.MultipartFile>();
        files.put("consent", multipartFile(upload.consent()));
        List<Path> samples = upload.samples();
        for (int i = 0; i < samples.size(); i++) {
            files.put("sample_" + i, multipartFile(samples.get(i)));
        }
        return JsonUtil.fromJson(SpeechVoiceView.class, client.postMultipartRequired(VOICES_PATH, fields, files));
    }

    public ListSpeechVoicesResponse listVoices(String status, boolean all) {
        var query = new LinkedHashMap<String, String>();
        put(query, "status", status);
        if (all) query.put("all", "true");
        return JsonUtil.fromJson(ListSpeechVoicesResponse.class, voiceClient.getRequired(VOICES_PATH + queryString(query)));
    }

    public SpeechVoiceView getVoice(String id) {
        return JsonUtil.fromJson(SpeechVoiceView.class, voiceClient.getRequired(voicePath(id)));
    }

    public SpeechVoiceDeleteView deleteVoice(String id) {
        return JsonUtil.fromJson(SpeechVoiceDeleteView.class, voiceClient.deleteRequired(voicePath(id)));
    }

    private RemoteApiClient.MultipartFile multipartFile(Path audio) {
        var fileName = fileName(audio);
        return new RemoteApiClient.MultipartFile(audio, fileName.isEmpty() ? "audio" : fileName, contentType(audio));
    }

    private String voicePath(String id) {
        return VOICES_PATH + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String queryString(Map<String, String> query) {
        if (query.isEmpty()) return "";
        var parts = new ArrayList<String>();
        query.forEach((key, value) -> parts.add(key + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)));
        return "?" + String.join("&", parts);
    }

    private void putObject(Map<String, Object> fields, String key, String value) {
        if (value != null && !value.isBlank()) fields.put(key, value.trim());
    }

    @Override
    public SpeechTranscriptionView transcribe(Path audio, String language, String model, String prompt) {
        checkSize(audio);
        var fields = new LinkedHashMap<String, String>();
        put(fields, "model", model);
        put(fields, "language", language);
        put(fields, "prompt", prompt);
        var file = multipartFile(audio);
        var body = client.postMultipartRequired("/api/speech/transcriptions", fields, Map.of("audio", file));
        return JsonUtil.fromJson(SpeechTranscriptionView.class, body);
    }

    private void put(Map<String, String> fields, String key, String value) {
        if (value != null && !value.isBlank()) fields.put(key, value.trim());
    }

    /** Server requests are capped at 10 MB including multipart overhead; fail locally with a clearer message. */
    private void checkSize(Path audio) {
        try {
            if (Files.size(audio) > MAX_AUDIO_BYTES) {
                throw new IllegalArgumentException("audio file is too large (max 9 MB): " + audio);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot read audio file: " + audio, e);
        }
    }

    public record SpeechAudio(byte[] audio, String contentType, String model, String provider, String voice, String voiceProfileId) {
        public SpeechAudio(byte[] audio, String contentType, String model, String provider, String voice) {
            this(audio, contentType, model, provider, voice, null);
        }
    }

    /** A synthesis request; at most one of {@code voice} and {@code voiceProfileId} is set by the CLI. */
    public record SynthesisRequest(String text, String model, String voice, String voiceProfileId, String language,
                                   String format, Double speed) {
    }

    /** One clone request: the consent recording, the voice samples (sent as {@code sample_0..sample_n}) and the form fields. */
    public record VoiceUpload(String displayName, String talentName, String company, String locale, String baseModel,
                              String description, Path consent, List<Path> samples) {
    }
}
