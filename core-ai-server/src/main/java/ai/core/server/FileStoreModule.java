package ai.core.server;

import ai.core.server.file.FileRecordStore;
import ai.core.server.file.PgFileRecordStore;
import core.framework.module.Module;

/**
 * Binds file metadata before ProjectAttributionModule, which injects it into ProjectAttributionStore.
 *
 * @author stephen
 */
public class FileStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(FileRecordStore.class, bind(PgFileRecordStore.class));
    }
}
