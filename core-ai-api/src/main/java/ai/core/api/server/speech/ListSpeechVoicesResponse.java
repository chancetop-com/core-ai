package ai.core.api.server.speech;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author stephen
 */
public class ListSpeechVoicesResponse {
    @Property(name = "voices")
    public List<SpeechVoiceView> voices;

    @Property(name = "defaultBaseModel")
    public String defaultBaseModel;

    @Property(name = "supportedBaseModels")
    public List<String> supportedBaseModels;

    @Property(name = "azureConfigured")
    public Boolean azureConfigured;

    @Property(name = "voiceCloningSupportedRegion")
    public Boolean voiceCloningSupportedRegion;
}