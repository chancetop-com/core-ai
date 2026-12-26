package ai.core.cli.antigravity;

/**
 * What went wrong between core-ai and the agent: an error it answered with, or a connection that ended.
 *
 * @author xander
 */
final class AcpException extends RuntimeException {
    static final int CONNECTION_LOST = 1;
    static final int AUTH_REQUIRED = -32000;
    static final int NOT_FOUND = -32002;
    private static final long serialVersionUID = 1L;

    static AcpException connectionLost(String message) {
        return new AcpException(CONNECTION_LOST, message, "");
    }

    /** The agent often puts the reason into {@code data} and a general phrase into the message. */
    final String detail;
    final int code;

    AcpException(int code, String message, String detail) {
        this(code, message, detail, null);
    }

    AcpException(int code, String message, String detail, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.detail = detail;
    }
}
