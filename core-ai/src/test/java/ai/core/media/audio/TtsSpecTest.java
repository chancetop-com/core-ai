package ai.core.media.audio;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * @author stephen
 */
class TtsSpecTest {
    @Test
    void sevenArgumentConstructorLeavesTheVoiceProfileReferenceEmpty() {
        var spec = new TtsSpec("hello", "en-US-Ethan:MAI-Voice-2", null, "cheerful", 1.2, 0.9, "en-US");

        assertNull(spec.voiceProfileRef());
        assertEquals("hello", spec.text());
        assertEquals("en-US-Ethan:MAI-Voice-2", spec.voiceId());
        assertEquals("cheerful", spec.style());
        assertEquals(1.2, spec.speed());
        assertEquals(0.9, spec.pitch());
        assertEquals("en-US", spec.locale());
    }

    @Test
    void eightArgumentConstructorKeepsTheVoiceProfileReference() {
        var spec = new TtsSpec("hello", "MAI-Voice-2", null, null, null, null, null, "speaker-1");

        assertEquals("speaker-1", spec.voiceProfileRef());
        assertEquals("MAI-Voice-2", spec.voiceId());
    }

    @Test
    void sevenAndEightArgumentFormsWithoutAReferenceAreEqual() {
        assertEquals(new TtsSpec("t", "v", null, null, null, null, "zh-CN"),
                new TtsSpec("t", "v", null, null, null, null, "zh-CN", null));
    }
}