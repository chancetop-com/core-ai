package ai.core.server.speech;

import core.framework.db.DBEnumValue;

/**
 * Lifecycle of a cloned voice profile. Mirrored by the API-side {@code SpeechVoiceStatusView}
 * because core-ng forbids database and JSON enum annotations on the same class.
 *
 * @author stephen
 */
public enum SpeechVoiceStatus {
    @DBEnumValue("CREATING_CONSENT")
    CREATING_CONSENT,
    @DBEnumValue("CREATING_VOICE")
    CREATING_VOICE,
    @DBEnumValue("READY")
    READY,
    @DBEnumValue("FAILED")
    FAILED,
    @DBEnumValue("DELETING")
    DELETING,
    @DBEnumValue("DELETED")
    DELETED
}