package ai.core.server;

import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.user.PgUserStore;
import ai.core.server.user.UserStore;
import core.framework.module.Module;

/**
 * Binds the user store and the quota on top of it before the modules that inject them (settings, gateway, auth,
 * api users, project). The quota reads the traces, so this loads after TraceStoreModule.
 *
 * @author stephen
 */
public class UserStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(UserStore.class, bind(PgUserStore.class));
        bind(ApiUserQuotaService.class);
    }
}
