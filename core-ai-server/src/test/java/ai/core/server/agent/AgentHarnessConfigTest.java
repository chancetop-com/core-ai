package ai.core.server.agent;

import ai.core.api.server.agent.AgentOutcomeGuardConfigView;
import ai.core.api.server.agent.CreateAgentRequest;
import ai.core.api.server.agent.OutcomeGraderModeView;
import ai.core.api.server.agent.UpdateAgentRequest;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.OutcomeGraderMode;
import ai.core.server.domain.OutcomeProbeType;
import core.framework.json.JSON;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class AgentHarnessConfigTest {
    static AgentDefinition configured() {
        var request = JSON.fromJSON(CreateAgentRequest.class, """
            {"name":"demo","response_schema":"{\\"type\\":\\"object\\"}","response_schema_strict":true,"decide_fail_closed":true,
             "outcome_guard":{"enabled":true,"rubric_ref":"team/check:guide.md","grader_mode":"LLM_ONLY","max_iterations":3,
              "probes":[{"name":"kind","type":"choice","criteria":{"good":"Accept","bad":"Decline"},"fail_when":"bad"}],
              "required_evidence_tools":["lookup"],"decision_config":{"model":"fast"},"external_config":{"mode":"test"}},
             "budget_config":{"max_time_seconds":30,"max_tokens":1000,"max_output_tokens":400,"max_cost_usd":0.25},
             "doom_loop_config":{"enabled":true,"window_size":8,"threshold":4}}
            """);
        var entity = new AgentDefinition();
        entity.name = request.name;
        entity.id = "id";
        AgentUpdateHelper.applyCreate(entity, request);
        return entity;
    }

    @Test
    void typedCreationReadAndPartialUpdates() {
        var entity = configured();
        assertEquals(OutcomeGraderMode.LLM_ONLY, entity.outcomeGuard.graderMode);
        assertEquals(OutcomeProbeType.CHOICE, entity.outcomeGuard.probes.getFirst().type);
        assertEquals("bad", entity.outcomeGuard.probes.getFirst().failWhen);
        var detail = AgentViewHelper.buildView(entity, Map.of(), Map.of());
        assertEquals(OutcomeGraderModeView.LLM_ONLY, detail.outcomeGuard.graderMode);
        assertEquals(List.of("lookup"), detail.outcomeGuard.requiredEvidenceTools);
        assertEquals(Map.of("model", "fast"), detail.outcomeGuard.decisionConfig);
        assertEquals(Map.of("mode", "test"), detail.outcomeGuard.externalConfig);
        assertTrue(detail.responseSchemaStrict);
        assertTrue(detail.decideFailClosed);
        assertEquals(0.25, detail.budgetConfig.maxCostUsd);
        assertEquals(8, detail.doomLoopConfig.windowSize);
        assertNull(AgentViewHelper.buildListView(entity, Map.of(), Map.of()).outcomeGuard);
        var partial = JSON.fromJSON(UpdateAgentRequest.class, """
            {"outcome_guard":{"enabled":true,"rubric":"must verify","grader_mode":"DECISION_ONLY"},
             "response_schema_strict":false,"decide_fail_closed":false}
            """);
        AgentUpdateHelper.apply(entity, partial, false);
        assertEquals("must verify", entity.outcomeGuard.rubric);
        assertEquals(OutcomeGraderMode.DECISION_ONLY, entity.outcomeGuard.graderMode);
        assertFalse(entity.responseSchemaStrict);
        assertFalse(entity.decideFailClosed);
        assertEquals(1000L, entity.budgetConfig.maxTokens);
        assertEquals(4, entity.doomLoopConfig.threshold);
    }

    @Test
    void rejectsBrokenGuardsAndProbeDefinitions() {
        for (var json : List.of("""
            {"enabled":true}
            """, """
            {"max_iterations":0}
            """, """
            {"max_iterations":6}
            """, """
            {"gray_zone_low":0.8,"gray_zone_high":0.7}
            """, """
            {"tool_evidence_max_chars":0}
            """, """
            {"probes":[{"name":"x","type":"choice"}]}
            """, """
            {"probes":[{"name":"x","type":"score"}]}
            """, """
            {"probes":[{"name":"x","type":"noul"},{"name":"x","type":"noul"}]}
            """, """
            {"escalation_trigger_json_paths":["invalid"]}
            """, """
            {"rubric_ref":"team/demo:../other"}
            """)) {
            var guard = JSON.fromJSON(AgentOutcomeGuardConfigView.class, json);
            assertThrows(BadRequestException.class, () -> AgentHarnessConfigValidator.validate(null, guard, null, null));
        }
    }

    @Test
    void rejectsBadSchemaBudgetAndLoopBoundsButKeepsLegacyFieldsOptional() {
        for (var json : List.of("{\"response_schema\":\"{\"}", "{\"response_schema\":\"[]\"}",
            "{\"budget_config\":{\"max_cost_usd\":-1}}", "{\"budget_config\":{\"max_time_seconds\":0}}",
            "{\"budget_config\":{\"max_tokens\":-1}}", "{\"doom_loop_config\":{\"window_size\":0}}",
            "{\"doom_loop_config\":{\"threshold\":-1}}")) {
            var request = JSON.fromJSON(UpdateAgentRequest.class, json);
            assertThrows(BadRequestException.class, () -> AgentUpdateHelper.apply(new AgentDefinition(), request, false));
        }
        var legacy = new AgentDefinition();
        AgentUpdateHelper.apply(legacy, new UpdateAgentRequest(), false);
        var copy = AgentExecutableConfigFactory.fromEditableDefinition(legacy);
        assertNull(copy.responseSchemaStrict);
        assertNull(copy.outcomeGuard);
        assertNull(copy.budgetConfig);
        assertNull(copy.doomLoopConfig);
        assertNull(copy.decideFailClosed);
    }
}
