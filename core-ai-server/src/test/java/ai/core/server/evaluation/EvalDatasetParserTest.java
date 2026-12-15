package ai.core.server.evaluation;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.service.EvalDatasetParser;
import ai.core.server.evaluation.service.EvalValidationException;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
        assertTrue(Boolean.TRUE.equals(body.environment.strictMock));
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
}
