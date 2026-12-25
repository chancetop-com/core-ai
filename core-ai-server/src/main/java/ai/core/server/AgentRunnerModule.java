package ai.core.server;

import ai.core.api.server.AgentRunWebService;
import ai.core.api.server.AgentScheduleWebService;
import ai.core.server.run.AgentRunBuilder;
import ai.core.server.run.AgentRunCanceller;
import ai.core.server.run.AgentRunExecutionCore;
import ai.core.server.run.AgentRunIdempotencyCleanupJob;
import ai.core.server.run.AgentRunIdempotencyService;
import ai.core.server.run.AgentRunService;
import ai.core.server.run.AgentRunTracer;
import ai.core.server.run.AgentRunner;
import ai.core.server.run.RunCompletionRegistry;
import ai.core.server.run.RunHarnessCounters;
import ai.core.server.schedule.AgentScheduleService;
import ai.core.server.schedule.AgentScheduler;
import ai.core.server.schedule.AgentSchedulerJob;
import ai.core.server.web.AgentRunWebServiceImpl;
import ai.core.server.web.AgentScheduleWebServiceImpl;
import core.framework.module.Module;

import java.time.Duration;

/**
 * @author stephen
 */
public class AgentRunnerModule extends Module {

    @Override
    protected void initialize() {
        bindServices();
        bindScheduledJobs();
        bindWebServices();
        log().maskFields("input", "output", "idempotency_key", "runtime_variables", "attachments", "rubric", "run_nonce",
                "token", "auth_url", "approval_token");
    }

    private void bindServices() {
        bind(RunCompletionRegistry.class);
        bind(RunHarnessCounters.class);
        bind(AgentRunIdempotencyService.class);
        bind(AgentRunTracer.class);
        bind(AgentRunBuilder.class);
        bind(AgentRunExecutionCore.class);
        onShutdown(bean(AgentRunExecutionCore.class)::shutdown);
        bind(AgentRunCanceller.class);
        bind(AgentRunner.class);
        onShutdown(bean(AgentRunner.class)::shutdown);
        bind(AgentRunService.class);
        bind(AgentScheduler.class);
        bind(AgentScheduleService.class);
    }

    private void bindScheduledJobs() {
        schedule().fixedRate("agent-run-idempotency-cleanup", bind(AgentRunIdempotencyCleanupJob.class), Duration.ofHours(1));
        schedule().fixedRate("agent-scheduler", bind(AgentSchedulerJob.class), Duration.ofMinutes(1));
    }

    private void bindWebServices() {
        api().service(AgentRunWebService.class, bind(AgentRunWebServiceImpl.class));
        api().service(AgentScheduleWebService.class, bind(AgentScheduleWebServiceImpl.class));
    }

}
