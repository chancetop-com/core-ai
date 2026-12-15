package ai.core.server.evaluation.service;

import core.framework.api.http.HTTPStatus;
import core.framework.api.web.service.ResponseStatus;
import core.framework.log.ErrorCode;
import core.framework.log.Severity;

import java.io.Serial;

/**
 * Signals client-side validation errors in evaluation definitions and requests.
 *
 * @author stephen
 */
@ResponseStatus(HTTPStatus.BAD_REQUEST)
public class EvalValidationException extends RuntimeException implements ErrorCode {
    @Serial
    private static final long serialVersionUID = 1L;

    public final String field;

    public EvalValidationException(String field, String message) {
        super(message);
        this.field = field;
    }

    public EvalValidationException(String field, String message, Throwable cause) {
        super(message, cause);
        this.field = field;
    }

    @Override
    public Severity severity() {
        return Severity.WARN;
    }

    @Override
    public String errorCode() {
        return "BAD_REQUEST";
    }
}
