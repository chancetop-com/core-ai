package ai.core.server;

import ai.core.api.server.DatasetWebService;
import ai.core.server.dataset.DatasetRecordService;
import ai.core.server.dataset.DatasetService;
import ai.core.server.dataset.store.DatasetMetaStore;
import ai.core.server.dataset.store.DatasetRecordStore;
import ai.core.server.dataset.store.DatasetSqlExecutor;
import ai.core.server.dataset.store.DatasetViewManager;
import ai.core.server.dataset.store.DatasetViewReconciler;
import ai.core.server.dataset.store.PgBoolRow;
import ai.core.server.dataset.store.PgCountRow;
import ai.core.server.dataset.store.PgDatasetMetaStore;
import ai.core.server.dataset.store.PgDatasetRecordRow;
import ai.core.server.dataset.store.PgDatasetRow;
import ai.core.server.dataset.store.PgDatasetViewRow;
import ai.core.server.dataset.store.PgDdl;
import ai.core.server.dataset.store.PgIdRow;
import ai.core.server.dataset.store.PgJsonRow;
import ai.core.server.dataset.store.PgSizeRow;
import ai.core.server.dataset.store.PostgresDatasetRecordStore;
import ai.core.server.web.DatasetWebServiceImpl;
import core.framework.module.Module;

import java.time.Duration;

/**
 * Dataset metadata and records live in the same PostgreSQL database/transaction, so a schema change and
 * its view rebuild cannot diverge.
 *
 * <p>All store properties are read up front because core-ng rejects properties that are never read.
 *
 * @author stephen
 */
public class DatasetModule extends Module {
    @Override
    protected void initialize() {
        var dbUrl = property("sys.db.url").orElse(null);
        var dbUser = property("sys.db.user").orElse(null);
        var dbPassword = property("sys.db.password").orElse(null);
        var sqlExecutorEnabled = Boolean.parseBoolean(property("sys.dataset.sqlExecutor.enabled").orElse("false"));
        var sqlExecutorUser = property("sys.dataset.sqlExecutor.user").orElse(null);
        var sqlExecutorPassword = property("sys.dataset.sqlExecutor.password").orElse(null);
        bindPostgres(dbUrl, dbUser, dbPassword, sqlExecutorEnabled, sqlExecutorUser, sqlExecutorPassword);
        bind(DatasetService.class);
        bind(DatasetRecordService.class);
        api().service(DatasetWebService.class, bind(DatasetWebServiceImpl.class));
    }

    private void bindPostgres(String url, String user, String password, boolean sqlExecutorEnabled,
                              String sqlExecutorUser, String sqlExecutorPassword) {
        configureDatasetViews();
        bind(PgDdl.class, new PgDdl(url, user, password));
        bind(DatasetViewManager.class);
        bind(DatasetMetaStore.class, bind(PgDatasetMetaStore.class));
        bind(DatasetRecordStore.class, bind(PostgresDatasetRecordStore.class));
        var reconciler = bind(DatasetViewReconciler.class);
        onStartup(reconciler::reconcile);
        schedule().fixedRate("dataset-view-reconcile", reconciler, Duration.ofHours(24));
        if (sqlExecutorEnabled) {
            if (sqlExecutorUser == null || sqlExecutorPassword == null) {
                throw new Error("sys.dataset.sqlExecutor.user/password are required when the sql executor is enabled");
            }
            var executor = new DatasetSqlExecutor(url, user, password, sqlExecutorUser, sqlExecutorPassword);
            bind(DatasetSqlExecutor.class, executor);
            onStartup(executor::initialize);
        }
    }

    private void configureDatasetViews() {
        db().view(PgDatasetRecordRow.class);
        db().view(PgIdRow.class);
        db().view(PgJsonRow.class);
        db().view(PgCountRow.class);
        db().view(PgDatasetViewRow.class);
        db().view(PgDatasetRow.class);
        db().view(PgSizeRow.class);
        db().view(PgBoolRow.class);
    }
}
