package ai.core.server.share;

import ai.core.api.server.share.ForkSharedSessionRequest;
import ai.core.api.server.share.ForkSharedSessionResponse;
import ai.core.api.server.share.SessionShareForkWebService;
import ai.core.api.server.share.ShareForkPreviewResponse;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.user.UserStore;
import ai.core.server.web.auth.AuthContext;
import ai.core.server.web.session.SessionIdentity;
import core.framework.inject.Inject;
import core.framework.web.WebContext;
import core.framework.web.exception.ForbiddenException;

/**
 * Authenticated web service for cross-user session share forking; enforces a real human browser
 * login session and rejects API keys or delegated sub-user calls.
 *
 * @author xander
 */
public class SessionShareForkWebServiceImpl implements SessionShareForkWebService {
    private static final String USER_TYPE_API = "api";

    @Inject
    WebContext webContext;
    @Inject
    SessionIdentity sessionIdentity;
    @Inject
    UserStore userStore;
    @Inject
    SessionShareForkService shareForkService;

    @Override
    @PermissionsRequired(PermissionCodes.CHAT_USE)
    public ShareForkPreviewResponse preview(String token) {
        var userId = requireHumanLogin();
        return shareForkService.preview(token, userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.CHAT_USE)
    public ForkSharedSessionResponse fork(String token, ForkSharedSessionRequest request) {
        var userId = requireHumanLogin();
        var idempotencyKey = webContext.request().header("Idempotency-Key").orElse(null);
        return shareForkService.fork(token, userId, idempotencyKey, request);
    }

    String requireHumanLogin() {
        if (!AuthContext.isHumanSession(webContext)
                || AuthContext.keyId(webContext) != null
                || AuthContext.delegatorUserId(webContext) != null) {
            throw new ForbiddenException("human login session is required to fork a shared conversation");
        }
        var identity = sessionIdentity.getUserIdentity();
        var user = userStore.get(identity.userId).orElse(null);
        if (user == null || !"active".equals(user.status) || USER_TYPE_API.equals(user.userType)) {
            throw new ForbiddenException("active user account is required to fork a shared conversation");
        }
        return identity.userId;
    }
}
