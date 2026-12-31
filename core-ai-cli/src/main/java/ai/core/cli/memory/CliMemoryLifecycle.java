package ai.core.cli.memory;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.CompletionRequest;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thin {@link AbstractLifecycle} adapter that delegates agent lifecycle hooks
 * to {@link MemoryTriggerService} for memory extraction triggering.
 *
 * <p>Registers memory tools (KnowledgeLogTool, ExtractionCursorTool) on the main
 * agent during {@code afterAgentBuild}, so forked extraction agents inherit them.
 *
 * <p>Intended usage:
 * <pre>{@code
 *   var service = MemoryTriggerService.getInstance(workspace);
 *   builder.addAgentLifecycle(new CliMemoryLifecycle(service, dailyLogsEnabled));
 *   // afterAgentBuild calls service.init(agent) and registers memory tools
 * }</pre>
 */
public class CliMemoryLifecycle extends AbstractLifecycle {

    private final MemoryTriggerService service;
    private final boolean dailyLogsEnabled;
    private Agent agent;

    public CliMemoryLifecycle(MemoryTriggerService service, boolean dailyLogsEnabled) {
        this.service = service;
        this.dailyLogsEnabled = dailyLogsEnabled;
    }

    @Override
    public boolean inheritInSubagent() {
        return false;
    }

    @Override
    public void afterAgentBuild(Agent agent) {
        this.agent = agent;
        service.setDailyLogsEnabled(dailyLogsEnabled);
        service.init(agent);
        var tools = new ArrayList<>(service.buildMemoryTools(agent));
        tools.add(ExtractMemoryNowTool.builder().service(service).sourceAgent(agent).build());
        agent.addTools(tools);
    }

    @Override
    public void beforeAgentRun(AtomicReference<String> query, ExecutionContext executionContext) {
        service.onAgentStart(agent);
        service.onUserActivity(agent);
        service.reconcileLoadedMemory(agent);
        service.refreshMemoryIfDue(agent);
    }

    @Override
    public void beforeModel(CompletionRequest request, ExecutionContext executionContext) {
        service.onModelRequest(agent);
    }

    @Override
    public void afterAgentRun(String query, AtomicReference<String> result, ExecutionContext executionContext) {
        service.onAgentEnd(agent);
        service.onTurnComplete(agent);
    }
}
