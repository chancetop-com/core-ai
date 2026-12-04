package ai.core.cli.speech;

import ai.core.cli.hub.HubCliError;
import ai.core.cli.speech.SpeechCommandRunner.FakeTime;
import ai.core.cli.speech.SpeechStubServer.Reply;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class SpeechVoiceCreateCommandTest {
    private static final String VOICES = "/api/speech/voices";
    private static final String VOICE = "/api/speech/voices/vp_1";
    private static final String FAILED_VIEW = """
            {"id":"vp_1","displayName":"demo","status":"FAILED","consentFailureCode":"ConsentTextMismatch",
             "failureCode":"CONSENT_VERIFICATION_FAILED","failureMessage":"re-record the consent in the sample language"}
            """;

    @TempDir
    Path dir;

    private SpeechStubServer server;
    private FakeTime time;
    private SpeechVoiceCreateCommand command;

    @BeforeEach
    void setUp() throws IOException {
        server = new SpeechStubServer();
        time = new FakeTime();
        command = new SpeechVoiceCreateCommand();
        command.waiter = time.waiter();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void uploadsConsentAndSamplesThenWaitsUntilReady() throws IOException {
        var statuses = List.of("CREATING_CONSENT", "CREATING_VOICE", "READY");
        var polls = new AtomicInteger();
        server.route(request -> request.method().equals("POST")
                ? Reply.json(202, view("CREATING_CONSENT"))
                : Reply.json(200, view(statuses.get(polls.getAndIncrement()))));

        var result = SpeechCommandRunner.run(server.baseUrl(), command, baseArgs("--sample", audio("s2.mp3").toString()));

        assertEquals(0, result.exit(), result.err());
        var upload = server.requests().getFirst();
        assertEquals("POST", upload.method());
        assertEquals(VOICES, upload.path());
        assertTrue(upload.body().contains("name=\"consent\"; filename=\"consent.wav\""));
        assertTrue(upload.body().contains("name=\"sample_0\"; filename=\"s1.wav\""));
        assertTrue(upload.body().contains("name=\"sample_1\"; filename=\"s2.mp3\""));
        assertTrue(upload.body().contains("Content-Type: audio/wav"));
        assertTrue(upload.body().contains("Content-Type: audio/mpeg"));
        assertFalse(upload.body().contains("name=\"sample\""));
        assertForm(upload.body(), "displayName", "demo");
        assertForm(upload.body(), "voiceTalentName", "Zhang San");
        assertForm(upload.body(), "companyName", "Acme");
        assertForm(upload.body(), "locale", "zh-CN");
        assertForm(upload.body(), "baseModel", "MAI-Voice-2");
        assertEquals(3, server.count("GET", VOICE));
        assertEquals(3, time.sleeps());
        assertEquals(6, time.elapsedSeconds());
        assertTrue(result.err().contains("voice profile created (id=vp_1, status=CREATING_CONSENT), waiting for Azure consent verification..."),
                result.err());
        assertTrue(result.err().contains("voice profile vp_1: CREATING_VOICE"), result.err());
        assertTrue(result.err().contains("voice profile vp_1: READY"), result.err());
        assertTrue(result.out().contains("READY"), result.out());
    }

    @Test
    void jsonModePrintsOnlyTheFinalViewAndNoProgress() throws IOException {
        var polls = new AtomicInteger();
        server.route(request -> request.method().equals("POST")
                ? Reply.json(202, view("CREATING_CONSENT"))
                : Reply.json(200, view(polls.getAndIncrement() == 0 ? "CREATING_VOICE" : "READY")));

        var result = SpeechCommandRunner.run(server.baseUrl(), command, baseArgs("--json"));

        assertEquals(0, result.exit(), result.err());
        assertEquals("", result.err());
        Map<?, ?> json = JsonUtil.fromJson(Map.class, result.out().trim());
        assertEquals("vp_1", json.get("id"));
        assertEquals("READY", json.get("status"));
        assertEquals("demo", json.get("displayName"));
        assertEquals(2, time.sleeps());
    }

    @Test
    void failedProfileExitsOneAndPrintsFailureAndConsentCodes() throws IOException {
        server.route(request -> request.method().equals("POST")
                ? Reply.json(202, view("CREATING_CONSENT"))
                : Reply.json(200, FAILED_VIEW));

        var result = SpeechCommandRunner.run(server.baseUrl(), command, baseArgs());

        assertEquals(1, result.exit());
        assertTrue(result.err().contains("consent failure code: ConsentTextMismatch"), result.err());
        assertTrue(result.err().contains("failure code: CONSENT_VERIFICATION_FAILED"), result.err());
        assertTrue(result.err().contains("re-record the consent"), result.err());
        assertTrue(result.out().contains("FAILED"), result.out());
        assertEquals(1, time.sleeps());
    }

    @Test
    void failedProfileStillPrintsTheViewJsonWithExitOne() throws IOException {
        server.route(request -> request.method().equals("POST")
                ? Reply.json(202, view("CREATING_CONSENT"))
                : Reply.json(200, FAILED_VIEW));

        var result = SpeechCommandRunner.run(server.baseUrl(), command, baseArgs("--json"));

        assertEquals(1, result.exit());
        Map<?, ?> json = JsonUtil.fromJson(Map.class, result.out().trim());
        assertEquals("FAILED", json.get("status"));
        assertEquals("ConsentTextMismatch", json.get("consentFailureCode"));
        assertEquals("CONSENT_VERIFICATION_FAILED", json.get("failureCode"));
    }

    @Test
    void timesOutAfterDefaultThreeHundredSecondsWithExitSix() throws IOException {
        server.route(request -> request.method().equals("POST")
                ? Reply.json(202, view("CREATING_CONSENT"))
                : Reply.json(200, view("CREATING_VOICE")));

        var commandLine = new CommandLine(command);
        commandLine.parseArgs("--name", "x");
        assertEquals(300, command.timeoutSeconds);
        var result = SpeechCommandRunner.run(server.baseUrl(), command, baseArgs());

        assertEquals(6, result.exit());
        assertTrue(result.err().contains("timed out waiting for voice profile vp_1; check later with 'core-ai-cli speech voice show vp_1'"),
                result.err());
        assertEquals(150, time.sleeps());
        assertEquals(300, time.elapsedSeconds());
        assertEquals(150, server.count("GET", VOICE));
    }

    @Test
    void timeoutHonorsTheOptionAndUsesTheJsonErrorEnvelope() throws IOException {
        server.route(request -> request.method().equals("POST")
                ? Reply.json(202, view("CREATING_CONSENT"))
                : Reply.json(200, view("CREATING_CONSENT")));

        var result = SpeechCommandRunner.run(server.baseUrl(), command, baseArgs("--timeout-seconds", "10", "--json"));

        assertEquals(6, result.exit());
        Map<?, ?> error = (Map<?, ?>) JsonUtil.fromJson(Map.class, result.out().trim()).get("error");
        assertEquals("timeout", error.get("code"));
        assertEquals(504, error.get("status"));
        assertTrue(String.valueOf(error.get("message")).contains("vp_1"));
        assertEquals(5, time.sleeps());
    }

    @Test
    void noWaitReturnsTheAcceptedViewWithoutPolling() throws IOException {
        server.route(request -> Reply.json(202, view("CREATING_CONSENT")));

        var result = SpeechCommandRunner.run(server.baseUrl(), command, baseArgs("--no-wait", "--json"));

        assertEquals(0, result.exit(), result.err());
        Map<?, ?> json = JsonUtil.fromJson(Map.class, result.out().trim());
        assertEquals("CREATING_CONSENT", json.get("status"));
        assertEquals(1, server.requests().size());
        assertEquals(0, time.sleeps());
    }

    @Test
    void rejectsPayloadOverNineMegabytesLocallyWithFfmpegHint() throws IOException {
        var big = sparse("big.wav", 9L * 1024 * 1024 + 1);

        var result = SpeechCommandRunner.run(server.baseUrl(), command,
                "--name", "demo", "--consent", audio("consent.wav").toString(), "--sample", big.toString(),
                "--talent-name", "Zhang San", "--company", "Acme");

        assertEquals(2, result.exit());
        assertTrue(result.err().contains("9 MB"), result.err());
        assertTrue(result.err().contains("ffmpeg -i input.wav -ac 1 -ar 16000 -c:a pcm_s16le sample_16k.wav"), result.err());
        assertTrue(result.err().contains("-b:a 64k"), result.err());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void acceptsExactlyNineMegabytesAndCountsConsentTowardsTheTotal() throws IOException {
        var consent = audio("consent.wav");
        var exactly = sparse("exact.wav", SpeechVoiceUploadCheck.MAX_TOTAL_BYTES - Files.size(consent));
        var over = sparse("over.wav", SpeechVoiceUploadCheck.MAX_TOTAL_BYTES - Files.size(consent) + 1);

        var checked = SpeechVoiceUploadCheck.verify(consent, List.of(exactly));

        assertEquals(SpeechVoiceUploadCheck.MAX_TOTAL_BYTES, checked.totalBytes());
        var error = assertThrows(HubCliError.class,
                () -> SpeechVoiceUploadCheck.verify(consent, List.of(over)));
        assertEquals(2, error.exitCode);
    }

    @Test
    void rejectsNonWavOrMp3FilesLocally() throws IOException {
        var result = SpeechCommandRunner.run(server.baseUrl(), command,
                "--name", "demo", "--consent", audio("consent.wav").toString(), "--sample", audio("voice.m4a").toString(),
                "--talent-name", "Zhang San", "--company", "Acme");

        assertEquals(2, result.exit());
        assertTrue(result.err().contains("wav or mp3"), result.err());
        assertTrue(result.err().contains("voice.m4a"), result.err());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void rejectsMissingFilesAndWrongSampleCountsLocally() throws IOException {
        var missing = SpeechCommandRunner.run(server.baseUrl(), command,
                "--name", "demo", "--consent", dir.resolve("nope.wav").toString(), "--sample", audio("s1.wav").toString(),
                "--talent-name", "Zhang San", "--company", "Acme");
        var none = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceCreateCommand(),
                "--name", "demo", "--consent", audio("consent.wav").toString(), "--talent-name", "Zhang San", "--company", "Acme");
        var args = new ArrayList<>(List.of("--name", "demo", "--consent", audio("consent.wav").toString(),
                "--talent-name", "Zhang San", "--company", "Acme"));
        for (int i = 0; i < 6; i++) {
            args.add("--sample");
            args.add(audio("many" + i + ".wav").toString());
        }
        var tooMany = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceCreateCommand(), args.toArray(new String[0]));

        assertEquals(2, missing.exit());
        assertTrue(missing.err().contains("file not found"), missing.err());
        assertEquals(2, none.exit());
        assertTrue(none.err().contains("at least one --sample"), none.err());
        assertEquals(2, tooMany.exit());
        assertTrue(tooMany.err().contains("too many --sample"), tooMany.err());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void requiresNameTalentAndCompany() throws IOException {
        var result = SpeechCommandRunner.run(server.baseUrl(), command,
                "--consent", audio("consent.wav").toString(), "--sample", audio("s1.wav").toString());

        assertEquals(2, result.exit());
        assertTrue(result.err().contains("--name is required"), result.err());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void permissionErrorFromTheServerExitsFourWithoutPolling() throws IOException {
        server.route(request -> Reply.json(403, "{\"message\":\"permission required: speech.voice.manage\"}"));

        var result = SpeechCommandRunner.run(server.baseUrl(), command, baseArgs());

        assertEquals(4, result.exit());
        assertTrue(result.err().contains("speech.voice.manage"), result.err());
        assertEquals(1, server.requests().size());
    }

    private String[] baseArgs(String... extra) throws IOException {
        var args = new ArrayList<>(List.of("--name", "demo", "--consent", audio("consent.wav").toString(),
                "--sample", audio("s1.wav").toString(), "--talent-name", "Zhang San", "--company", "Acme"));
        args.addAll(Arrays.asList(extra));
        return args.toArray(new String[0]);
    }

    private Path audio(String name) throws IOException {
        var path = dir.resolve(name);
        if (!Files.exists(path)) Files.write(path, ("RIFF-" + name).getBytes(StandardCharsets.UTF_8));
        return path;
    }

    private Path sparse(String name, long size) throws IOException {
        var path = dir.resolve(name);
        try (var file = new RandomAccessFile(path.toFile(), "rw")) {
            file.setLength(size);
        }
        return path;
    }

    private void assertForm(String body, String field, String value) {
        assertTrue(body.contains("name=\"" + field + "\"\r\n\r\n" + value + "\r\n"), field + " missing in " + body);
    }

    private String view(String status) {
        return """
                {"id":"vp_1","displayName":"demo","provider":"azure-speech","baseModel":"MAI-Voice-2","locale":"zh-CN",
                 "voiceTalentName":"Zhang San","companyName":"Acme","sampleCount":2,"status":"%s",
                 "createdAt":"2026-12-03T17:10:00Z","updatedAt":"2026-12-03T17:10:02Z"}
                """.formatted(status);
    }
}
