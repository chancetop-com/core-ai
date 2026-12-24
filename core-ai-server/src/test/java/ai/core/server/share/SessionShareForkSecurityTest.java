package ai.core.server.share;

import ai.core.api.server.share.ForkSharedSessionRequest;
import ai.core.server.domain.User;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.user.UserStore;
import ai.core.server.web.auth.AuthContext;
import ai.core.server.web.auth.AuthInterceptor;
import ai.core.server.web.auth.RequestAuthenticator;
import ai.core.server.web.session.SessionIdentity;
import ai.core.server.web.session.UserIdentity;
import core.framework.log.LogAppender;
import core.framework.log.message.ActionLogMessage;
import core.framework.log.message.StatMessage;
import core.framework.web.Invocation;
import core.framework.web.Request;
import core.framework.web.Response;
import core.framework.web.WebContext;
import core.framework.web.exception.ForbiddenException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies strict human-login enforcement, security response headers, and token log masking
 * on {@code /api/session-shares/:token/fork*} routes.
 *
 * @author xander
 */
class SessionShareForkSecurityTest {
    private static final String TOKEN = "c".repeat(43);

    @Test
    void enforcesHumanLoginSessionAndRejectsApiKeysAndDelegation() {
        var impl = new SessionShareForkWebServiceImpl();
        var webContext = mock(WebContext.class);
        var identity = mock(SessionIdentity.class);
        var userStore = mock(UserStore.class);
        impl.webContext = webContext;
        impl.sessionIdentity = identity;
        impl.userStore = userStore;

        var userIdentity = new UserIdentity();
        userIdentity.userId = "human-1";
        when(identity.getUserIdentity()).thenReturn(userIdentity);

        var activeHuman = new User();
        activeHuman.id = "human-1";
        activeHuman.status = "active";
        activeHuman.userType = "internal";
        when(userStore.get("human-1")).thenReturn(Optional.of(activeHuman));

        assertThrows(ForbiddenException.class, impl::requireHumanLogin);

        when(webContext.get(AuthContext.HUMAN_SESSION_KEY)).thenReturn(Boolean.TRUE);
        assertEquals("human-1", impl.requireHumanLogin());

        when(webContext.get(AuthContext.KEY_ID_KEY)).thenReturn("key-1");
        assertThrows(ForbiddenException.class, impl::requireHumanLogin);
        when(webContext.get(AuthContext.KEY_ID_KEY)).thenReturn(null);

        when(webContext.get(AuthContext.DELEGATOR_ID_KEY)).thenReturn("manager-1");
        assertThrows(ForbiddenException.class, impl::requireHumanLogin);
        when(webContext.get(AuthContext.DELEGATOR_ID_KEY)).thenReturn(null);

        activeHuman.userType = "api";
        assertThrows(ForbiddenException.class, impl::requireHumanLogin);
    }

    @Test
    void appliesSecurityHeadersAndMasksShareForkTokensInLogs() throws Exception {
        var interceptor = new SessionShareInterceptor();
        var request = mock(Request.class);
        when(request.path()).thenReturn("/api/session-shares/" + TOKEN + "/fork");
        var context = mock(WebContext.class);
        when(context.request()).thenReturn(request);
        var invocation = mock(Invocation.class);
        when(invocation.context()).thenReturn(context);
        when(invocation.proceed()).thenReturn(Response.text("ok"));

        var response = interceptor.intercept(invocation);
        assertEquals(Optional.of("no-store"), response.header("Cache-Control"));
        assertEquals(Optional.of("no-referrer"), response.header("Referrer-Policy"));
        assertEquals(Optional.of("noindex, nofollow, noarchive"), response.header("X-Robots-Tag"));
        assertEquals(Optional.of("nosniff"), response.header("X-Content-Type-Options"));

        var captured = new ActionLogMessage[1];
        LogAppender delegate = new LogAppender() {
            @Override
            public void append(ActionLogMessage message) {
                captured[0] = message;
            }

            @Override
            public void append(StatMessage message) {
            }
        };
        var appender = new SessionShareLogAppender(delegate);
        var logMsg = new ActionLogMessage();
        logMsg.context = Map.of("request_url", List.of("/api/session-shares/" + TOKEN + "/fork"));
        logMsg.errorMessage = "failed token=" + TOKEN;
        appender.append(logMsg);

        assertFalse(captured[0].context.get("request_url").getFirst().contains(TOKEN));
        assertTrue(captured[0].context.get("request_url").getFirst().contains("/api/session-shares/[redacted]/fork"));
        assertFalse(captured[0].errorMessage.contains(TOKEN));
    }

    @Test
    @SuppressFBWarnings("RFI_SET_ACCESSIBLE")
    void apiKeySessionCookieIsNotMarkedHumanAndRoutesRequireChatUsePermission() throws Exception {
        var previewMethod = SessionShareForkWebServiceImpl.class.getMethod("preview", String.class);
        var forkMethod = SessionShareForkWebServiceImpl.class.getMethod("fork", String.class, ForkSharedSessionRequest.class);
        assertArrayEquals(new String[]{PermissionCodes.CHAT_USE}, previewMethod.getAnnotation(PermissionsRequired.class).value());
        assertArrayEquals(new String[]{PermissionCodes.CHAT_USE}, forkMethod.getAnnotation(PermissionsRequired.class).value());

        var interceptor = new AuthInterceptor();
        var identity = mock(SessionIdentity.class);
        var userStore = mock(UserStore.class);
        var authenticator = mock(RequestAuthenticator.class);
        var field1 = AuthInterceptor.class.getDeclaredField("sessionIdentity");
        field1.setAccessible(true);
        field1.set(interceptor, identity);
        var field2 = AuthInterceptor.class.getDeclaredField("userStore");
        field2.setAccessible(true);
        field2.set(interceptor, userStore);
        var field3 = AuthInterceptor.class.getDeclaredField("requestAuthenticator");
        field3.setAccessible(true);
        field3.set(interceptor, authenticator);

        var apiKeyIdentity = new UserIdentity();
        apiKeyIdentity.userId = "u1";
        apiKeyIdentity.humanLogin = Boolean.FALSE;
        when(identity.getUserIdentityOrNull()).thenReturn(apiKeyIdentity);

        var request = mock(Request.class);
        when(request.path()).thenReturn("/api/session-shares/" + TOKEN + "/fork");
        when(request.header(any())).thenReturn(Optional.empty());
        var context = mock(WebContext.class);
        when(context.request()).thenReturn(request);
        var invocation = mock(Invocation.class);
        when(invocation.context()).thenReturn(context);
        when(invocation.proceed()).thenReturn(Response.text("ok"));

        interceptor.intercept(invocation);
        verify(context, never()).put(AuthContext.HUMAN_SESSION_KEY, Boolean.TRUE);
    }
}
