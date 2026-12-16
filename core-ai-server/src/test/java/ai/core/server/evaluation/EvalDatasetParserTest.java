package ai.core.server.evaluation;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalCaseEntity;
import ai.core.server.evaluation.service.EvalDatasetParser;
import ai.core.server.evaluation.service.EvalValidationException;
import ai.core.server.web.EvaluationViews;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class EvalDatasetParserTest {
    private final EvalDatasetParser parser = new EvalDatasetParser();

    @Test
    void parsesValidJsonlAndKeepsDefaultSplitAndWeight() {
        var parsed = parser.parse("""
            {"case_id":"text-001","input":{"text":"2+2?"},"reference":{"output":"4"},"grader_refs":["exact"]}
            """);
        assertEquals(1, parsed.cases.size());
        var item = parsed.cases.get(0);
        assertEquals("text-001", item.caseId());
        assertEquals("DEV", item.split());
        assertEquals(1.0, item.weight(), 1e-9);
        assertTrue(item.bodyJson().contains("\"output\":\"4\""));
    }

    @Test
    void rejectsDuplicateCaseId() {
        var jsonl = """
            {"case_id":"a","input":{"text":"x"},"reference":{"output":"y"},"grader_refs":["g"]}
            {"case_id":"a","input":{"text":"x"},"reference":{"output":"y"},"grader_refs":["g"]}
            """;
        var error = assertThrows(EvalValidationException.class, () -> parser.parse(jsonl));
        assertTrue(error.getMessage().contains("duplicate case_id"));
    }

    @Test
    void rejectsUnknownFieldsAndAllowsReferenceToBeOmitted() {
        var unknown = """
            {"case_id":"a","input":{"text":"x"},"reference":{"output":"y"},"grader_refs":["g"],"extra":true}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(unknown));
        var noReference = """
            {"case_id":"a","input":{"text":"x"},"grader_refs":["regex-only"]}
            """;
        var parsed = parser.parse(noReference);
        assertEquals(1, parsed.cases.size());
    }

    @Test
    void allowsOmittingGraderRefsButRejectsBlankEntries() {
        var omitted = """
            {"case_id":"a","input":{"text":"x"},"reference":{"output":"y"}}
            """;
        var parsed = parser.parse(omitted);
        assertEquals(1, parsed.cases.size());

        var blankEntry = """
            {"case_id":"a","input":{"text":"x"},"grader_refs":[""]}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(blankEntry));
    }

    @Test
    void rejectsAttachmentsInThisPhase() {
        var jsonl = """
            {"case_id":"a","input":{"text":"x","attachments":[{"path":"a.txt"}]},"reference":{"output":"y"},"grader_refs":["g"]}
            """;
        var error = assertThrows(EvalValidationException.class, () -> parser.parse(jsonl));
        assertTrue(error.getMessage().contains("attachments are not supported"));
    }

    @Test
    void parsesTypedJsonAssertions() {
        var jsonl = """
            {"case_id":"a","input":{"text":"x"},"reference":{"assertions":[{"kind":"JSON_NUMBER_EQUALS","json_pointer":"/total","expected_number":120.0,"tolerance":0.001}]},"grader_refs":["g"],"metadata":{"split":"VALIDATION","weight":2.0}}
            """;
        var parsed = parser.parse(jsonl);
        var item = parsed.cases.get(0);
        assertEquals("VALIDATION", item.split());
        assertEquals(2.0, item.weight(), 1e-9);
        assertNotNull(item.bodyJson());
    }

    @Test
    void parsesTrajectoryContextDocumentsAndMockResponses() {
        var jsonl = """
            {"case_id":"v2-1","input":{"text":"weather?"},"reference":{"trajectory":[{"tool_name":"get_weather","args_json":{"city":"Seattle"},"arg_match_mode":"EXACT"},{"tool_name":"format"}],"context_documents":["Seattle is 15C"]},"environment":{"mock_responses":[{"tool_name":"get_weather","arg_match_mode":"SUBSET","args_json":{"city":"Seattle"},"response":"{\\"temp\\":15}"}],"strict_mock":true}}
            """;
        var parsed = parser.parse(jsonl);
        var body = JsonUtil.fromJson(EvalBodies.CaseBody.class, parsed.cases.get(0).bodyJson());
        assertEquals(2, body.reference.trajectory.size());
        assertEquals("EXACT", body.reference.trajectory.get(0).argMatchMode);
        assertEquals("SUBSET", body.reference.trajectory.get(1).argMatchMode);
        assertEquals(1, body.reference.contextDocuments.size());
        assertEquals("Seattle is 15C", body.reference.contextDocuments.get(0));
        assertEquals(1, body.environment.mockResponses.size());
        assertEquals("get_weather", body.environment.mockResponses.get(0).toolName);
        assertEquals(Boolean.TRUE, body.environment.strictMock);
    }

    @Test
    void rejectsInvalidTrajectoryAndMockResponses() {
        var badMode = """
            {"case_id":"a","input":{"text":"x"},"reference":{"trajectory":[{"tool_name":"t","arg_match_mode":"FUZZY"}]}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(badMode));

        var emptyTraj = """
            {"case_id":"a","input":{"text":"x"},"reference":{"trajectory":[]}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(emptyTraj));

        var missingMockPayload = """
            {"case_id":"a","input":{"text":"x"},"environment":{"mock_responses":[{"tool_name":"t"}]}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(missingMockPayload));

        var badRegexMock = """
            {"case_id":"a","input":{"text":"x"},"environment":{"mock_responses":[{"tool_name":"t","arg_match_mode":"REGEX","response":"ok"}]}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(badRegexMock));

        var badContextDocs = """
            {"case_id":"a","input":{"text":"x"},"reference":{"context_documents":[""]}}
            """;
        var err = assertThrows(EvalValidationException.class, () -> parser.parse(badContextDocs));
        assertFalse(err.getMessage().isBlank());
    }

    @Test
    void parsesScriptedTurnsAndSimulatedScenarioModes() {
        var scriptedJsonl = """
            {"case_id":"script-1","input":{"mode":"SCRIPTED_TURNS","turns":["Hi","Can I return order 123?"],"variables":{"channel":"web"}}}
            """;
        var scripted = parser.parse(scriptedJsonl);
        var scriptedBody = JsonUtil.fromJson(EvalBodies.CaseBody.class, scripted.cases.getFirst().bodyJson());
        assertEquals("SCRIPTED_TURNS", scriptedBody.input.mode);
        assertNull(scriptedBody.input.text);
        assertEquals(2, scriptedBody.input.turns.size());
        assertEquals("Hi", scriptedBody.input.turns.getFirst());

        var scriptedEntity = new EvalCaseEntity();
        scriptedEntity.caseId = "script-1";
        scriptedEntity.bodyJson = scripted.cases.getFirst().bodyJson();
        assertEquals("Hi", EvaluationViews.evalCase(scriptedEntity, false).inputText);

        var simulatedJsonl = """
            {"case_id":"sim-1","input":{"mode":"SIMULATED_SCENARIO","scenario":{"starting_prompt":"I want a refund","conversation_plan":"Provide ORD-1 when asked","user_persona":"Impatient buyer"}}}
            """;
        var simulated = parser.parse(simulatedJsonl);
        var simBody = JsonUtil.fromJson(EvalBodies.CaseBody.class, simulated.cases.getFirst().bodyJson());
        assertEquals("SIMULATED_SCENARIO", simBody.input.mode);
        assertNull(simBody.input.text);
        assertNotNull(simBody.input.scenario);
        assertEquals("I want a refund", simBody.input.scenario.startingPrompt);
        assertEquals("Provide ORD-1 when asked", simBody.input.scenario.conversationPlan);
        assertEquals("Impatient buyer", simBody.input.scenario.userPersona);
        assertEquals(5, simBody.input.scenario.maxUserTurns);

        var simEntity = new EvalCaseEntity();
        simEntity.caseId = "sim-1";
        simEntity.bodyJson = simulated.cases.getFirst().bodyJson();
        assertEquals("I want a refund", EvaluationViews.evalCase(simEntity, false).inputText);

        var camelJsonl = """
            {"case_id":"sim-camel","input":{"mode":"SIMULATED_SCENARIO","scenario":{"startingPrompt":"Hello","conversationPlan":"Ask price","userPersona":"Brief","maxUserTurns":15}}}
            """;
        var camel = parser.parse(camelJsonl);
        var camelBody = JsonUtil.fromJson(EvalBodies.CaseBody.class, camel.cases.getFirst().bodyJson());
        assertEquals(15, camelBody.input.scenario.maxUserTurns);
    }

    @Test
    void enforcesInputModeValidationMatrixAndBoundaries() {
        var singleWithTurns = """
            {"case_id":"s1","input":{"mode":"SINGLE_TURN","text":"hi","turns":["a"]}}
            """;
        var err1 = assertThrows(EvalValidationException.class, () -> parser.parse(singleWithTurns));
        assertTrue(err1.field.endsWith("input.turns"));
        assertTrue(err1.getMessage().contains("not allowed in SINGLE_TURN mode"));

        var singleWithScenario = """
            {"case_id":"s2","input":{"text":"hi","scenario":{"starting_prompt":"a","conversation_plan":"b"}}}
            """;
        var err2 = assertThrows(EvalValidationException.class, () -> parser.parse(singleWithScenario));
        assertTrue(err2.field.endsWith("input.scenario"));
        assertTrue(err2.getMessage().contains("not allowed in SINGLE_TURN mode"));

        var scriptedWithText = """
            {"case_id":"sc1","input":{"mode":"SCRIPTED_TURNS","text":"bad","turns":["a"]}}
            """;
        var err3 = assertThrows(EvalValidationException.class, () -> parser.parse(scriptedWithText));
        assertTrue(err3.field.endsWith("input.text"));
        assertTrue(err3.getMessage().contains("mutually exclusive with SCRIPTED_TURNS"));

        var scriptedEmptyTurns = """
            {"case_id":"sc2","input":{"mode":"SCRIPTED_TURNS","turns":[]}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(scriptedEmptyTurns));

        var sixteenTurns = "\"" + "a\",\"".repeat(15) + "a\"";
        var scriptedTooManyTurns = "{\"case_id\":\"sc3\",\"input\":{\"mode\":\"SCRIPTED_TURNS\",\"turns\":[" + sixteenTurns + "]}}";
        assertThrows(EvalValidationException.class, () -> parser.parse(scriptedTooManyTurns));

        var tooLongTurn = "{\"case_id\":\"sc4\",\"input\":{\"mode\":\"SCRIPTED_TURNS\",\"turns\":[\"" + "x".repeat(8001) + "\"]}}";
        assertThrows(EvalValidationException.class, () -> parser.parse(tooLongTurn));

        var simWithText = """
            {"case_id":"sim1","input":{"mode":"SIMULATED_SCENARIO","text":"bad","scenario":{"starting_prompt":"a","conversation_plan":"b"}}}
            """;
        var err4 = assertThrows(EvalValidationException.class, () -> parser.parse(simWithText));
        assertTrue(err4.field.endsWith("input.text"));
        assertTrue(err4.getMessage().contains("use input.scenario.starting_prompt"));

        var simWithTurns = """
            {"case_id":"sim2","input":{"mode":"SIMULATED_SCENARIO","turns":["a"],"scenario":{"starting_prompt":"a","conversation_plan":"b"}}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(simWithTurns));

        var simOutOfBoundsMin = """
            {"case_id":"sim3","input":{"mode":"SIMULATED_SCENARIO","scenario":{"starting_prompt":"a","conversation_plan":"b","max_user_turns":0}}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(simOutOfBoundsMin));

        var simOutOfBoundsMax = """
            {"case_id":"sim4","input":{"mode":"SIMULATED_SCENARIO","scenario":{"starting_prompt":"a","conversation_plan":"b","max_user_turns":16}}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(simOutOfBoundsMax));

        var simFloatTurns = """
            {"case_id":"sim5","input":{"mode":"SIMULATED_SCENARIO","scenario":{"starting_prompt":"a","conversation_plan":"b","max_user_turns":3.5}}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(simFloatTurns));

        var simLongPersona = "{\"case_id\":\"sim6\",\"input\":{\"mode\":\"SIMULATED_SCENARIO\",\"scenario\":{\"starting_prompt\":\"a\",\"conversation_plan\":\"b\",\"user_persona\":\"" + "p".repeat(2001) + "\"}}}";
        assertThrows(EvalValidationException.class, () -> parser.parse(simLongPersona));

        var simLongPlan = "{\"case_id\":\"sim7\",\"input\":{\"mode\":\"SIMULATED_SCENARIO\",\"scenario\":{\"starting_prompt\":\"a\",\"conversation_plan\":\"" + "p".repeat(8001) + "\"}}}";
        assertThrows(EvalValidationException.class, () -> parser.parse(simLongPlan));

        var badMode = """
            {"case_id":"bad-mode","input":{"mode":"UNKNOWN_MODE","text":"x"}}
            """;
        assertThrows(EvalValidationException.class, () -> parser.parse(badMode));
    }
}
