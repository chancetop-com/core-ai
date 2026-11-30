package ai.core.server.web.auth;

import ai.core.server.user.UserStore;
import core.framework.web.Request;
import core.framework.web.exception.UnauthorizedException;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequestAuthenticatorTest {
    @Test
    void apiKeyAuthorizationMapsAnthropicHeaderToBearer() {
        var request = mock(Request.class);
        when(request.header("Authorization")).thenReturn(Optional.empty());
        when(request.header("x-api-key")).thenReturn(Optional.of(" coreai_gateway_key "));

        assertEquals("Bearer coreai_gateway_key", RequestAuthenticator.apiKeyAuthorization(request));
    }

    @Test
    void apiKeyAuthorizationNeverOverridesAnExistingAuthorizationHeader() {
        var request = mock(Request.class);
        when(request.header("Authorization")).thenReturn(Optional.of("Bearer coreai_session_key"));
        when(request.header("x-api-key")).thenReturn(Optional.of("coreai_gateway_key"));

        assertNull(RequestAuthenticator.apiKeyAuthorization(request));
    }

    @Test
    void legacyApiKeyLookupMatchesStringOnlyPartialIndex() {
        var users = mock(UserStore.class);
        var request = mock(Request.class);
        when(request.header("X-Auth-Request-Email")).thenReturn(Optional.empty());
        when(request.header("Authorization")).thenReturn(Optional.of("Bearer coreai_legacy-test-key"));
        when(users.findByApiKey("coreai_legacy-test-key")).thenReturn(Optional.empty());

        var authenticator = new RequestAuthenticator();
        authenticator.userStore = users;

        assertThrows(UnauthorizedException.class, () -> authenticator.authenticate(request));
        verify(users).findByApiKey("coreai_legacy-test-key");
    }
}
