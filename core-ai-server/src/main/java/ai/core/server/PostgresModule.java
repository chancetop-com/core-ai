package ai.core.server;

import ai.core.server.apiuser.PgApiKeyRow;
import ai.core.server.pg.PgDocumentRow;
import ai.core.server.project.PgProjectCountRow;
import ai.core.server.project.PgProjectRow;
import ai.core.server.project.PgSubjectFileStatsRow;
import ai.core.server.session.context.PgSessionContextViewRow;
import ai.core.server.session.context.PgSessionLlmMessageRow;
import ai.core.server.session.context.PgSessionLongRow;
import ai.core.server.session.context.PgSessionTurnRow;
import ai.core.server.session.fork.PgSessionForkIdempotencyRow;
import ai.core.server.skill.PgSkillCountRow;
import ai.core.server.share.PgSessionShareRow;
import ai.core.server.speech.PgSpeechVoiceCountRow;
import ai.core.server.speech.PgSpeechVoiceRow;
import ai.core.server.user.PgUserIdRow;
import ai.core.server.user.PgUserRow;
import core.framework.module.Module;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.OptionalInt;

/**
 * Configures the shared PostgreSQL database before any module binds a PostgreSQL store. Dataset and
 * native stores share one database; each store owns its tables and SQL.
 *
 * @author stephen
 */
public class PostgresModule extends Module {
    private static final Logger LOGGER = LoggerFactory.getLogger(PostgresModule.class);

    @Override
    protected void initialize() {
        var url = requiredProperty("sys.db.url");
        var user = requiredProperty("sys.db.user");
        var password = requiredProperty("sys.db.password");
        db().url(url);
        db().user(user);
        db().password(password);
        var pool = mainPool(url, user, password);
        db().poolSize(pool.min, pool.max);
        bind(pool);
        // registered before trace and store startup checks so every later startup task sees the migrated schema
        onStartup(() -> PgSchemaMigrator.migrateMain(url, user, password));
        registerCoreViews();
        registerForYouViews();
        registerAgentViews();
        registerRuntimeViews();
        registerMessagingViews();
        registerSpeechViews();
        registerSkillTelemetryViews();
    }

    // one pod may only hold its share of the server's connections: a rolling update always adds a surge pod (#168)
    private MainDbPool mainPool(String url, String user, String password) {
        var min = intProperty("sys.db.pool.min", 5);
        var configuredMax = intProperty("sys.db.pool.max", 50);
        var max = clampedMax(url, user, password, configuredMax).orElse(configuredMax);
        return new MainDbPool(Math.min(min, max), max);
    }

    private OptionalInt clampedMax(String url, String user, String password, int configuredMax) {
        if (!poolBudgetEnabled()) return OptionalInt.empty();
        var maxConnections = DbPoolBudget.maxConnections(url, user, password);
        if (maxConnections.isEmpty()) return OptionalInt.empty();
        var replicas = intProperty("sys.trace.db.conn.budget.replicas", 2);
        var reserve = intProperty("sys.trace.db.conn.budget.reserve", 10);
        var share = DbPoolBudget.poolMax(configuredMax, maxConnections.getAsInt(), replicas, reserve, siblingPoolMax());
        if (share == configuredMax) {
            LOGGER.info("main pool keeps the configured max, max={}, maxConnections={}", configuredMax, maxConnections.getAsInt());
            return OptionalInt.of(configuredMax);
        }
        LOGGER.warn("main pool clamped to this pod's share of max_connections, configuredMax={}, max={}, replicas={}, reserve={}, maxConnections={}",
            configuredMax, share, replicas, reserve, maxConnections.getAsInt());
        return OptionalInt.of(share);
    }

    private boolean poolBudgetEnabled() {
        return !"false".equalsIgnoreCase(property("sys.db.pool.budget.enabled").orElse("true").strip());
    }

    // the trace pool is drawn from the same budget while it inherits the main database
    private int siblingPoolMax() {
        if (!property("sys.trace.db.url").orElse("").isBlank()) return 0;
        if ("false".equalsIgnoreCase(property("sys.trace.db.enabled").orElse("true").strip())) return 0;
        return intProperty("sys.trace.db.pool.max", 4);
    }

