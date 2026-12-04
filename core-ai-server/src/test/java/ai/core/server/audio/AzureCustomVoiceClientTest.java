package ai.core.server.audio;

import ai.core.server.audio.AzureCustomVoiceClient.ConsentRequest;
import ai.core.server.audio.AzureCustomVoiceClient.OperationStatus;
import ai.core.server.audio.AzureCustomVoiceClient.PersonalVoiceRequest;
import ai.core.server.audio.AzureCustomVoiceClient.VoiceAudio;
import ai.core.server.settings.SystemSettingsService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.service.RemoteServiceException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class AzureCustomVoiceClientTest {
    private final List<Recorded> requests = Collections.synchronizedList(new ArrayList<>());
    private final SystemSettingsService settings = mock(SystemSettingsService.class);
    private HttpServer server;
    private Function<Recorded, Stub> responder = request -> new Stub(200, "{}", Map.of());
    private AzureCustomVoiceClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(6));
        server.createContext("/", this::handle);
        server.start();
        when(settings.azureSpeechKey()).thenReturn("secret-key");
        when(settings.azureSpeechRegion()).thenReturn("eastus2");
        when(settings.azureSpeechEndpoint()).thenReturn(endpoint());
        client = new AzureCustomVoiceClient();
        client.settingsService = settings;
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void missingEndpointFailsWithoutFallingBackToTheRegionHost() {
        when(settings.azureSpeechEndpoint()).thenReturn(null);

        var error = assertThrows(BadRequestException.class, () -> client.getConsent("vp-abc-consent"));

        assertEquals("VOICE_CLONING_ENDPOINT_REQUIRED", error.errorCode());
        assertTrue(requests.isEmpty());
    }

    @Test
    void blankEndpointFailsTheSameWay() {
        when(settings.azureSpeechEndpoint()).thenReturn("   ");

        var error = assertThrows(BadRequestException.class, () -> client.ensureProject("core-ai-personal-voice", null));

        assertEquals("VOICE_CLONING_ENDPOINT_REQUIRED", error.errorCode());
    }

    @Test
    void putsTheProjectOnceAndCachesIt() {
        when(settings.azureSpeechEndpoint()).thenReturn(endpoint() + "/");
        responder = request -> new Stub(201, "{\"id\":\"core-ai-personal-voice\"}", Map.of());

        client.ensureProject("core-ai-personal-voice", "core-ai personal voices");
        client.ensureProject("core-ai-personal-voice", "core-ai personal voices");

        assertEquals(1, requests.size());
        var put = requests.getFirst();
        assertEquals("PUT", put.method());
        assertEquals("/customvoice/projects/core-ai-personal-voice?api-version=2026-01-01", put.uri());
        assertEquals("secret-key", put.headers().get("Ocp-apim-subscription-key"));
        assertTrue(put.text().contains("\"kind\":\"PersonalVoice\""), put.text());
    }

    @Test
    void anExistingProjectConflictCountsAsPresent() {
        responder = request -> new Stub(409, "{}", Map.of());

        client.ensureProject("core-ai-personal-voice", null);
        client.ensureProject("core-ai-personal-voice", null);

        assertEquals(1, requests.size());
    }

    @Test
    void createsAConsentWithAMultipartBody() {
        responder = request -> new Stub(202, "{\"id\":\"vp-abc-consent\",\"status\":\"NotStarted\"}", Map.of());

        var result = client.createConsent(new ConsentRequest("core-ai-personal-voice", "vp-abc-consent", "Stephen", "ChanceTop",
                "zh-CN", "demo", new VoiceAudio("consent.wav", "audio/wav", "RIFF-consent".getBytes(StandardCharsets.UTF_8))));

        assertEquals(OperationStatus.NOT_STARTED, result.status());
        var post = requests.getFirst();
        assertEquals("POST", post.method());
        assertEquals("/customvoice/consents/vp-abc-consent?api-version=2026-01-01", post.uri());
        assertTrue(post.headers().get("Content-type").startsWith("multipart/form-data; boundary="), post.headers().toString());
        var body = post.text();
        assertTrue(body.contains("name=\"projectId\"\r\n\r\ncore-ai-personal-voice\r\n"), body);
        assertTrue(body.contains("name=\"voiceTalentName\"\r\n\r\nStephen\r\n"), body);
        assertTrue(body.contains("name=\"companyName\"\r\n\r\nChanceTop\r\n"), body);
        assertTrue(body.contains("name=\"locale\"\r\n\r\nzh-CN\r\n"), body);
        assertTrue(body.contains("name=\"description\"\r\n\r\ndemo\r\n"), body);
        assertTrue(body.contains("name=\"audiodata\"; filename=\"consent.wav\"\r\nContent-Type: audio/wav\r\n\r\nRIFF-consent\r\n"), body);
    }

    @Test
    void parsesEveryConsentStatus() {
        var expected = Map.of("NotStarted", OperationStatus.NOT_STARTED, "Running", OperationStatus.RUNNING,
                "Succeeded", OperationStatus.SUCCEEDED, "Failed", OperationStatus.FAILED);
        for (var entry : expected.entrySet()) {
            responder = request -> new Stub(200, "{\"status\":\"" + entry.getKey() + "\"}", Map.of());
            assertEquals(entry.getValue(), client.getConsent("vp-abc-consent").status(), entry.getKey());
        }
        assertEquals("GET", requests.getFirst().method());
        assertEquals("/customvoice/consents/vp-abc-consent?api-version=2026-01-01", requests.getFirst().uri());
    }

    @Test
    void parsesTheFailureReasonOfAFailedConsent() {
        responder = request -> new Stub(200, "{\"status\":\"Failed\",\"properties\":{\"error\":{\"code\":\"ConsentMismatch\","
                + "\"message\":\"statement differs\"}}}", Map.of());

        var result = client.getConsent("vp-abc-consent");

        assertEquals(OperationStatus.FAILED, result.status());
        assertEquals("ConsentMismatch", result.errorCode());
        assertEquals("statement differs", result.errorMessage());
    }

    @Test
    void anExistingConsentConflictFallsBackToReadingIt() {
        responder = request -> "POST".equals(request.method()) ? new Stub(409, "{}", Map.of())
                : new Stub(200, "{\"status\":\"Succeeded\"}", Map.of());

        var result = client.createConsent(new ConsentRequest("p", "vp-abc-consent", "S", "C", "zh-CN", null,
                new VoiceAudio("c.mp3", "audio/mpeg", new byte[]{1})));

        assertEquals(OperationStatus.SUCCEEDED, result.status());
        assertEquals(List.of("POST", "GET"), requests.stream().map(Recorded::method).toList());
    }

    @Test
    void createsAPersonalVoiceWithOneAudiodataPartPerSampleAndReturnsTheSpeakerProfile() {
        responder = request -> new Stub(201, "{\"id\":\"vp-abc\",\"status\":\"NotStarted\",\"speakerProfileId\":\"spk-1\"}", Map.of());

        var result = client.createPersonalVoice(new PersonalVoiceRequest("core-ai-personal-voice", "vp-abc-consent", "vp-abc",
                List.of(new VoiceAudio("s0.wav", "audio/wav", new byte[]{1, 2}), new VoiceAudio("s1.mp3", "audio/mpeg", new byte[]{3}))));

        assertEquals(OperationStatus.NOT_STARTED, result.status());
        assertEquals("spk-1", result.speakerProfileId());
        var post = requests.getFirst();
        assertEquals("/customvoice/personalvoices/vp-abc?api-version=2026-01-01", post.uri());
        var body = post.text();
        assertTrue(body.contains("name=\"consentId\"\r\n\r\nvp-abc-consent\r\n"), body);
        assertEquals(2, body.split("name=\"audiodata\"", -1).length - 1);
        assertTrue(body.contains("filename=\"s0.wav\""));
        assertTrue(body.contains("filename=\"s1.mp3\""));
    }

    @Test
    void parsesAFailedPersonalVoice() {
        responder = request -> new Stub(200, "{\"status\":\"Failed\",\"error\":{\"code\":\"SpeakerVerificationFailed\",\"message\":\"differs\"}}",
                Map.of());

        var result = client.getPersonalVoice("vp-abc");

        assertEquals(OperationStatus.FAILED, result.status());
        assertEquals("SpeakerVerificationFailed", result.errorCode());
        assertNull(result.speakerProfileId());
    }

    @Test
    void deleteTreatsNotFoundAsDoneAndConflictAsStillProcessing() {
        respondWith(request -> new Stub(404, "{}", Map.of()));
        client.deletePersonalVoice("vp-abc");
        client.deleteConsent("vp-abc-consent");
        respondWith(request -> new Stub(204, "", Map.of()));
        client.deletePersonalVoice("vp-abc");
        respondWith(request -> new Stub(409, "{\"error\":\"processing\"}", Map.of()));
        var conflict = assertThrows(ConflictException.class, () -> client.deleteConsent("vp-abc-consent"));

        assertEquals("AZURE_RESOURCE_CONFLICT", conflict.errorCode());
        assertEquals(List.of("DELETE", "DELETE", "DELETE", "DELETE"), requests.stream().map(Recorded::method).toList());
        assertEquals("/customvoice/personalvoices/vp-abc?api-version=2026-01-01", requests.getFirst().uri());
        assertEquals("/customvoice/consents/vp-abc-consent?api-version=2026-01-01", requests.get(1).uri());
    }

    @Test
    void mapsAuthorizationFailures() {
        respondWith(request -> new Stub(401, "{}", Map.of()));
        var unauthorized = assertThrows(RemoteServiceException.class, () -> client.getConsent("vp-abc-consent"));
        assertEquals(502, unauthorized.status.code);
        assertEquals("AZURE_SPEECH_AUTH_FAILED", unauthorized.errorCode());

        respondWith(request -> new Stub(403, "{\"error\":\"LimitedAccess\"}", Map.of()));
        var forbidden = assertThrows(ForbiddenException.class, () -> client.getConsent("vp-abc-consent"));
        assertEquals("AZURE_VOICE_CLONING_NOT_APPROVED", forbidden.errorCode());
    }

    @Test
    void mapsRateLimitingAndUpstreamFailures() {
        respondWith(request -> new Stub(429, "{}", Map.of("Retry-After", "7")));
        var limited = assertThrows(RemoteServiceException.class, () -> client.getConsent("vp-abc-consent"));
        assertEquals(429, limited.status.code);
        assertEquals("AZURE_SPEECH_RATE_LIMITED", limited.errorCode());
        assertTrue(limited.getMessage().contains("7"), limited.getMessage());

        respondWith(request -> new Stub(503, "{}", Map.of()));
        var unavailable = assertThrows(RemoteServiceException.class, () -> client.getPersonalVoice("vp-abc"));
        assertEquals(502, unavailable.status.code);
        assertEquals("AZURE_SPEECH_UPSTREAM_ERROR", unavailable.errorCode());
    }

    @Test
    void rejectedAudioUploadsBecomeInvalidVoiceAudio() {
        responder = request -> new Stub(400, "{\"error\":\"audio too short\"}", Map.of());

        var error = assertThrows(BadRequestException.class, () -> client.createPersonalVoice(new PersonalVoiceRequest("p", "c-consent", "vp-abc",
                List.of(new VoiceAudio("s.wav", "audio/wav", new byte[]{1})))));

        assertEquals("INVALID_VOICE_AUDIO", error.errorCode());
        assertTrue(error.getMessage().contains("audio too short"));
    }

    @Test
    void connectionFailuresBecomeUpstreamErrors() {
        server.stop(0);

        var error = assertThrows(RemoteServiceException.class, () -> client.getConsent("vp-abc-consent"));

        assertEquals(502, error.status.code);
        assertEquals("AZURE_SPEECH_UPSTREAM_ERROR", error.errorCode());
    }

    @Test
    void rejectsResourceIdsThatCouldEscapeThePath() {
        assertThrows(BadRequestException.class, () -> client.getConsent("../projects/x"));
        assertThrows(BadRequestException.class, () -> client.deleteConsent("a/b"));
        assertTrue(requests.isEmpty());
    }

    @Test
    void multipartSkipsBlankFieldsAndClosesTheBody() {
        var fields = new LinkedHashMap<String, String>();
        fields.put("projectId", "p");
        fields.put("description", " ");
        fields.put("missing", null);

        var body = new String(AzureCustomVoiceClient.multipart("B", fields,
                List.of(new AzureCustomVoiceClient.FilePart("audiodata", new VoiceAudio("a\"b.wav", null, new byte[]{65})))), StandardCharsets.UTF_8);

        assertEquals("--B\r\nContent-Disposition: form-data; name=\"projectId\"\r\n\r\np\r\n"
                + "--B\r\nContent-Disposition: form-data; name=\"audiodata\"; filename=\"ab.wav\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\nA\r\n--B--\r\n", body);
        assertFalse(body.contains("description"));
    }

    @Test
    void atMostTwoUploadsRunAtTheSameTime() throws Exception {
        var inFlight = new AtomicInteger();
        var peak = new AtomicInteger();
        responder = request -> {
            var now = inFlight.incrementAndGet();
            peak.accumulateAndGet(now, Math::max);
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            inFlight.decrementAndGet();
            return new Stub(202, "{\"status\":\"NotStarted\"}", Map.of());
        };
        var threads = new ArrayList<Thread>();
        for (int i = 0; i < 5; i++) {
            var id = "vp-upload" + i + "-consent";
            threads.add(new Thread(() -> client.createConsent(new ConsentRequest("p", id, "S", "C", "zh-CN", null,
                    new VoiceAudio("c.wav", "audio/wav", new byte[]{1})))));
        }
        threads.forEach(Thread::start);
        for (var thread : threads) thread.join(20_000);

        assertEquals(5, requests.size());
        assertEquals(2, peak.get());
    }

    private void respondWith(Function<Recorded, Stub> next) {
        responder = next;
    }

    private String endpoint() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        var headers = new LinkedHashMap<String, String>();
        exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, values.getFirst()));
        var recorded = new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().toString(), headers,
                exchange.getRequestBody().readAllBytes());
        requests.add(recorded);
        var stub = responder.apply(recorded);
        stub.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        var body = stub.body().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(stub.status(), body.length == 0 ? -1 : body.length);
        if (body.length > 0) exchange.getResponseBody().write(body);
        exchange.close();
    }

    private record Recorded(String method, String uri, Map<String, String> headers, byte[] body) {
        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    private record Stub(int status, String body, Map<String, String> headers) {
    }
}
