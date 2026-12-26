package ai.core.llm.providers;

import java.io.Serial;

/**
 * Thrown when an OpenAI-compatible upstream reports a failure as an in-stream error event
 * (e.g. {@code {"error":{...}}} or {@code {"type":"error",...}}) instead of an HTTP error status.
 * The stream carries a definitive upstream rejection, so it must not be retried.
 *
 * @author stephen
 */
public class LLMStreamException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 7182937465019283746L;

    /** The upstream's machine-readable error code, or null when it sent none. */
    private final String code;

    public LLMStreamException(String message) {
        this(message, null);
    }

    public LLMStreamException(String message, String code) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