    private void registerCoreViews() {
        db().view(PgDocumentRow.class);
        db().view(PgSessionShareRow.class);
        db().view(ai.core.server.session.PgChatSessionRow.class);
        db().view(ai.core.server.session.PgChatSessionCountRow.class);
        db().view(ai.core.server.session.PgChatSessionMigrationLockRow.class);
        db().view(ai.core.server.session.PgChatSessionMigrationMarkerRow.class);
        db().view(ai.core.server.session.PgChatMessageRow.class);
        db().view(ai.core.server.session.PgChatMessageCountRow.class);
        db().view(ai.core.server.session.PgChatMessageSeqRow.class);
        db().view(ai.core.server.session.PgChatMessageMigrationLockRow.class);
        db().view(ai.core.server.session.PgChatMessageMigrationMarkerRow.class);
        db().view(PgSessionLongRow.class);
        db().view(PgSessionTurnRow.class);
        db().view(PgSessionLlmMessageRow.class);
        db().view(PgSessionContextViewRow.class);
        db().view(PgSessionForkIdempotencyRow.class);
        db().view(ai.core.server.file.PgFileRecordRow.class);
        db().view(ai.core.server.file.PgFileRecordCountRow.class);
        db().view(ai.core.server.file.PgFileRecordUserRow.class);
        db().view(ai.core.server.file.PgFileMigrationLockRow.class);
        db().view(ai.core.server.file.PgFileMigrationMarkerRow.class);
        db().view(ai.core.server.small.PgSmallMigrationLockRow.class);
        db().view(ai.core.server.small.PgSmallMigrationMarkerRow.class);
        db().view(PgApiKeyRow.class);
        db().view(PgProjectRow.class);
        db().view(PgProjectCountRow.class);
        db().view(PgSubjectFileStatsRow.class);
        db().view(PgSkillCountRow.class);
        db().view(ai.core.server.skill.PgSkillNameRow.class);
        db().view(PgUserRow.class);
        db().view(PgUserIdRow.class);
        db().view(ai.core.server.runtime.PgRuntimeSampleRow.class);
    }

    private void registerSpeechViews() {
        db().view(PgSpeechVoiceRow.class);
        db().view(PgSpeechVoiceCountRow.class);
    }

    private void registerSkillTelemetryViews() {
        db().view(ai.core.server.skill.telemetry.PgSkillRuntimeStatRow.class);
        db().view(ai.core.server.skill.telemetry.PgSkillPapercutRow.class);
    }

    private void registerForYouViews() {
        db().view(ai.core.server.web.foryou.PgForYouCountRow.class);
        // the desktop plugin registry list counts rows; a missing view fails every search with 500
        db().view(ai.core.server.plugin.PgPluginCountRow.class);
        db().view(PgStartupRow.class);
        // TraceDbCheck reads max_connections on the main database when the trace database is dedicated;
        // core-ng reports an unregistered view as java.lang.Error, which fails the startup (#168)
        db().view(PgSettingRow.class);
    }

