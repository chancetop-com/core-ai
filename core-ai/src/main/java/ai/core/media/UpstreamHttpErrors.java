package ai.core.media;

import core.framework.web.exception.TooManyRequestsException;

/**
 * @author stephen
 */
final class UpstreamHttpErrors {
    static RuntimeException failure(String operation, int statusCode, String body) {
        var message = operation + " failed: HTTP " + statusCode + ": " + body;
        if (statusCode == 429) return new TooManyRequestsException(message);
        return new RuntimeException(message);
    }

    private UpstreamHttpErrors() {
    }
}
