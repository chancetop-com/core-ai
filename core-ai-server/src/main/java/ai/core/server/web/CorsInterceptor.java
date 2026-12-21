package ai.core.server.web;

import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.share.SessionShareInterceptor;
import ai.core.utils.JsonUtil;
import core.framework.api.http.HTTPStatus;
import core.framework.api.web.service.ResponseStatus;
import core.framework.http.ContentType;
import core.framework.http.HTTPMethod;
import core.framework.log.ActionLogContext;
import core.framework.log.ErrorCode;
import core.framework.log.Severity;
import core.framework.web.ErrorHandler;
import core.framework.web.Interceptor;
import core.framework.web.Invocation;
import core.framework.web.Request;
import core.framework.web.Response;
import core.framework.web.exception.MethodNotAllowedException;
import core.framework.web.exception.BadRequestException;
import core.framework.web.service.RemoteServiceException;

import java.util.Optional;

/**
 * @author core-ai
 */
public class CorsInterceptor implements Interceptor, ErrorHandler {
    @Override
    public Response intercept(Invocation invocation) throws Exception {
        var request = invocation.context().request();
        var path = request.path();

        if (!path.startsWith("/api/")) {
            return invocation.proceed();
        }

        var response = invocation.proceed();

        ai.core.server.quality.QualityHeaders.apply(invocation.context(), response);
        ai.core.server.skill.quality.SkillQualityHeaders.apply(invocation.context(), response);
        if (response.header("Access-Control-Allow-Origin").isEmpty()) {
            response.header("Access-Control-Allow-Origin", "*");
        }
        return response;
    }

    @Override
    public Optional<Response> handle(Request request, Throwable e) {
        // Handle OPTIONS preflight by catching MethodNotAllowedException
        if (request.method() == HTTPMethod.OPTIONS
                && request.path().startsWith("/api/")
                && e instanceof MethodNotAllowedException) {
            return Optional.of(preflightResponse());
        }
        // gateway clients (e.g. CC Switch) probe connectivity with HEAD before POST, no route registers HEAD
        if (request.method() == HTTPMethod.HEAD
                && request.path().startsWith("/api/gateway/")
                && e instanceof MethodNotAllowedException) {
            return Optional.of(Response.empty().status(HTTPStatus.OK)
                    .header("Access-Control-Allow-Origin", "*"));
        }
        // Error responses need CORS headers too: without Access-Control-Allow-Origin the browser
        // blocks cross-origin reads of 401/403/429 bodies, so clients cannot see errorCode/message
        // (e.g. QUOTA_EXCEEDED vs UNAUTHORIZED) and cannot decide whether to refresh the token.
        if (request.path().startsWith("/api/")) {
            String errorCode = e instanceof ErrorCode code ? code.errorCode() : "INTERNAL_ERROR";
            String severity = e instanceof ErrorCode code ? code.severity().name() : Severity.ERROR.name();
            String message = e.getMessage() == null ? "" : e.getMessage();
            if (request.path().startsWith("/api/public/session-shares/") && !(e instanceof BadRequestException)) {
                message = "Shared content is unavailable.";
            }
            var extension = e instanceof TypedWebError typed ? typed.extraJson() : null;
            var json = "{\"id\":" + actionIdJson() + ",\"severity\":" + JsonUtil.toJson(severity)
                + ",\"errorCode\":" + JsonUtil.toJson(errorCode) + ",\"message\":" + JsonUtil.toJson(message)
                + (extension == null || extension.isBlank() ? "" : "," + extension)
                + "}";
            var response = Response.text(json)
                    .status(e instanceof TypedWebError typed ? typed.status() : httpStatus(e))
                    .contentType(ContentType.APPLICATION_JSON)
                    .header("Access-Control-Allow-Origin", "*");
            // capacity rejections are retryable, so the client gets a concrete back-off hint
            if (e instanceof CapacityExceededException capacity) {
                response.header("Retry-After", String.valueOf(capacity.retryAfterSeconds()));
            } else if (e instanceof TypedWebError typed && typed.retryAfterSeconds() != null) {
                response.header("Retry-After", String.valueOf(typed.retryAfterSeconds()));
            }
            if (request.path().startsWith("/api/public/session-shares/")
                || request.path().startsWith("/api/sessions/") && request.path().contains("/shares")) {
                SessionShareInterceptor.headers(response);
            }
            return Optional.of(response);
        }
        return Optional.empty();
    }

    // core-ng WebServiceClient only trusts a remote error body when it carries both id and errorCode,
    // otherwise it flattens every status into ERROR / REMOTE_SERVICE_ERROR and drops the message
    private String actionIdJson() {
        var id = ActionLogContext.id();
        return id == null ? "null" : JsonUtil.toJson(id);
    }

    private HTTPStatus httpStatus(Throwable e) {
        ResponseStatus responseStatus = e.getClass().getDeclaredAnnotation(ResponseStatus.class);
        if (responseStatus != null) return responseStatus.value();
        if (e instanceof RemoteServiceException remote) return remote.status;
        return HTTPStatus.INTERNAL_SERVER_ERROR;
    }

    private Response preflightResponse() {
        return Response.empty()
                .header("Access-Control-Allow-Origin", "*")
                .header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
                .header("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Auth-Request-Email, X-Auth-Request-User, x-trace-id, Accept, Mcp-Session-Id, x-api-key, anthropic-version, anthropic-beta")
                .header("Access-Control-Max-Age", "86400");
    }
}