    private void registerAgentViews() {
        db().view(ai.core.server.agent.PgAgentDefinitionRow.class);
        db().view(ai.core.server.agent.PgAgentSummaryRow.class);
        db().view(ai.core.server.agent.PgAgentCountRow.class);
        db().view(ai.core.server.agent.PgAgentMigrationLockRow.class);
        db().view(ai.core.server.agent.PgAgentMigrationMarkerRow.class);
        db().view(ai.core.server.comparison.PgAgentVersionRow.class);
        db().view(ai.core.server.comparison.PgAgentVersionCountRow.class);
        db().view(ai.core.server.comparison.PgAgentVersionMigrationLockRow.class);
        db().view(ai.core.server.comparison.PgAgentVersionMigrationMarkerRow.class);
        db().view(ai.core.server.schedule.PgAgentScheduleRow.class);
        db().view(ai.core.server.schedule.PgAgentScheduleMigrationLockRow.class);
        db().view(ai.core.server.schedule.PgAgentScheduleMigrationMarkerRow.class);
        db().view(ai.core.server.schedule.PgSessionScheduleRow.class);
        db().view(ai.core.server.schedule.PgSessionScheduleCountRow.class);
        db().view(ai.core.server.schedule.PgSessionScheduleMigrationLockRow.class);
        db().view(ai.core.server.schedule.PgSessionScheduleMigrationMarkerRow.class);
        db().view(ai.core.server.task.PgBackgroundTaskRow.class);
        db().view(ai.core.server.task.PgBackgroundTaskMigrationLockRow.class);
        db().view(ai.core.server.task.PgBackgroundTaskMigrationMarkerRow.class);
        db().view(ai.core.server.asynctask.PgAsyncTaskRow.class);
        db().view(ai.core.server.asynctask.PgAsyncTaskMigrationLockRow.class);
        db().view(ai.core.server.asynctask.PgAsyncTaskMigrationMarkerRow.class);
        db().view(ai.core.server.asynctask.PgServerBackgroundTaskRow.class);
        registerEvaluationViews();
    }

    private void registerRuntimeViews() {
        db().view(ai.core.server.notification.PgNotificationRow.class);
        db().view(ai.core.server.notification.PgNotificationCountRow.class);
        db().view(ai.core.server.notification.PgNotificationMigrationLockRow.class);
        db().view(ai.core.server.notification.PgNotificationMigrationMarkerRow.class);
        db().view(ai.core.server.costalert.PgCostAlertRuleRow.class);
        db().view(ai.core.server.costalert.PgCostAlertEventRow.class);
        db().view(ai.core.server.costalert.PgCostAlertMigrationLockRow.class);
        db().view(ai.core.server.costalert.PgCostAlertMigrationMarkerRow.class);
        db().view(ai.core.server.sandbox.snapshot.PgSandboxSnapshotRow.class);
        db().view(ai.core.server.sandbox.snapshot.PgSandboxEpochRow.class);
        db().view(ai.core.server.sandbox.snapshot.PgSandboxSnapshotMigrationLockRow.class);
        db().view(ai.core.server.sandbox.snapshot.PgSandboxSnapshotMigrationMarkerRow.class);
        registerMediaJobViews();
        db().view(ai.core.server.hub.PgHubCallRow.class);
        db().view(ai.core.server.hub.PgHubCallCountRow.class);
        db().view(ai.core.server.hub.PgHubCallMigrationLockRow.class);
        db().view(ai.core.server.hub.PgHubCallMigrationMarkerRow.class);
        db().view(ai.core.server.run.PgAgentRunRow.class);
        db().view(ai.core.server.run.PgAgentRunCountRow.class);
        db().view(ai.core.server.run.PgAgentRunMigrationLockRow.class);
        db().view(ai.core.server.run.PgAgentRunMigrationMarkerRow.class);
        db().view(ai.core.server.memory.PgAgentMemoryRow.class);
        db().view(ai.core.server.memory.PgAgentMemoryAgentRow.class);
        db().view(ai.core.server.memory.PgAgentMemoryCursorRow.class);
        db().view(ai.core.server.memory.PgAgentMemoryMigrationLockRow.class);
        db().view(ai.core.server.memory.PgAgentMemoryMigrationMarkerRow.class);
        db().view(ai.core.server.memory.experiment.PgMemoryExperimentConfigRow.class);
        db().view(ai.core.server.memory.experiment.PgMemoryExperimentRunRow.class);
        db().view(ai.core.server.memory.experiment.PgMemoryExperimentCountRow.class);
        db().view(ai.core.server.comparison.PgAgentComparisonRow.class);
        db().view(ai.core.server.comparison.PgComparisonVoteRow.class);
        db().view(ai.core.server.comparison.PgComparisonVoteCountRow.class);
        db().view(ai.core.server.comparison.PgComparisonMigrationLockRow.class);
        db().view(ai.core.server.comparison.PgComparisonMigrationMarkerRow.class);
        registerWorkflowViews();
        registerReplayViews();
        load(new TraceDbModule());
    }

