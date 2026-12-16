package ai.core.server.evaluation.service;

import ai.core.llm.domain.RoleType;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
import ai.core.server.evaluation.grading.GradingContext;
import ai.core.server.evaluation.grading.model.JudgePromptSupport;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests incremental multi-turn trajectory extraction, cross-turn merging, history serialization,
 * and multi-turn judge prompt formatting.
 *
 * @author stephen
 */
class EvalTrajectoryExtractorTest {
    @Test
    void extractsTurnDeltasWithoutDuplicatingReplayedHistoryAndMergesContinuously() {
        var delta0 = EvalTrajectoryExtractor.extractTurnDelta(turnOneRun(), 0);
        assertEquals(3, delta0.steps.size());
        assertEquals(0, delta0.toolCalls.size());
        assertEquals(1, delta0.turnCount);
        assertTrue(delta0.steps.stream().allMatch(s -> Integer.valueOf(0).equals(s.turnIndex)));

        var delta1 = EvalTrajectoryExtractor.extractTurnDelta(turnTwoRun(), 1);
        assertEquals(4, delta1.steps.size());
        assertEquals("user", delta1.steps.getFirst().role);
        assertEquals("ORD-123", delta1.steps.getFirst().content);
        assertEquals(1, delta1.toolCalls.size());
        assertEquals(1, delta1.toolCalls.getFirst().turnIndex);
        assertTrue(delta1.steps.stream().allMatch(s -> Integer.valueOf(1).equals(s.turnIndex)));

        var delta2 = EvalTrajectoryExtractor.extractTurnDelta(turnThreeRun(), 2);
        assertEquals(4, delta2.steps.size());
        assertEquals(1, delta2.toolCalls.size());
        assertEquals("create_refund", delta2.toolCalls.getFirst().toolName);

        var merged = EvalTrajectoryExtractor.mergeTurns(List.of(
            new EvalTrajectoryExtractor.TurnSlice(0, "agent-run-1", "trace-1", delta0),
            new EvalTrajectoryExtractor.TurnSlice(1, "agent-run-2", "trace-2", delta1),
            new EvalTrajectoryExtractor.TurnSlice(2, "agent-run-3", "trace-3", delta2)
        ));
        assertMergedThreeTurnTrajectory(merged);
    }

    private void assertMergedThreeTurnTrajectory(EvalBodies.EvalTrajectory merged) {
        assertNotNull(merged);
        assertEquals("trace-1", merged.traceId);
        assertEquals(List.of("agent-run-1", "agent-run-2", "agent-run-3"), merged.agentRunIds);
        assertEquals(List.of("trace-1", "trace-2", "trace-3"), merged.traceIds);
        assertEquals(3, merged.turnCount);
        assertEquals(11, merged.steps.size());
        for (int i = 0; i < merged.steps.size(); i++) {
            assertEquals(i, merged.steps.get(i).stepIndex);
        }
        assertEquals(2, merged.toolCalls.size());
        assertEquals(0, merged.toolCalls.get(0).sequenceIndex);
        assertEquals(1, merged.toolCalls.get(0).turnIndex);
        assertEquals("get_order", merged.toolCalls.get(0).toolName);
        assertEquals(1, merged.toolCalls.get(1).sequenceIndex);
        assertEquals(2, merged.toolCalls.get(1).turnIndex);
        assertEquals("create_refund", merged.toolCalls.get(1).toolName);
    }

    private AgentRun turnOneRun() {
        var run = new AgentRun();
        run.id = "agent-run-1";
        run.traceId = "trace-1";
        run.transcript = List.of(
            entry("system", "You are support", null, null, null, null),
            entry("user", "I want a refund", null, null, null, null),
            entry("assistant", "What is your order id?", null, null, null, null)
        );
        return run;
    }

    private AgentRun turnTwoRun() {
        var run = new AgentRun();
        run.id = "agent-run-2";
        run.traceId = "trace-2";
        run.transcript = List.of(
            entry("system", "You are support", null, null, null, null),
            entry("user", "I want a refund", null, null, null, null),
            entry("assistant", "What is your order id?", null, null, null, null),
            entry("user", "ORD-123", null, null, null, null),
            entry("tool_call", null, "get_order", "{\"order_id\":\"ORD-123\"}", "CALL", null),
            entry("tool", "{\"status\":\"DELIVERED\"}", "get_order", null, "MOCKED", "{\"status\":\"DELIVERED\"}"),
            entry("assistant", "Refund will arrive in 3-5 days.", null, null, null, null)
        );
        return run;
    }

    private AgentRun turnThreeRun() {
        var run = new AgentRun();
        run.id = "agent-run-3";
        run.traceId = "trace-3";
        run.transcript = List.of(
            entry("system", "You are support", null, null, null, null),
            entry("user", "I want a refund", null, null, null, null),
            entry("assistant", "What is your order id?", null, null, null, null),
            entry("user", "ORD-123", null, null, null, null),
            entry("tool_call", null, "get_order", "{\"order_id\":\"ORD-123\"}", "CALL", null),
            entry("tool", "{\"status\":\"DELIVERED\"}", "get_order", null, "MOCKED", "{\"status\":\"DELIVERED\"}"),
            entry("assistant", "Refund will arrive in 3-5 days.", null, null, null, null),
            entry("user", "Please process it now", null, null, null, null),
            entry("tool_call", null, "create_refund", "{\"order_id\":\"ORD-123\"}", "CALL", null),
            entry("tool", "{\"refund_id\":\"RF-9\"}", "create_refund", null, "MOCKED", "{\"refund_id\":\"RF-9\"}"),
            entry("assistant", "Refund RF-9 created.", null, null, null, null)
        );
        return run;
    }

