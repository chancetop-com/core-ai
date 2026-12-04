package ai.core.api.server.speech;

import core.framework.api.json.Property;

import java.util.List;

/**
 * The official verbal consent statement the voice talent must record, plus the audio limits.
 *
 * @author stephen
 */
public class SpeechVoiceConsentTextView {
    @Property(name = "locale")
    public String locale;

    @Property(name = "template")
    public String template;

    @Property(name = "rendered")
    public String rendered;

    @Property(name = "languageRequirement")
    public String languageRequirement;

    @Property(name = "supportedBaseModels")
    public List<String> supportedBaseModels;

    @Property(name = "defaultBaseModel")
    public String defaultBaseModel;

    @Property(name = "maxTotalUploadBytes")
    public Long maxTotalUploadBytes;

    @Property(name = "sampleDurationSecondsMin")
    public Integer sampleDurationSecondsMin;

    @Property(name = "sampleDurationSecondsMax")
    public Integer sampleDurationSecondsMax;

    @Property(name = "consentAudioFormats")
    public List<String> consentAudioFormats;

    @Property(name = "sampleAudioFormats")
    public List<String> sampleAudioFormats;
}