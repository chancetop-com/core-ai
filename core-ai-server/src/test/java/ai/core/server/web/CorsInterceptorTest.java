package ai.core.server.web;

import ai.core.utils.JsonUtil;
import core.framework.api.http.HTTPStatus;
import core.framework.http.HTTPMethod;
import core.framework.internal.log.LogManager;
import core.framework.internal.web.response.ResponseImpl;
import core.framework.log.Severity;
import core.framework.web.Request;
import core.framework.web.Response;
import core.framework.web.exception.MethodNotAllowedException;
import core.framework.web.exception.NotFoundException;
import core.framework.web.exception.TooManyRequestsException;
import core.framework.web.service.RemoteServiceException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CorsInterceptorTest {
    private final CorsInterceptor interceptor = new CorsInterceptor();

    @Test
    void answersHeadProbeOnGatewayRoutes() {
        var response = interceptor.handle(request(HTTPMethod.HEAD, "/api/gateway/v1/chat/completions"),
                new MethodNotAllowedException("method not allowed, method=HEAD"));

        assertTrue(response.isPresent());
        assertEquals(HTTPStatus.OK, response.orElseThrow().status());
    }

    @Test
    void leavesHeadOnOtherRoutesToDefaultErrorHandling() {
        var response = interceptor.handle(request(HTTPMethod.HEAD, "/api/agents"),
                new MethodNotAllowedException("method not allowed, method=HEAD"));

        assertTrue(response.isPresent());
        assertEquals(HTTPStatus.METHOD_NOT_ALLOWED, response.orElseThrow().status());
    }

    @Test
    void leavesOtherExceptionsOnGatewayRoutesToDefaultErrorHandling() {
        var response = interceptor.handle(request(HTTPMethod.HEAD, "/api/gateway/v1/chat/completions"),
                new RuntimeException("boom"));

        assertTrue(response.isPresent());
        assertEquals(HTTPStatus.INTERNAL_SERVER_ERROR, response.orElseThrow().status());
    }

    @Test
    void answersOptionsPreflight() {
        var response = interceptor.handle(request(HTTPMethod.OPTIONS, "/api/agents"),
                new MethodNotAllowedException("method not allowed, method=OPTIONS"));

        assertTrue(response.isPresent());
        assertEquals(HTTPStatus.NO_CONTENT, response.orElseThrow().status());
    }

    @Test
    void returnsTooManyRequestsWithValidJsonForMultiLineUpstreamErrors() {
        var message = "Gemini image request failed: HTTP 429: {\n"
                + "  \"error\": {\n    \"code\": 429,\n    \"message\": \"quota \\\"exceeded\\\"\"\n  }\n}";
        var response = interceptor.handle(request(HTTPMethod.POST, "/api/gateway/v1/images/edits"),
                new TooManyRequestsException(message)).orElseThrow();

        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, response.status());
        var body = JsonUtil.toMap(responseText(response));
        assertEquals("TOO_MANY_REQUESTS", body.get("errorCode"));
        assertEquals(message, body.get("message"));
    }

    @Test
    void keepsRemoteServiceStatusAndErrorCode() {
        var response = interceptor.handle(request(HTTPMethod.POST, "/api/voice-profiles"),
                new RemoteServiceException("Azure Speech is busy\nretry later", Severity.WARN,
                        "AZURE_SPEECH_BUSY", HTTPStatus.SERVICE_UNAVAILABLE)).orElseThrow();

        assertEquals(HTTPStatus.SERVICE_UNAVAILABLE, response.status());
        var body = JsonUtil.toMap(responseText(response));
        assertEquals("AZURE_SPEECH_BUSY", body.get("errorCode"));
        assertEquals("Azure Speech is busy\nretry later", body.get("message"));
    }

    @Test
    void notFoundErrorCarriesActionIdSeverityAndMessageForRemoteClients() {
        var response = new LogManager().run("http", "action-1", log -> interceptor.handle(
                request(HTTPMethod.GET, "/api/files/missing/download-url"),
                new NotFoundException("file not found, id=missing")).orElseThrow());

        assertEquals(HTTPStatus.NOT_FOUND, response.status());
        var body = JsonUtil.toMap(responseText(response));
        assertEquals("action-1", body.get("id"));
        assertEquals("WARN", body.get("severity"));
        assertEquals("NOT_FOUND", body.get("errorCode"));
        assertEquals("file not found, id=missing", body.get("message"));
    }

    @Test
    void unexpectedErrorReportsErrorSeverityWithJsonNullIdOutsideAnActionLog() {
        var response = interceptor.handle(request(HTTPMethod.GET, "/api/files/missing/download-url"),
                new RuntimeException("boom")).orElseThrow();

        assertEquals(HTTPStatus.INTERNAL_SERVER_ERROR, response.status());
        var body = JsonUtil.toMap(responseText(response));
        assertTrue(body.containsKey("id"));
        assertEquals("ERROR", body.get("severity"));
        assertEquals("INTERNAL_ERROR", body.get("errorCode"));
        assertEquals("boom", body.get("message"));
    }

    private Request request(HTTPMethod method, String path) {
        var request = mock(Request.class);
        when(request.method()).thenReturn(method);
        when(request.path()).thenReturn(path);
        return request;
    }

    @SuppressFBWarnings("RFI_SET_ACCESSIBLE")
    private String responseText(Response response) {
        try {
            Object body = ((ResponseImpl) response).body;
            var textField = body.getClass().getDeclaredField("text");
            textField.setAccessible(true);
            return (String) textField.get(body);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
