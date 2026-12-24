package ai.core.server.web.auth;

import ai.core.server.channel.ChannelConfigStore;
import ai.core.server.user.UserStore;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.web.session.SessionIdentity;
import core.framework.inject.Inject;
import core.framework.web.Interceptor;
import core.framework.web.Invocation;
import core.framework.web.Request;
import core.framework.web.Response;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.UnauthorizedException;

/**
 * @author stephen
 */
public class AuthInterceptor implements Interceptor {
    private static final String API_USERS_PREFIX = "/api/api-users";
    private static final String ADMIN_API_USERS_PREFIX = "/api/admin/api-users";
    private static final String SANDBOX_HUB_PREFIX = "/api/sandbox-hub";
    private static final String USER_TYPE_API = "api";

    public static boolean isPublicPath(String path) {
        return "/api/auth/register".equals(path) || "/api/auth/login".equals(path)
                || path.startsWith("/api/public/otel/")
                || path.startsWith("/api/public/artifacts/")
                || path.startsWith("/api/public/session-shares/")
                || path.startsWith("/api/ingest/")
                || path.startsWith("/api/capabilities")
                || path.startsWith("/api/webhook-triggers/")
                || path.startsWith("/api/weclaw/");
    }

    public static boolean isAnonymousChannelPath(String path, ChannelConfigStore channelConfigStore) {
        return path.startsWith("/api/channels/") && channelAllowsAnonymous(path, channelConfigStore);
    }

    public static String extractChannelId(String path) {
        // path format: /api/channels/:channelId
        int start = "/api/channels/".length();
        if (start >= path.length()) return null;
        int end = path.indexOf('/', start);
        return end < 0 ? path.substring(start) : path.substring(start, end);
    }

    private static boolean channelAllowsAnonymous(String path, ChannelConfigStore channelConfigStore) {
        var channelId = extractChannelId(path);
        if (channelId == null) return false;
        var channel = channelConfigStore.load(channelId);
        return channel != null && Boolean.FALSE.equals(channel.requireAuth);
    }

    @Inject
    RequestAuthenticator requestAuthenticator;

    @Inject
    ChannelConfigStore channelConfigStore;

    @Inject
    UserStore userStore;

    @Inject
    SessionIdentity sessionIdentity;

    @Inject
    SandboxService sandboxService;

    @Inject
    SubUserDelegationResolver delegationResolver;

    @Override
    public Response intercept(Invocation invocation) throws Exception {
        var request = invocation.context().request();
        var path = request.path();

        if (!path.startsWith("/api/")) {
            return invocation.proceed();
        }

        if (isPublicPath(path) || isAnonymousChannelPath(path, channelConfigStore)) {
            return invocation.proceed();
        }

        if (path.startsWith(SANDBOX_HUB_PREFIX)) {
            return interceptSandboxHub(invocation);
        }

        // a sandbox session token is scoped to the sandbox hub: it must never authenticate any
        // other route, and it must never be mistaken for a user credential
        if (RequestAuthenticator.carriesSandboxSessionToken(request)) {
            throw new UnauthorizedException("sandbox session token is only valid on " + SANDBOX_HUB_PREFIX);
        }

        if (path.startsWith(API_USERS_PREFIX)) {
            return interceptApiUsers(invocation);
        }

        // 1. session identity first (browser web login, stored in Redis when configured)
        var identity = sessionIdentity.getUserIdentityOrNull();
        if (identity != null) {
            SubUserDelegationResolver.rejectHeaderIfPresent(request);
            invocation.context().put(AuthContext.USER_ID_KEY, identity.userId);
            if (Boolean.TRUE.equals(identity.humanLogin)) {
                invocation.context().put(AuthContext.HUMAN_SESSION_KEY, Boolean.TRUE);
            }
            return invocation.proceed();
        }

        // 2. bearer api key fallback (CLI / api users / non-cookie clients); gateway routes also
        // accept the Anthropic protocol's x-api-key header as that bearer credential
        authenticateBearerOrHeader(invocation, request, path);
        if (path.startsWith(ADMIN_API_USERS_PREFIX)) {
            requireAdmin(AuthContext.userId(invocation.context()));
        }
        return invocation.proceed();
    }

    private void authenticateBearerOrHeader(Invocation invocation, Request request, String path) {
        var gatewayAuthorization = path.startsWith("/api/gateway/") ? RequestAuthenticator.apiKeyAuthorization(request) : null;
        var apiKeyResult = gatewayAuthorization == null
                ? requestAuthenticator.authenticateFromApiKeyRecord(request)
                : requestAuthenticator.authenticateFromApiKeyRecord(request, gatewayAuthorization);
        if (apiKeyResult != null) {
            SubUserDelegationResolver.requireDelegableSurface(path, request);
            SubUserDelegationResolver.apply(invocation.context(), delegationResolver.resolve(request, apiKeyResult));
            return;
        }
        SubUserDelegationResolver.rejectHeaderIfPresent(request);
        var userId = gatewayAuthorization == null
                ? requestAuthenticator.authenticate(request)
                : requestAuthenticator.authenticate(request, gatewayAuthorization);
        invocation.context().put(AuthContext.USER_ID_KEY, userId);
        boolean ssoHumanLogin = request.header("X-Auth-Request-Email").filter(v -> !v.isBlank()).isPresent();
        if (ssoHumanLogin) {
            invocation.context().put(AuthContext.HUMAN_SESSION_KEY, Boolean.TRUE);
        }
        var user = userStore.get(userId).orElse(null);
        if (user != null && !USER_TYPE_API.equals(user.userType)) {
            sessionIdentity.setLoginSession(userId, ssoHumanLogin);
        }
    }

    /**
     * The sandbox hub accepts one credential only: the session token the sandbox runtime replays
     * for the sandbox it belongs to. A user key, browser session or management key is rejected —
     * those capabilities already exist on the user-facing APIs.
     */
    private Response interceptSandboxHub(Invocation invocation) throws Exception {
        var principal = requestAuthenticator.authenticateSandboxSession(invocation.context().request());
        if (principal == null) {
            throw new ForbiddenException("sandbox session token required");
        }
        if (!sandboxService.isBound(principal.sessionId(), principal.sandboxId())) {
            throw new UnauthorizedException("sandbox is no longer bound to the session");
        }
        invocation.context().put(AuthContext.SANDBOX_PRINCIPAL_KEY, principal);
        return invocation.proceed();
    }

    private Response interceptApiUsers(Invocation invocation) throws Exception {
        var result = requestAuthenticator.authenticateFromApiKeyRecord(invocation.context().request());
        if (result == null || !"manage".equals(result.scope())) {
            throw new ForbiddenException("management key required");
        }
        SubUserDelegationResolver.rejectHeaderOnManagementSurface(invocation.context().request());
        invocation.context().put(AuthContext.USER_ID_KEY, result.userId());
        invocation.context().put(AuthContext.KEY_ID_KEY, result.keyId());
        return invocation.proceed();
    }

    private void requireAdmin(String userId) {
        var user = userStore.get(userId)
                .orElseThrow(() -> new ForbiddenException("admin required"));
        if (!"admin".equals(user.role)) {
            throw new ForbiddenException("admin required");
        }
    }
}
