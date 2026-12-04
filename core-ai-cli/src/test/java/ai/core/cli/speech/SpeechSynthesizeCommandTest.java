package ai.core.cli.speech;

import ai.core.cli.speech.SpeechStubServer.Reply;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class SpeechSynthesizeCommandTest {
    @TempDir
    Path dir;

    private SpeechStubServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = new SpeechStubServer();
        server.route(request -> Reply.bytes("mp3-bytes".getBytes(StandardCharsets.UTF_8), Map.of(
                "Content-Type", "audio/mpeg", "x-speech-model", "azure-speech", "x-speech-provider", "Azure Speech",
                "x-speech-voice", "my voice", "x-speech-voice-profile-id", "vp_1")));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void voiceAndVoiceProfileAreMutuallyExclusiveAndNothingIsSent() {
        var result = SpeechCommandRunner.run(server.baseUrl(), new SpeechSynthesizeCommand(),
                "hello", "--voice", "alloy", "--voice-profile", "vp_1");

        assertEquals(2, result.exit());
        assertTrue(result.err().contains("specify either --voice or --voice-profile, not both"), result.err());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void voiceProfileIsSentAndEchoedInJsonOutput() throws IOException {
        var output = dir.resolve("out.mp3");

        var result = SpeechCommandRunner.run(server.baseUrl(), new SpeechSynthesizeCommand(),
                "hello", "--voice-profile", "vp_1", "--output", output.toString(), "--json");

        assertEquals(0, result.exit(), result.err());
        var body = server.requests().getFirst().body();
        assertTrue(body.contains("\"voiceProfileId\":\"vp_1\""), body);
        assertFalse(body.contains("\"voice\""), body);
        Map<?, ?> json = JsonUtil.fromJson(Map.class, result.out().trim());
        assertEquals("vp_1", json.get("voiceProfileId"));
        assertEquals("my voice", json.get("voice"));
        assertEquals("azure-speech", json.get("model"));
        assertEquals(output.toAbsolutePath().normalize().toString(), json.get("output"));
        assertEquals("mp3-bytes", Files.readString(output));
    }

    @Test
    void jsonOutputKeepsExistingFieldsAndOmitsVoiceProfileIdWithoutTheOption() {
        var output = dir.resolve("plain.mp3");

        var result = SpeechCommandRunner.run(server.baseUrl(), new SpeechSynthesizeCommand(),
                "hello", "--voice", "alloy", "--output", output.toString(), "--json");

        assertEquals(0, result.exit(), result.err());
        var body = server.requests().getFirst().body();
        assertTrue(body.contains("\"voice\":\"alloy\""), body);
        assertFalse(body.contains("voiceProfileId"), body);
        Map<?, ?> json = JsonUtil.fromJson(Map.class, result.out().trim());
        assertEquals(List.of("output", "bytes", "contentType", "model", "provider", "voice"), List.copyOf(json.keySet()));
    }
}
