package ai.core.cli.speech;

import ai.core.cli.speech.SpeechCommandRunner.FakeTime;
import ai.core.cli.speech.SpeechStubServer.Reply;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class SpeechVoiceManageCommandTest {
    private static final String VOICES = "/api/speech/voices";
    private static final String VOICE = "/api/speech/voices/vp_1";
    private static final String CONSENT_TEXT = """
                {"locale":"zh-CN","template":"我（填入你的姓名）确认我的声音将会被（填入公司名称）使用于创建合成版本语音。",
                 "rendered":"我，张三，确认我的声音将会被 Acme Corp 使用于创建合成版本语音。",
                 "languageRequirement":"consent audio and voice sample must be recorded in the same language",
                 "supportedBaseModels":["MAI-Voice-2"],"defaultBaseModel":"MAI-Voice-2","maxTotalUploadBytes":9437184,
                 "sampleDurationSecondsMin":5,"sampleDurationSecondsMax":90,
                 "consentAudioFormats":["wav","mp3"],"sampleAudioFormats":["wav","mp3"]}
            """;

    private SpeechStubServer server;
    private FakeTime time;

    @BeforeEach
    void setUp() throws IOException {
        server = new SpeechStubServer();
        time = new FakeTime();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void deleteWithoutYesExitsTwoAndNeverTouchesTheServerOrStdin() {
        var plain = SpeechCommandRunner.run(server.baseUrl(), deleteCommand(), "vp_1");
        var json = SpeechCommandRunner.run(server.baseUrl(), deleteCommand(), "vp_1", "--json");

        assertEquals(2, plain.exit());
        assertTrue(plain.err().contains("--yes"), plain.err());
        assertEquals(2, json.exit());
        Map<?, ?> error = (Map<?, ?>) JsonUtil.fromJson(Map.class, json.out().trim()).get("error");
        assertEquals("bad_request", error.get("code"));
        assertTrue(String.valueOf(error.get("message")).contains("--yes"));
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void deleteReturningDeletedExitsZeroWithoutPolling() {
        server.route(request -> Reply.json(200, "{\"id\":\"vp_1\",\"status\":\"DELETED\"}"));

        var result = SpeechCommandRunner.run(server.baseUrl(), deleteCommand(), "vp_1", "--yes", "--json");

        assertEquals(0, result.exit(), result.err());
        Map<?, ?> json = JsonUtil.fromJson(Map.class, result.out().trim());
        assertEquals(Map.of("id", "vp_1", "status", "DELETED"), json);
        assertEquals("DELETE", server.requests().getFirst().method());
        assertEquals(VOICE, server.requests().getFirst().path());
        assertEquals(1, server.requests().size());
        assertEquals(0, time.sleeps());
    }

    @Test
    void deletingConvergesWhenTheProfileDisappearsWithNotFound() {
        var polls = new AtomicInteger();
        server.route(request -> {
            if (request.method().equals("DELETE")) return Reply.json(202, "{\"id\":\"vp_1\",\"status\":\"DELETING\"}");
            return polls.getAndIncrement() < 2 ? Reply.json(200, view("DELETING")) : Reply.json(404, "{\"message\":\"voice profile not found: vp_1\"}");
        });

        var result = SpeechCommandRunner.run(server.baseUrl(), deleteCommand(), "vp_1", "--yes", "--json");

        assertEquals(0, result.exit(), result.err());
        assertEquals(Map.of("id", "vp_1", "status", "DELETED"), JsonUtil.fromJson(Map.class, result.out().trim()));
        assertEquals(3, server.count("GET", VOICE));
        assertEquals(3, time.sleeps());
    }

    @Test
    void deletingConvergesWhenTheStatusBecomesDeleted() {
        var polls = new AtomicInteger();
        server.route(request -> request.method().equals("DELETE")
                ? Reply.json(202, "{\"id\":\"vp_1\",\"status\":\"DELETING\"}")
                : Reply.json(200, view(polls.getAndIncrement() == 0 ? "DELETING" : "DELETED")));

        var result = SpeechCommandRunner.run(server.baseUrl(), deleteCommand(), "vp_1", "--yes");

        assertEquals(0, result.exit(), result.err());
        assertTrue(result.out().contains("vp_1  DELETED"), result.out());
        assertTrue(result.err().contains("DELETING, waiting for cleanup"), result.err());
        assertEquals(2, server.count("GET", VOICE));
    }

    @Test
    void deleteNoWaitReportsDeletingImmediately() {
        server.route(request -> Reply.json(202, "{\"id\":\"vp_1\",\"status\":\"DELETING\"}"));

        var result = SpeechCommandRunner.run(server.baseUrl(), deleteCommand(), "vp_1", "--yes", "--no-wait", "--json");

        assertEquals(0, result.exit(), result.err());
        assertEquals(Map.of("id", "vp_1", "status", "DELETING"), JsonUtil.fromJson(Map.class, result.out().trim()));
        assertEquals(1, server.requests().size());
        assertEquals(0, time.sleeps());
    }

    @Test
    void deleteTimesOutWithExitSixWhenStillDeleting() {
        server.route(request -> request.method().equals("DELETE")
                ? Reply.json(202, "{\"id\":\"vp_1\",\"status\":\"DELETING\"}")
                : Reply.json(200, view("DELETING")));

        var result = SpeechCommandRunner.run(server.baseUrl(), deleteCommand(), "vp_1", "--yes");

        assertEquals(6, result.exit());
        assertTrue(result.err().contains("timed out waiting for voice profile vp_1; check later with 'core-ai-cli speech voice show vp_1'"),
                result.err());
        assertEquals(150, time.sleeps());
    }

    @Test
    void deleteOfUnknownProfileExitsFive() {
        server.route(request -> Reply.json(404, "{\"message\":\"voice profile not found: vp_1\"}"));

        var result = SpeechCommandRunner.run(server.baseUrl(), deleteCommand(), "vp_1", "--yes");

        assertEquals(5, result.exit());
        assertTrue(result.err().contains("voice profile not found"), result.err());
    }

    @Test
    void listPrintsOneRowPerVoiceAndPassesFilters() {
        server.route(request -> Reply.json(200, """
                {"voices":[%s,{"id":"vp_2","displayName":"second","status":"FAILED","baseModel":"DragonLatestNeural","locale":"en-US"}],
                 "defaultBaseModel":"MAI-Voice-2","azureConfigured":true,"voiceCloningSupportedRegion":true}
                """.formatted(view("READY"))));

        var result = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceListCommand(), "--status", "ready", "--all");

        assertEquals(0, result.exit(), result.err());
        var request = server.requests().getFirst();
        assertEquals(VOICES, request.path());
        assertEquals("status=READY&all=true", request.query());
        var lines = result.out().strip().split("\\R");
        assertEquals(3, lines.length, result.out());
        assertTrue(lines[0].startsWith("ID") && lines[0].contains("NAME") && lines[0].contains("STATUS")
                && lines[0].contains("BASE MODEL") && lines[0].contains("LOCALE") && lines[0].contains("CREATED"), lines[0]);
        assertTrue(lines[1].contains("vp_1") && lines[1].contains("demo") && lines[1].contains("READY")
                && lines[1].contains("MAI-Voice-2") && lines[1].contains("zh-CN") && lines[1].contains("2026-12-03"), lines[1]);
        assertTrue(lines[2].contains("vp_2") && lines[2].contains("FAILED") && lines[2].contains("DragonLatestNeural"), lines[2]);
    }

    @Test
    void listJsonIsTheServerResponseShapeAndEmptyListSaysSo() {
        server.route(request -> Reply.json(200, """
                {"voices":[%s],"defaultBaseModel":"MAI-Voice-2","supportedBaseModels":["MAI-Voice-2"],
                 "azureConfigured":true,"voiceCloningSupportedRegion":true}
                """.formatted(view("READY"))));
        var json = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceListCommand(), "--json");
        server.route(request -> Reply.json(200, "{\"voices\":[],\"azureConfigured\":true}"));
        var empty = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceListCommand());

        Map<?, ?> body = JsonUtil.fromJson(Map.class, json.out().trim());
        assertEquals(List.of("MAI-Voice-2"), body.get("supportedBaseModels"));
        assertEquals("MAI-Voice-2", body.get("defaultBaseModel"));
        assertTrue((Boolean) body.get("azureConfigured"));
        assertEquals("vp_1", ((Map<?, ?>) ((List<?>) body.get("voices")).getFirst()).get("id"));
        assertEquals("no voice profiles", empty.out().strip());
        assertNull(server.requests().getFirst().query());
    }

    @Test
    void listRejectsUnknownStatusLocally() {
        var result = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceListCommand(), "--status", "bogus");

        assertEquals(2, result.exit());
        assertTrue(result.err().contains("unsupported --status"), result.err());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void showPrintsDetailAndJsonView() {
        server.route(request -> Reply.json(200, view("CREATING_VOICE")));

        var human = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceShowCommand(), "vp_1");
        var json = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceShowCommand(), "vp_1", "--json");

        assertEquals(0, human.exit(), human.err());
        assertTrue(human.out().contains("vp_1") && human.out().contains("CREATING_VOICE") && human.out().contains("Zhang San"), human.out());
        assertTrue(human.err().contains("still CREATING_VOICE"), human.err());
        Map<?, ?> view = JsonUtil.fromJson(Map.class, json.out().trim());
        assertEquals("CREATING_VOICE", view.get("status"));
        assertEquals("2026-12-03T17:10:00Z", view.get("createdAt"));
        assertEquals("", json.err());
        assertEquals(VOICE, server.requests().getFirst().path());
    }

    @Test
    void showOfMissingProfileExitsFiveWithErrorEnvelope() {
        server.route(request -> Reply.json(404, "{\"message\":\"voice profile not found: vp_9\"}"));

        var result = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceShowCommand(), "vp_9", "--json");

        assertEquals(5, result.exit());
        Map<?, ?> error = (Map<?, ?>) JsonUtil.fromJson(Map.class, result.out().trim()).get("error");
        assertEquals("not_found", error.get("code"));
        assertEquals(404, error.get("status"));
    }

    @Test
    void consentTextPrintsStatementRequirementsAndNextStep() {
        server.route(request -> Reply.json(200, CONSENT_TEXT));

        var result = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceConsentTextCommand(),
                "--talent-name", "张三", "--company", "Acme Corp");

        assertEquals(0, result.exit(), result.err());
        var request = server.requests().getFirst();
        assertEquals("/api/speech/voices/consent-template", request.path());
        assertTrue(request.query().contains("locale=zh-CN"), request.query());
        assertTrue(request.query().contains("talentName=%E5%BC%A0%E4%B8%89"), request.query());
        assertTrue(request.query().contains("companyName=Acme+Corp"), request.query());
        assertTrue(result.out().contains("我（填入你的姓名）确认我的声音将会被（填入公司名称）使用于创建合成版本语音。"), result.out());
        assertTrue(result.out().contains("我，张三，确认我的声音将会被 Acme Corp 使用于创建合成版本语音。"), result.out());
        assertTrue(result.out().contains("5-90 seconds"), result.out());
        assertTrue(result.out().contains("16 kHz mono WAV or MP3"), result.out());
        assertTrue(result.out().contains("at most 9 MB"), result.out());
        assertTrue(result.out().contains("same language"), result.out());
        assertTrue(result.out().contains("core-ai-cli speech voice create --name <display-name> --consent consent.wav --sample sample1.wav"), result.out());
        assertTrue(result.out().contains("--talent-name \"张三\" --company \"Acme Corp\" --locale zh-CN"), result.out());
        assertFalse(result.out().contains("pass --talent-name"), result.out());
    }

    @Test
    void consentTextJsonIsTheViewAndHintsAtPlaceholdersWithoutNames() {
        server.route(request -> Reply.json(200, CONSENT_TEXT));

        var json = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceConsentTextCommand(), "--locale", "en-US", "--json");
        var human = SpeechCommandRunner.run(server.baseUrl(), new SpeechVoiceConsentTextCommand());

        Map<?, ?> view = JsonUtil.fromJson(Map.class, json.out().trim());
        assertEquals("zh-CN", view.get("locale"));
        assertEquals(9437184, view.get("maxTotalUploadBytes"));
        assertEquals(List.of("wav", "mp3"), view.get("sampleAudioFormats"));
        assertEquals("locale=en-US", server.requests().getFirst().query());
        assertTrue(human.out().contains("pass --talent-name and --company"), human.out());
        assertTrue(human.out().contains("--talent-name <name> --company <company>"), human.out());
    }

    private SpeechVoiceDeleteCommand deleteCommand() {
        var command = new SpeechVoiceDeleteCommand();
        command.waiter = time.waiter();
        return command;
    }

    private String view(String status) {
        return """
                {"id":"vp_1","displayName":"demo","provider":"azure-speech","baseModel":"MAI-Voice-2","locale":"zh-CN",
                 "voiceTalentName":"Zhang San","companyName":"Acme","sampleCount":2,"status":"%s",
                 "createdAt":"2026-12-03T17:10:00Z","updatedAt":"2026-12-03T17:10:02Z"}
                """.formatted(status);
    }
}
