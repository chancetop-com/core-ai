package ai.core.server;

import ai.core.server.sandbox.snapshot.PgSandboxEpochStore;
import ai.core.server.sandbox.snapshot.PgSandboxSnapshotStore;
import ai.core.server.sandbox.snapshot.SandboxEpochStore;
import ai.core.server.sandbox.snapshot.SandboxSnapshotStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class SandboxSnapshotStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(SandboxSnapshotStore.class, bind(PgSandboxSnapshotStore.class));
        bind(SandboxEpochStore.class, bind(PgSandboxEpochStore.class));
    }
}
