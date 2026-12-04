package ai.core.server.speech;

import core.framework.db.DBEnumValue;

/**
 * Asynchronous state of the provider-side consent resource, tracked apart from the overall status.
 *
 * @author stephen
 */
public enum SpeechVoiceConsentStatus {
    @DBEnumValue("NOT_STARTED")
    NOT_STARTED,
    @DBEnumValue("RUNNING")
    RUNNING,
    @DBEnumValue("SUCCEEDED")
    SUCCEEDED,
    @DBEnumValue("FAILED")
    FAILED
}