    private void registerMediaJobViews() {
        db().view(ai.core.server.gateway.PgMediaJobRow.class);
        db().view(ai.core.server.gateway.PgMediaJobCountRow.class);
        db().view(ai.core.server.gateway.PgMediaUsageBucketRow.class);
        db().view(ai.core.server.gateway.PgMediaModelUsageRow.class);
        db().view(ai.core.server.gateway.PgMediaJobMigrationLockRow.class);
        db().view(ai.core.server.gateway.PgMediaJobMigrationMarkerRow.class);
    }

    private void registerEvaluationViews() {
        db().view(ai.core.server.evaluation.store.PgEvaluationRow.class);
        db().view(ai.core.server.evaluation.store.PgDatasetRevisionRow.class);
        db().view(ai.core.server.evaluation.store.PgEvalCaseRow.class);
        db().view(ai.core.server.evaluation.store.PgGraderSuiteRow.class);
        db().view(ai.core.server.evaluation.store.PgSpecRow.class);
        db().view(ai.core.server.evaluation.store.PgSnapshotRow.class);
        db().view(ai.core.server.evaluation.store.PgRunRow.class);
        db().view(ai.core.server.evaluation.store.PgTrialRow.class);
        db().view(ai.core.server.evaluation.store.PgTrialTurnRow.class);
        db().view(ai.core.server.evaluation.store.PgGradingRow.class);
        db().view(ai.core.server.evaluation.store.PgAttemptRow.class);
        db().view(ai.core.server.evaluation.store.PgBaselineRow.class);
        db().view(ai.core.server.evaluation.store.PgEvalCountRow.class);
        db().view(ai.core.server.evaluation.store.PgEvalNextRow.class);
    }

    private void registerMessagingViews() {
        db().view(ai.core.server.sandbox.PgSandboxBindingRow.class);
        db().view(ai.core.server.sandbox.PgSandboxBindingDetailRow.class);
        db().view(ai.core.server.sandbox.admin.PgSandboxEventRow.class);
        db().view(ai.core.server.sandbox.admin.PgSandboxEventCountRow.class);
        db().view(ai.core.server.sandbox.admin.PgSandboxEventGroupCountRow.class);
        db().view(ai.core.server.session.PgSessionActivityRow.class);
        db().view(ai.core.server.a2a.PgA2ATaskRow.class);
        db().view(ai.core.server.state.PgStateCheckRow.class);
        db().view(ai.core.server.messaging.PgLeaseOwnerRow.class);
        db().view(ai.core.server.messaging.PgLeaseCountRow.class);
        db().view(ai.core.server.messaging.PgPodAddressRow.class);
        db().view(ai.core.server.conversation.PgConversationRequestRow.class);
    }

    private void registerWorkflowViews() {
        db().view(ai.core.server.workflow.PgWorkflowDefinitionRow.class);
        db().view(ai.core.server.workflow.PgWorkflowDefinitionCountRow.class);
        db().view(ai.core.server.workflow.PgWorkflowVersionRow.class);
        db().view(ai.core.server.workflow.PgWorkflowRunRow.class);
        db().view(ai.core.server.workflow.PgWorkflowRunCountRow.class);
        db().view(ai.core.server.workflow.PgWorkflowNodeRunRow.class);
        db().view(ai.core.server.workflow.PgWorkflowMigrationLockRow.class);
        db().view(ai.core.server.workflow.PgWorkflowMigrationMarkerRow.class);
    }

    private void registerReplayViews() {
        db().view(ai.core.server.replay.PgReplayExperimentRow.class);
        db().view(ai.core.server.replay.PgReplayExperimentCountRow.class);
        db().view(ai.core.server.replay.PgReplayRunRow.class);
        db().view(ai.core.server.replay.PgReplayMigrationLockRow.class);
        db().view(ai.core.server.replay.PgReplayMigrationMarkerRow.class);
    }

    private int intProperty(String key, int defaultValue) {
        var value = property(key).orElse(null);
        if (value == null || value.isBlank()) return defaultValue;
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}










