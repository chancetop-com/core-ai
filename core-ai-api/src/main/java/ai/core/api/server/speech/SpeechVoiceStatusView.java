package ai.core.api.server.speech;

import core.framework.api.json.Property;

/**
 * JSON view mirror of the voice profile status. Separate from the database enum because core-ng
 * forbids {@code @DBEnumValue} and {@code @Property} on the same class.
 *
 * @author stephen
 */
public enum SpeechVoiceStatusView {
    @Property(name = "CREATING_CONSENT")
    CREATING_CONSENT,
    @Property(name = "CREATING_VOICE")
    CREATING_VOICE,
    @Property(name = "READY")
    READY,
    @Property(name = "FAILED")
    FAILED,
    @Property(name = "DELETING")
    DELETING,
    @Property(name = "DELETED")
    DELETED
}