package ai.core.server.audio;

import ai.core.media.audio.AsrSpec;
import ai.core.media.audio.TtsSpec;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class AzureSpeechAudioProviderTest {
    private final AzureSpeechAudioProvider provider = new AzureSpeechAudioProvider();

    @Test
    void parsesPhraseSpeakersAndWordTimings() {
        var json = """
                {
                  "durationMilliseconds": 2400,
                  "combinedPhrases": [{"text": "你好，欢迎。"}],
                  "phrases": [
                    {
                      "offsetMilliseconds": 100,
                      "durationMilliseconds": 900,
                      "text": "你好，",
                      "speaker": 1,
                      "words": [
                        {"text": "你好", "offsetMilliseconds": 100, "durationMilliseconds": 800}
                      ]
                    },
                    {
                      "offsetMilliseconds": 1100,
                      "durationMilliseconds": 1000,
                      "text": "欢迎。",
                      "speaker": 2,
                      "words": [
                        {"text": "欢迎", "offsetMilliseconds": 1100, "durationMilliseconds": 900}
                      ]
                    }
                  ]
                }
                """;

        var result = provider.parseTranscription(json);

        assertEquals("你好，欢迎。", result.text());
        assertEquals(2, result.phrases().size());
        assertEquals("1", result.phrases().getFirst().speaker());
        assertEquals(0.1, result.phrases().getFirst().startSec(), 0.0001);
        assertEquals(1.0, result.phrases().getFirst().endSec(), 0.0001);
        assertEquals("2", result.phrases().getLast().speaker());
        assertEquals(2, result.words().size());
        assertEquals(1.1, result.words().getLast().startSec(), 0.0001);
    }

    @Test
    void presetVoiceSsmlIsUnchangedWithoutAVoiceProfileReference() {
        var ssml = provider.ssml(new TtsSpec("Hello <b>", "en-US-Ethan:MAI-Voice-2", null, null, 1.5, null, "en-US"));

        assertEquals("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xmlns:mstts='https://www.w3.org/2001/mstts' "
                + "xml:lang='en-US'><voice name='en-US-Ethan:MAI-Voice-2'><prosody rate='50%'>Hello &lt;b&gt;</prosody></voice></speak>", ssml);
        assertFalse(ssml.contains("ttsembedding"));
        assertEquals(ssml, provider.ssml(new TtsSpec("Hello <b>", "en-US-Ethan:MAI-Voice-2", null, null, 1.5, null, "en-US", null)));
    }

    @Test
    void presetVoiceDefaultsStayOnTheLegacyChineseVoice() {
        var ssml = provider.ssml(new TtsSpec("你好", null, null, null, null, null, null));

        assertEquals("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xmlns:mstts='https://www.w3.org/2001/mstts' "
                + "xml:lang='zh-CN'><voice name='zh-CN-XiaoxiaoNeural'>你好</voice></speak>", ssml);
    }

    @Test
    void voiceProfileReferenceSelectsTheBaseModelAndSpeakerEmbedding() {
        var ssml = provider.ssml(new TtsSpec("Hello there", "MAI-Voice-2", null, null, null, null, "en-US", "11111111-2222-3333-4444-555555555555"));

        assertEquals("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xmlns:mstts='http://www.w3.org/2001/mstts' "
                + "xml:lang='en-US'><voice name='MAI-Voice-2'><mstts:ttsembedding speakerProfileId='11111111-2222-3333-4444-555555555555'>"
                + "Hello there</mstts:ttsembedding></voice></speak>", ssml);
    }

    @Test
    void voiceProfileFallsBackToTheDefaultBaseModelAndEnglishLocale() {
        var ssml = provider.ssml(new TtsSpec("Hi", null, null, null, null, null, null, "speaker-1"));

        assertTrue(ssml.contains("xml:lang='en-US'"));
        assertTrue(ssml.contains("<voice name='MAI-Voice-2'>"));
    }

    @Test
    void prosodyWrapsTheEmbeddingInsteadOfNestingInsideIt() {
        var ssml = provider.ssml(new TtsSpec("Hi", "MAI-Voice-2", null, null, 1.2, 0.9, "en-US", "speaker-1"));

        assertTrue(ssml.contains("<voice name='MAI-Voice-2'><prosody rate='20%' pitch='-10%'><mstts:ttsembedding speakerProfileId='speaker-1'>"
                + "Hi</mstts:ttsembedding></prosody></voice>"), ssml);
    }

    @Test
    void voiceProfileTextIsXmlEscaped() {
        var ssml = provider.ssml(new TtsSpec("a & b </mstts:ttsembedding><voice name='x'>", "MAI-Voice-2", null, null, null, null, "en-US", "speaker-1"));

        assertTrue(ssml.contains("a &amp; b &lt;/mstts:ttsembedding&gt;&lt;voice name=&apos;x&apos;&gt;"), ssml);
        assertEquals(1, ssml.split("<voice ", -1).length - 1);
    }

    @Test
    void voiceProfileIdentifiersAreCharsetChecked() {
        assertThrows(BadRequestException.class, () -> provider.ssml(new TtsSpec("Hi", "MAI-Voice-2", null, null, null, null, "en-US", "x' injected='1")));
        assertThrows(BadRequestException.class, () -> provider.ssml(new TtsSpec("Hi", "bad name'", null, null, null, null, "en-US", "speaker-1")));
        assertThrows(BadRequestException.class, () -> provider.ssml(new TtsSpec("Hi", "MAI-Voice-2", null, null, null, null, "en-US'><x", "speaker-1")));
    }

    @Test
    void explicitSsmlWinsOverTheVoiceProfileAndPresetFields() {
        var ssml = provider.ssml(new TtsSpec("ignored", "MAI-Voice-2", "<speak>custom</speak>", null, null, null, "en-US", "speaker-1"));

        assertEquals("<speak>custom</speak>", ssml);
    }

    @Test
    void definitionEnablesDiarization() {
        var definition = provider.definition(new AsrSpec(new byte[]{1}, "audio/wav", "zh-CN", 4));

        assertEquals("{\"locales\":[\"zh-CN\"],\"diarization\":{\"enabled\":true,\"maxSpeakers\":4}}", definition);
    }
}
