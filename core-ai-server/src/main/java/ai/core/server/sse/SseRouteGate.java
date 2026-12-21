package ai.core.server.sse;

/**
 * Decides when an SSE endpoint takes a request over instead of the regular http endpoint
 * registered on the same path.
 *
 * @author stephen
 */
public enum SseRouteGate {
    /** The SSE endpoint always takes the path over. */
    ALWAYS,
    /** The SSE endpoint takes a request over only when the client sends Accept: text/event-stream. */
    EVENT_STREAM_ACCEPT,
    /**
     * The SSE endpoint takes a request over only when the JSON request body asks for streaming
     * ("stream": true). Streaming SDKs such as Anthropic's keep Accept: application/json, so the
     * body is the reliable signal.
     */
    BODY_STREAM_FLAG
}
