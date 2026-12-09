package ai.core.server.async;

import core.framework.api.http.HTTPStatus;
import core.framework.api.web.service.ResponseStatus;
import core.framework.log.ErrorCode;
import core.framework.log.Severity;

import java.io.Serial;

/**
 * Thrown when a caller explicitly requests Kafka notification while the global Kafka integration
 * or outbound delivery is disabled in Admin settings.
 *
 * @author xander
 */
@ResponseStatus(HTTPStatus.SERVICE_UNAVAILABLE)
public class AsyncKafkaDisabledException extends RuntimeException implements ErrorCode {
    @Serial
    private static final long serialVersionUID = 5820917349182736451L;

    public AsyncKafkaDisabledException(String message) {
        super(message);
    }

    @Override
    public Severity severity() {
        return Severity.WARN;
    }

    @Override
    public String errorCode() {
        return AsyncErrorCodes.KAFKA_DISABLED;
    }
}
