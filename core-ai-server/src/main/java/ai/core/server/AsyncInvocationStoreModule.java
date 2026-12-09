package ai.core.server;

import ai.core.server.async.AsyncInboxStore;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.async.AsyncKafkaControlStore;
import ai.core.server.async.AsyncKafkaPodStore;
import ai.core.server.async.AsyncOutboxStore;
import ai.core.server.async.AsyncTransactionRunner;
import ai.core.server.async.PgAsyncCountRow;
import ai.core.server.async.PgAsyncInboxRow;
import ai.core.server.async.PgAsyncInboxStore;
import ai.core.server.async.PgAsyncInvocationRow;
import ai.core.server.async.PgAsyncInvocationStore;
import ai.core.server.async.PgAsyncKafkaControlRow;
import ai.core.server.async.PgAsyncKafkaControlStore;
import ai.core.server.async.PgAsyncKafkaPodRow;
import ai.core.server.async.PgAsyncKafkaPodStore;
import ai.core.server.async.PgAsyncOutboxRow;
import ai.core.server.async.PgAsyncOutboxStore;
import ai.core.server.async.PgAsyncStringRow;
import ai.core.server.async.PgAsyncTransactionRunner;
import core.framework.module.Module;

/**
 * Registers PostgreSQL views and store bindings for durable asynchronous invocations and Kafka
 * control tables.
 *
 * @author xander
 */
public class AsyncInvocationStoreModule extends Module {
    @Override
    protected void initialize() {
        db().view(PgAsyncInvocationRow.class);
        db().view(PgAsyncCountRow.class);
        db().view(PgAsyncStringRow.class);
        db().view(PgAsyncOutboxRow.class);
        db().view(PgAsyncKafkaControlRow.class);
        db().view(PgAsyncKafkaPodRow.class);
        db().view(PgAsyncInboxRow.class);
        bind(AsyncTransactionRunner.class, bind(PgAsyncTransactionRunner.class));
        bind(AsyncInvocationStore.class, bind(PgAsyncInvocationStore.class));
        bind(AsyncOutboxStore.class, bind(PgAsyncOutboxStore.class));
        bind(AsyncKafkaControlStore.class, bind(PgAsyncKafkaControlStore.class));
        bind(AsyncKafkaPodStore.class, bind(PgAsyncKafkaPodStore.class));
        bind(AsyncInboxStore.class, bind(PgAsyncInboxStore.class));
    }
}
