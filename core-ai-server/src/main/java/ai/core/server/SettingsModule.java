package ai.core.server;

import ai.core.server.apiuser.PermissionService;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.rbac.RoleRegistry;
import ai.core.server.settings.PgSystemSettingsStore;
import ai.core.server.settings.SandboxSnapshotSettingsService;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.settings.SystemSettingsStore;
import ai.core.server.settings.TraceArchiveSettings;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class SettingsModule extends Module {
    @Override
    protected void initialize() {
        bindGatewaySecretProtector();
        bindSystemSettingsStore();
        bind(TraceArchiveSettings.class);
        bind(SystemSettingsService.class);
        bind(RoleRegistry.class);
        bind(PermissionService.class);
        bind(SandboxSnapshotSettingsService.class);
    }

    private void bindSystemSettingsStore() {
        bind(SystemSettingsStore.class, bind(PgSystemSettingsStore.class));
    }

    private void bindGatewaySecretProtector() {
        var secret = property("sys.gateway.secret.key").map(String::trim).filter(key -> !key.isBlank()).orElse(null);
        var legacy = property("sys.gateway.legacy.secret").map(String::trim).filter(key -> !key.isBlank()).orElse(null);
        bind(secret == null ? new GatewaySecretProtector(legacy) : new GatewaySecretProtector(secret, legacy));
    }
}
