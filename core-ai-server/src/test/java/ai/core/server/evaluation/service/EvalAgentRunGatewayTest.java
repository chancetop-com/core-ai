package ai.core.server.evaluation.service;

import ai.core.prompt.SystemVariables;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author stephen
 */
class EvalAgentRunGatewayTest {
    private final EvalAgentRunGateway gateway = new EvalAgentRunGateway();

    @Test
    void cancellationExceptionIsNotAnAgentFailure() {
        var run = new AgentRun();
        run.status = RunStatus.FAILED;
        run.error = "java.util.concurrent.CancellationException";
        assertEquals(EvalEnums.ExecutionResult.CANCELLED, gateway.toOutcome(run).result());
    }

    @Test
    void maxTurnsIsAgentFailure() {
        var run = new AgentRun();
        run.status = RunStatus.COMPLETED;
        run.error = "max turns reached: 2";
        assertEquals(EvalEnums.ExecutionResult.AGENT_FAILED, gateway.toOutcome(run).result());
    }

    @Test
    void extractsTrajectoryAndArtifactsFromCompletedRun() {
        var run = new AgentRun();
        run.status = RunStatus.COMPLETED;
        run.output = "Seattle is 15C";
        run.traceId = "trace-123";
        run.transcript = List.of(
            entry("user", "Weather in Seattle?", null, null, null, null),
            entry("tool_call", null, "get_weather", "{\"city\":\"Seattle\"}", "CALL", null),
            entry("tool", "15C", "get_weather", null, "COMPLETED", "15C"),
            entry("assistant", "Seattle is 15C", null, null, null, null)
        );
        var artifact = new AgentRunArtifact();
        artifact.fileId = "file-1";
        artifact.fileName = "report.txt";
        run.artifacts = List.of(artifact);

        var outcome = gateway.toOutcome(run);
        assertEquals(EvalEnums.ExecutionResult.SUCCEEDED, outcome.result());
        assertNotNull(outcome.traceJson());
        assertNotNull(outcome.artifactsJson());

        var trajectory = JsonUtil.fromJson(EvalBodies.EvalTrajectory.class, outcome.traceJson());
        assertEquals("trace-123", trajectory.traceId);
        assertEquals(1, trajectory.turnCount);
        assertEquals(4, trajectory.steps.size());
        assertEquals(1, trajectory.toolCalls.size());
        assertEquals("get_weather", trajectory.toolCalls.get(0).toolName);
        assertEquals("{\"city\":\"Seattle\"}", trajectory.toolCalls.get(0).argsJson);
        assertEquals("15C", trajectory.toolCalls.get(0).result);
        assertEquals("COMPLETED", trajectory.toolCalls.get(0).status);
    }

    @Test
    void mergeVariablesStripsInternalKeysAndInjectsClock() {
        var merged = gateway.mergeVariables(
            Map.of("city", "Seattle", "__evaluation_clock", "spoofed", "__eval_conversation_history", "spoofed", "__other", "bad"),
            "2026-06-01T12:00:00Z", null, "[{\"role\":\"user\",\"content\":\"hi\"}]");
        assertEquals("Seattle", merged.get("city"));
        assertEquals("2026-06-01T12:00:00Z", merged.get(SystemVariables.EVALUATION_CLOCK_KEY));
        assertEquals("[{\"role\":\"user\",\"content\":\"hi\"}]", merged.get(EvalConversationHistory.HISTORY_VARIABLE));
        assertFalse(merged.containsKey("__other"));
    }

    private TranscriptEntry entry(String role, String content, String name, String args, String status, String result) {
        var entry = new TranscriptEntry();
        entry.timestamp = ZonedDateTime.now();
        entry.role = role;
        entry.content = content;
        entry.name = name;
        entry.args = args;
        entry.status = status;
        entry.result = result;
        return entry;
    }
}
