package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.MaxTurnsExceededException;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.sandbox.Sandbox;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.DefinitionType;
import ai.core.server.sandbox.SandboxService;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AgentRunExecutionCore}.
 *
 * @author xander
 */
class AgentRunExecutionCoreTest {
    @Test
    void executesLlmCallWithoutCreatingSandbox() {
        var core = core();
        var def = definition(DefinitionType.LLM_CALL);
        var run = run("run-llm");
        var att = new LLMCallRequest.Attachment();
        att.type = LLMCallRequest.AttachmentType.IMAGE;
        att.url = "https://example.com/a.png";
        when(core.tracer.runLLMCallWithTrace(eq(run), eq(def), eq(null), eq(core.llmCallExecutor), eq(List.of(att)), eq(90)))
                .thenReturn(new LLMCallExecutor.Result("llm output", "gpt-5", 12, 34));
        when(core.builder.buildLLMCallTranscript(any(), any(), any())).thenReturn(List.of());

        try {
            var outcome = core.execute(new AgentRunExecutionCore.ExecutionRequest(run, def, List.of(att), 90, () -> false));
            assertEquals(AgentRunExecutionCore.Status.SUCCEEDED, outcome.status());
            assertEquals("llm output", outcome.output());
            assertEquals(12L, outcome.tokenUsage().input);
            assertEquals(34L, outcome.tokenUsage().output);
            verify(core.sandboxService, never()).createSandbox(any(), any(), any());
        } finally {
            core.shutdown();
        }
    }

    @Test
    void mapsMaxTurnsExceededToFailedOutcome() {
        var core = core();
        var def = definition(DefinitionType.AGENT);
        var run = run("run-agent");
        var agent = mock(Agent.class);
        when(core.sandboxService.createSandbox(any(), eq("run-agent"), any())).thenReturn(mock(Sandbox.class));
        when(core.builder.buildAgent(eq(run), eq(def), any(), eq(Map.of()), eq(null))).thenReturn(agent);
        when(core.builder.buildTranscript(agent)).thenReturn(List.of());
        when(core.tracer.runAgentWithTrace(run, def, agent, null)).thenThrow(new MaxTurnsExceededException(15));

        try {
            var outcome = core.execute(new AgentRunExecutionCore.ExecutionRequest(run, def, null, 30, () -> false));
            assertEquals(AgentRunExecutionCore.Status.FAILED, outcome.status());
            assertEquals("MAX_TURNS_EXCEEDED", outcome.errorCode());
        } finally {
            core.shutdown();
        }
    }

    private AgentRunExecutionCore core() {
        var core = new AgentRunExecutionCore();
        core.sandboxService = mock(SandboxService.class);
        core.llmCallExecutor = mock(LLMCallExecutor.class);
        core.tracer = mock(AgentRunTracer.class);
        core.builder = mock(AgentRunBuilder.class);
        return core;
    }

    private AgentDefinition definition(DefinitionType type) {
        var def = new AgentDefinition();
        def.id = "target-1";
        def.userId = "api:biz-1";
        def.type = type;
        def.publishedConfig = new AgentPublishedConfig();
        return def;
    }

    private AgentRun run(String id) {
        var run = new AgentRun();
        run.id = id;
        run.agentId = "target-1";
        run.userId = "api:biz-1";
        run.input = "hello";
        run.startedAt = ZonedDateTime.now();
        return run;
    }
}