    @Test
    void mergeTurnsCountsOnlyTurnsWithAssistantOrToolCallSteps() {
        var crashedRun = new AgentRun();
        crashedRun.id = "agent-run-crash";
        crashedRun.transcript = List.of(
            entry("user", "Turn 1", null, null, null, null),
            entry("assistant", "Reply 1", null, null, null, null),
            entry("user", "Turn 2 crashed", null, null, null, null)
        );
        var d0 = EvalTrajectoryExtractor.extractTurnDelta(crashedRun, 0);
        d0.steps = d0.steps.subList(0, 2);
        var d1 = EvalTrajectoryExtractor.extractTurnDelta(crashedRun, 1);

        var merged = EvalTrajectoryExtractor.mergeTurns(List.of(
            new EvalTrajectoryExtractor.TurnSlice(0, "r1", null, d0),
            new EvalTrajectoryExtractor.TurnSlice(1, "r2", null, d1)
        ));
        assertEquals(1, merged.turnCount);
    }

    @Test
    void conversationHistorySerializesAndRestoresWithoutSystemMessages() {
        var run = new AgentRun();
        run.transcript = List.of(
            entry("system", "Do not leak system", null, null, null, null),
            entry("user", "Check ORD-1", null, null, null, null),
            entry("tool_call", null, "get_order", "{\"id\":\"ORD-1\"}", "CALL", null),
            entry("tool", "{\"ok\":true}", "get_order", null, "MOCKED", "{\"ok\":true}"),
            entry("assistant", "Order ORD-1 is delivered.", null, null, null, null)
        );
        var turn = new EvalTrialTurnEntity();
        turn.turnIndex = 1;
        turn.userMessage = "Check ORD-1";
        turn.agentOutput = "Order ORD-1 is delivered.";
        turn.turnTraceJson = JsonUtil.toJson(EvalTrajectoryExtractor.extractTurnDelta(run, 0));

        var json = EvalConversationHistory.serializeTurns(List.of(turn));
        assertNotNull(json);
        assertFalse(json.contains("Do not leak system"));

        var restored = EvalConversationHistory.deserializeMessages(json);
        assertEquals(4, restored.size());
        assertEquals(RoleType.USER, restored.get(0).role);
        assertEquals(RoleType.ASSISTANT, restored.get(1).role);
        assertEquals(1, restored.get(1).toolCalls.size());
        assertEquals(RoleType.TOOL, restored.get(2).role);
        assertEquals(restored.get(1).toolCalls.getFirst().id, restored.get(2).toolCallId);
        assertEquals(RoleType.ASSISTANT, restored.get(3).role);
        assertEquals("Order ORD-1 is delivered.", restored.get(3).getTextContent());
    }

    @Test
    void judgePromptSupportRendersMultiTurnTranscriptAndScenarioPlan() {
        var caseBody = new EvalBodies.CaseBody();
        caseBody.input = new EvalBodies.CaseInput();
        caseBody.input.mode = EvalEnums.InputMode.SIMULATED_SCENARIO.name();
        caseBody.input.scenario = new EvalBodies.ConversationScenario();
        caseBody.input.scenario.startingPrompt = "Start refund";
        caseBody.input.scenario.conversationPlan = "Confirm 3-5 business days";

        var step1 = new EvalBodies.TrajectoryStep();
        step1.stepIndex = 0;
        step1.turnIndex = 0;
        step1.role = "user";
        step1.content = "Start refund";
        var step2 = new EvalBodies.TrajectoryStep();
        step2.stepIndex = 1;
        step2.turnIndex = 0;
        step2.role = "assistant";
        step2.content = "Order id?";
        var step3 = new EvalBodies.TrajectoryStep();
        step3.stepIndex = 2;
        step3.turnIndex = 1;
        step3.role = "user";
        step3.content = "ORD-1";
        var step4 = new EvalBodies.TrajectoryStep();
        step4.stepIndex = 3;
        step4.turnIndex = 1;
        step4.role = "assistant";
        step4.content = "Refund takes 3-5 business days.";

        var trajectory = new EvalBodies.EvalTrajectory();
        trajectory.turnCount = 2;
        trajectory.steps = List.of(step1, step2, step3, step4);

        var context = new GradingContext(caseBody, null, EvalEnums.ExecutionResult.SUCCEEDED,
            "Refund takes 3-5 business days.", trajectory, null, null, 100L, "suite-1");
        var sb = new StringBuilder();
        JudgePromptSupport.appendInputAndOutput(sb, context);
        var rendered = sb.toString();

        assertTrue(rendered.contains("### Conversation Scenario (Plan)"));
        assertTrue(rendered.contains("Confirm 3-5 business days"));
        assertTrue(rendered.contains("### Conversation Transcript"));
        assertTrue(rendered.contains("[Turn 1 - User]\nStart refund"));
        assertTrue(rendered.contains("[Turn 2 - Assistant]\nRefund takes 3-5 business days."));
        assertTrue(rendered.contains("### Agent Final Output"));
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
