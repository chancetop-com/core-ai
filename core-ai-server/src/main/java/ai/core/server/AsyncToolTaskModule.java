package ai.core.server;

import ai.core.server.asynctask.AsyncToolTaskPollJob;
import ai.core.server.asynctask.AsyncToolTaskService;
import ai.core.persistence.PersistenceProvider;
import ai.core.server.asynctask.PgAsyncTaskPersistence;
import ai.core.server.asynctask.PgServerBackgroundTaskStore;
import ai.core.server.sandbox.SandboxClient;
import ai.core.tool.ToolExecutor;
import ai.core.tool.wait.TaskAwaitCoordinator;
import core.framework.module.Module;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;

/**
 * Long-running tool calls (pending/poll): persisted registry, server-side refresh, session notification.
 * Loads after ToolRegistryModule (tool catalogue for poll dispatch) and before SessionModule, whose
 * context builders attach the manager to every execution context.
 *
 * @author stephen
 */
public class AsyncToolTaskModule extends Module {
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncToolTaskModule.class);

    @Override
    protected void initialize() {
        var pollSeconds = property("sys.asyncTask.pollSeconds").map(Integer::parseInt).orElse(10);
        // Touch & apply long-running sandbox job configuration (D1, D2, D4, M-1, M-5)
        var longJobEnabled = !"false".equalsIgnoreCase(property("sys.sandbox.longJob.enabled").orElse("true"));
        var longJobMaxTimeoutMs = property("sys.sandbox.longJob.maxTimeoutMs").map(Long::parseLong).orElse(7_200_000L);
        SandboxClient.configureLongJobPolicy(longJobEnabled, longJobMaxTimeoutMs);
        var autoResume = "true".equalsIgnoreCase(property("sys.sandbox.longJob.autoResume.enabled").orElse("false"));
        var maxSandboxWaitMs = property("sys.tasks.wait.maxSandboxMs").map(Long::parseLong)
                .orElse(TaskAwaitCoordinator.DEFAULT_MAX_SANDBOX_WAIT_MS);
        var maxManagedWaitMs = property("sys.tasks.wait.maxManagedMs").map(Long::parseLong)
                .orElse(TaskAwaitCoordinator.DEFAULT_MAX_MANAGED_WAIT_MS);
        TaskAwaitCoordinator.configure(maxManagedWaitMs, maxSandboxWaitMs);
        ToolExecutor.setSleepPollListener((sessionId, activeJobIds, sleepSeconds, timedOut) ->
                LOGGER.info("sandbox.job.sleep_poll_detected sessionId={}, jobIds={}, sleepSeconds={}, timedOut={}",
                        sessionId, activeJobIds, sleepSeconds, timedOut));

        bind(PersistenceProvider.class, bind(PgAsyncTaskPersistence.class));
        var store = bind(PgServerBackgroundTaskStore.class);
        var service = bind(AsyncToolTaskService.class);
        service.setBackgroundTaskStore(store);
        service.setAutoResumeEnabled(autoResume);
        onStartup(store::markPodOpenTasksLost);
        schedule().fixedRate("async-tool-task-poll", bind(AsyncToolTaskPollJob.class), Duration.ofSeconds(pollSeconds));
    }
}

