package ai.core.media.audio;

/**
 * Text-to-speech input. {@code voiceProfileRef} is a provider-neutral reference to a cloned voice
 * profile; the provider decides how to interpret it, and it stays null for preset voices.
 *
 * @author stephen
 */
public record TtsSpec(String text, String voiceId, String ssml, String style, Double speed, Double pitch, String locale,
                      String voiceProfileRef) {
    @SuppressWarnings("checkstyle:ParameterNumber")
    public TtsSpec(String text, String voiceId, String ssml, String style, Double speed, Double pitch, String locale) {
        this(text, voiceId, ssml, style, speed, pitch, locale, null);
    }
}