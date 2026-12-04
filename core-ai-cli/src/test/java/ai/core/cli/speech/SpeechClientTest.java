package ai.core.cli.speech;

import ai.core.api.server.speech.SpeechVoiceStatusView;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class SpeechClientTest {
    private static final String VOICE_JSON = """
            {"id":"vp_1","displayName":"demo","status":"%s","baseModel":"MAI-Voice-2","locale":"zh-CN"}
            """;

    private HttpServer server;
    private final AtomicReference<String> transcriptionBody = new AtomicReference<>();
    private final AtomicReference<String> synthesisBody = new AtomicReference<>();
    private final AtomicReference<String> voiceUploadBody = new AtomicReference<>();
    private final AtomicReference<String> voiceQuery = new AtomicReference<>();
    private final List<String> voiceRequests = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/speech/models", exchange -> respond(exchange, """
                {"models":[{"modelId":"whisper-1","displayName":"Whisper","providerName":"azure-openai"}],
                 "defaultModel":"whisper-1","azureConfigured":false}
                """));
        server.createContext("/api/speech/transcriptions", exchange -> {
            transcriptionBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, """
                    {"text":"hello","language":"en","durationSeconds":1.2,"model":"whisper-1",
                     "provider":"azure-openai","segments":[{"text":"hello","start":0.0,"end":1.2}]}
                    """);
        });
        server.createContext("/api/speech/synthesis", exchange -> {
            synthesisBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.getResponseHeaders().set("Content-Type", "audio/mpeg");
            exchange.getResponseHeaders().set("x-speech-voice", "my voice");
            exchange.getResponseHeaders().set("x-speech-voice-profile-id", "vp_1");
            exchange.sendResponseHeaders(200, 3);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(new byte[]{1, 2, 3});
            }
        });
        server.createContext("/api/speech/voices", this::voices);
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void listsModels() {
        var response = client().models();

        assertEquals("whisper-1", response.defaultModel);
        assertEquals(1, response.models.size());
        assertEquals("Whisper", response.models.getFirst().displayName);
    }

    @Test
    void uploadsAudioWithFormOptions() throws Exception {
        Path audio = Files.createTempFile("speech-client-", ".wav");
        Files.write(audio, new byte[]{1, 2, 3});

        var result = client().transcribe(audio, "zh-CN", "whisper-1", null);

        assertEquals("hello", result.text);
        assertEquals("en", result.language);
        assertEquals(1.2, result.durationSeconds);
        assertEquals(1, result.segments.size());
        var body = transcriptionBody.get();
        assertTrue(body.contains("name=\"model\""));
        assertTrue(body.contains("\r\nwhisper-1\r\n"));
        assertTrue(body.contains("name=\"language\""));
        assertTrue(body.contains("\r\nzh-CN\r\n"));
        assertTrue(body.contains("name=\"audio\"; filename=\"" + audio.getFileName() + "\""));
        assertTrue(body.contains("Content-Type: audio/wav"));
    }

    @Test
    void resolvesContentTypeFromExtension() {
        assertEquals("audio/wav", SpeechClient.contentType(Path.of("a.wav")));
        assertEquals("audio/mpeg", SpeechClient.contentType(Path.of("a.mp3")));
        assertEquals("audio/webm", SpeechClient.contentType(Path.of("a.webm")));
        assertEquals("application/octet-stream", SpeechClient.contentType(Path.of("a.bin")));
    }

    @Test
    void createVoiceSendsFormFieldsConsentAndNumberedSamples() throws Exception {
        var consent = Files.createTempFile("consent-", ".wav");
        var first = Files.createTempFile("sample-a-", ".wav");
        var second = Files.createTempFile("sample-b-", ".mp3");
        Files.write(consent, new byte[]{1});
        Files.write(first, new byte[]{2});
        Files.write(second, new byte[]{3});

        var view = client().createVoice(new SpeechClient.VoiceUpload("demo", "Zhang San", "Acme", "zh-CN", "MAI-Voice-2", null,
                consent, List.of(first, second)));

        assertEquals("vp_1", view.id);
        assertEquals(SpeechVoiceStatusView.CREATING_CONSENT, view.status);
        assertEquals(List.of("POST /api/speech/voices"), voiceRequests);
        var body = voiceUploadBody.get();
        assertTrue(body.contains("name=\"consent\"; filename=\"" + consent.getFileName() + "\""));
        assertTrue(body.contains("name=\"sample_0\"; filename=\"" + first.getFileName() + "\""));
        assertTrue(body.contains("name=\"sample_1\"; filename=\"" + second.getFileName() + "\""));
        assertTrue(body.contains("name=\"displayName\"\r\n\r\ndemo\r\n"));
        assertTrue(body.contains("name=\"voiceTalentName\"\r\n\r\nZhang San\r\n"));
        assertTrue(body.contains("name=\"companyName\"\r\n\r\nAcme\r\n"));
        assertTrue(body.contains("name=\"locale\"\r\n\r\nzh-CN\r\n"));
        assertTrue(body.contains("name=\"baseModel\"\r\n\r\nMAI-Voice-2\r\n"));
        assertFalse(body.contains("name=\"description\""));
        assertFalse(body.contains("name=\"sample_2\""));
    }

    @Test
    void synthesizeSendsVoiceProfileIdAndReadsTheEchoHeader() {
        var audio = client().synthesize(new SpeechClient.SynthesisRequest("hello", null, null, "vp_1", "zh-CN", null, null));

        assertTrue(synthesisBody.get().contains("\"voiceProfileId\":\"vp_1\""));
        assertEquals("vp_1", audio.voiceProfileId());
        assertEquals("my voice", audio.voice());
    }

    @Test
    void legacySynthesizeOverloadKeepsTheRequestShape() {
        var audio = client().synthesize("hello", "azure-speech", "alloy", "en", "mp3", 1.0);

        assertFalse(synthesisBody.get().contains("voiceProfileId"));
        assertTrue(synthesisBody.get().contains("\"voice\":\"alloy\""));
        assertEquals("vp_1", audio.voiceProfileId());
        assertNull(new SpeechClient.SpeechAudio(new byte[0], "audio/mpeg", "m", "p", "v").voiceProfileId());
    }

    @Test
    void voiceReadsAndDeletesUseTheVoicePathAndQuery() {
        var client = client();

        var view = client.getVoice("vp_1");
        var list = client.listVoices("READY", true);
        var deleted = client.deleteVoice("vp_1");
        var consent = client.consentText("zh-CN", "张三", null);

        assertEquals(SpeechVoiceStatusView.READY, view.status);
        assertEquals(1, list.voices.size());
        assertEquals("status=READY&all=true", voiceQuery.get());
        assertEquals(SpeechVoiceStatusView.DELETING, deleted.status);
        assertEquals("zh-CN", consent.locale);
        assertEquals(List.of("GET /api/speech/voices/vp_1", "GET /api/speech/voices", "DELETE /api/speech/voices/vp_1",
                "GET /api/speech/voices/consent-template"), voiceRequests);
    }

    private void voices(HttpExchange exchange) throws IOException {
        var path = exchange.getRequestURI().getPath();
        var method = exchange.getRequestMethod();
        voiceRequests.add(method + " " + path);
        if ("POST".equals(method)) {
            voiceUploadBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
            respond(exchange, 202, VOICE_JSON.formatted("CREATING_CONSENT"));
        } else if ("DELETE".equals(method)) {
            respond(exchange, 202, "{\"id\":\"vp_1\",\"status\":\"DELETING\"}");
        } else if (path.endsWith("/consent-template")) {
            respond(exchange, "{\"locale\":\"zh-CN\",\"template\":\"t\"}");
        } else if ("/api/speech/voices".equals(path)) {
            voiceQuery.set(exchange.getRequestURI().getRawQuery());
            respond(exchange, "{\"voices\":[" + VOICE_JSON.formatted("READY") + "]}");
        } else {
            respond(exchange, VOICE_JSON.formatted("READY"));
        }
    }

    private SpeechClient client() {
        return new SpeechClient(baseUrl(), "test-key", false);
    }

    private String baseUrl() {
        return "http://" + InetAddress.getLoopbackAddress().getHostName() + ":" + server.getAddress().getPort();
    }

    private void respond(HttpExchange exchange, String json) throws IOException {
        respond(exchange, 200, json);
    }

    private void respond(HttpExchange exchange, int status, String json) throws IOException {
        var bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
