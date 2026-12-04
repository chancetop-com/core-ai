package ai.core.server.audio;

import core.framework.api.http.HTTPStatus;
import core.framework.log.Severity;
import core.framework.web.service.RemoteServiceException;

/**
 * Error factories for the voice cloning surface. Statuses outside core-ng's fixed web exceptions
 * (429 with a specific error code, 502, 503) travel as {@link RemoteServiceException}, whose status
 * the HTTP error handler and the call audit both honor.
 *
 * @author stephen
 */
public final class VoiceCloningErrors {
    public static RemoteServiceException upstream(String message, Throwable cause) {
        return new RemoteServiceException(message, Severity.ERROR, "AZURE_SPEECH_UPSTREAM_ERROR", HTTPStatus.BAD_GATEWAY, cause);
    }

    public static RemoteServiceException upstream(String message) {
        return new RemoteServiceException(message, Severity.ERROR, "AZURE_SPEECH_UPSTREAM_ERROR", HTTPStatus.BAD_GATEWAY);
    }

    /** The same failure with the recorded profile id appended, so the caller can retry or inspect that profile. */
    public static RemoteServiceException recorded(RemoteServiceException error, String voiceProfileId) {
        return new RemoteServiceException(error.getMessage() + "; request is recorded as " + voiceProfileId
                + ", retry the same request or run 'voice show " + voiceProfileId + "'", error.severity(), error.errorCode(),
                error.status, error);
    }

    public static RemoteServiceException authFailed() {
        return new RemoteServiceException("Azure Speech rejected the configured key; check the key and region pair",
                Severity.WARN, "AZURE_SPEECH_AUTH_FAILED", HTTPStatus.BAD_GATEWAY);
    }

    public static RemoteServiceException rateLimited(String code, String message) {
        return new RemoteServiceException(message, Severity.WARN, code, HTTPStatus.TOO_MANY_REQUESTS);
    }

    public static RemoteServiceException busy(String message, Throwable cause) {
        return new RemoteServiceException(message, Severity.WARN, "AZURE_SPEECH_BUSY", HTTPStatus.SERVICE_UNAVAILABLE, cause);
    }

    public static RemoteServiceException busy(String message) {
        return new RemoteServiceException(message, Severity.WARN, "AZURE_SPEECH_BUSY", HTTPStatus.SERVICE_UNAVAILABLE);
    }

    private VoiceCloningErrors() {
    }
}