package ai.core.api.server.speech;

import core.framework.api.json.Property;

/**
 * Result of a delete request: {@code DELETED} when the cloud resources are gone, {@code DELETING}
 * when cleanup is still pending and will be retried.
 *
 * @author stephen
 */
public class SpeechVoiceDeleteView {
    @Property(name = "id")
    public String id;

    @Property(name = "status")
    public SpeechVoiceStatusView status;
}