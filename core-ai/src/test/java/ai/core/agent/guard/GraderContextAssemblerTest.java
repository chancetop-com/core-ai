package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class GraderContextAssemblerTest {
    @Test
    void keepsAllCallsButOnlyLatestDistinctEvidenceAndNoPrivateContext() {
        var context = ExecutionContext.builder().customVariable("run_nonce", "sensitive")
            .customVariable("reasoningContent", "private-reasoning").build();
        var calls = List.of(call("lookup", "sensitive-args", "stale"), call("decide", "a", "meta"),
            call("read_skill_resource", "b", "resource"), call("use_skill", "c", "instructions"),
            call("write_todos", "d", "todo"), call("lookup", "sensitive-args", "fresh"), call("lookup", "other", "second"));
        var input = new GradingInput("task", "current", calls, "private-rubric", List.of(), null, List.of(), List.of("prior"), 2, context);
        var assembled = GraderContextAssembler.assemble(input, GraderEnvelopeConfig.defaults());
        var envelope = JsonUtil.fromJson(JsonNode.class, assembled.json());
        assertEquals(4, envelope.size());
        assertEquals(7, envelope.get("tools_called").size());
        assertEquals(2, envelope.get("tool_evidence").size());
        assertEquals("fresh", envelope.at("/tool_evidence/0/result").asText());
        assertEquals("second", envelope.at("/tool_evidence/1/result").asText());
        assertEquals("current", envelope.get("candidate_output").asText());
        assertEquals("task", envelope.get("task_input").asText());
        assertFalse(assembled.evidenceTruncated());
        for (var privateText : List.of("prior", "private-reasoning", "private-rubric", "stale", "sensitive", "meta", "instructions")) {
            assertFalse(assembled.json().contains(privateText));
        }
    }

    @Test
    void removesNestedRuntimeDataBeforeTruncationWithoutChangingTheRawSnapshot() {
        var raw = """
            {"runtime_variables":{"run_nonce":"sensitive"},"rows":[{"reasoningContent":"internal","value":42}]}
            """;
        var original = call("lookup", "summary", raw);
        var result = GraderContextAssembler.assemble(input(List.of(original)), new GraderEnvelopeConfig(25, null, null));
        var envelope = JsonUtil.fromJson(JsonNode.class, result.json());
        assertEquals("{\"rows\":[{\"value\":42}]}", envelope.at("/tool_evidence/0/result").textValue());
        assertEquals(raw, original.rawResult());
        assertFalse(result.evidenceTruncated());
        var escaped = call("lookup", "summary", "{\"runtime\\u005fvariables\":\"private\"}");
        assertFalse(GraderContextAssembler.assemble(input(List.of(escaped)), GraderEnvelopeConfig.defaults()).json().contains("private"));
        var malformed = call("lookup", "summary", "{\"reasoning_content\":\"private");
        var safe = GraderContextAssembler.assemble(input(List.of(malformed)), GraderEnvelopeConfig.defaults());
        assertFalse(safe.json().contains("private"));
        assertTrue(JsonUtil.fromJson(JsonNode.class, safe.json()).at("/tool_evidence/0/failed").booleanValue());
    }

    @Test
    void removesEscapedCopiesAndMasksBeforeTheTaskBoundary() {
        var nonce = "probe-37740";
        var special = "key\"slash\\demo";
        var task = "t".repeat(1995) + nonce + " tail";
        var candidate = """
            {"items":["copy probe-\\u00337740","key\\"slash\\\\demo",{"public":42}],"run_nonce":"public label"}
            """;
        var context = ExecutionContext.builder().customVariable("run_nonce", nonce).customVariable("tag", special).build();
        var raw = "quoted " + JsonUtil.toJson(special);
        var input = new GradingInput(task, candidate, List.of(call("lookup-" + nonce, "summary", raw)),
            null, null, null, null, null, 1, context);
        var result = GraderContextAssembler.assemble(input, GraderEnvelopeConfig.defaults());
        var envelope = JsonUtil.fromJson(JsonNode.class, result.json());
        var output = JsonUtil.fromJson(JsonNode.class, envelope.get("candidate_output").textValue());
        assertFalse(result.json().contains("probe"));
        assertFalse(output.at("/items/0").asText().contains(nonce));
        assertFalse(output.at("/items/1").asText().contains(special));
        assertEquals(42, output.at("/items/2/public").asInt());
        assertEquals("public label", output.path("run_nonce").textValue());
        assertTrue(result.evidenceTruncated());
        assertEquals("quoted \"[redacted]\"", envelope.at("/tool_evidence/0/result").textValue());
        assertEquals(candidate, input.candidateOutput());
        assertEquals(raw, input.runToolResults().getFirst().rawResult());
    }

    @Test
    void masksMatchingScalarValuesWithoutChangingPublicNumbersOrRawInputs() {
        var context = ExecutionContext.builder().customVariable("key", "97004.700")
            .customVariable("flag", "true").customVariable("private_value", "null").build();
        var raw = """
            {"refs":[9.70047e4,true,null],"total":970047,"complete":false}
            """;
        var input = new GradingInput(raw, "97004.7", List.of(call("lookup", "args", raw), call("check", "args", "true")),
            null, null, null, null, null, 1, context);
        var assembled = GraderContextAssembler.assemble(input, GraderEnvelopeConfig.defaults());
        var envelope = JsonUtil.fromJson(JsonNode.class, assembled.json());
        assertEquals("\"[redacted]\"", envelope.path("candidate_output").textValue());
        assertEquals("\"[redacted]\"", envelope.at("/tool_evidence/1/result").textValue());
        for (var path : List.of("/task_input", "/tool_evidence/0/result")) {
            var data = JsonUtil.fromJson(JsonNode.class, envelope.at(path).textValue());
            assertEquals(3, data.path("refs").size());
            for (var value : data.path("refs")) assertEquals("[redacted]", value.textValue());
            assertTrue(data.path("total").isIntegralNumber());
            assertEquals(970047, data.path("total").intValue());
            assertTrue(data.path("complete").isBoolean());
            assertFalse(data.path("complete").booleanValue());
        }
        assertEquals(raw, input.taskInput());
        assertEquals("97004.7", input.candidateOutput());
        assertEquals(raw, input.runToolResults().getFirst().rawResult());
    }

    @Test
    void budgetIsFairPerToolThenPerCallAndUnusedSharesAreRedistributed() {
        var large = "HEAD" + "a".repeat(20_000) + "TAIL";
        var calls = List.of(call("first", "one", large), call("first", "two", large),
            call("second", "three", "tiny"), call("third", "four", large));
        var assembled = GraderContextAssembler.assemble(input(calls), GraderEnvelopeConfig.defaults());
        var evidence = JsonUtil.fromJson(JsonNode.class, assembled.json()).get("tool_evidence");
        assertTrue(assembled.evidenceTruncated());
        assertEquals(3999, evidence.get(0).get("result").textValue().length());
        assertEquals(3999, evidence.get(1).get("result").textValue().length());
        assertEquals("tiny", evidence.get(2).get("result").textValue());
        var third = evidence.get(3).get("result").textValue();
        assertEquals(7998, third.length());
        assertTrue(third.startsWith("HEAD"));
        assertTrue(third.endsWith("TAIL"));
        assertEquals(large, calls.getFirst().rawResult());
    }

    @Test
    void includeListCanOptInMetaToolsAndExplicitExclusionWins() {
        var config = new GraderEnvelopeConfig(100, List.of("decide", "use_skill"), List.of("use_skill"));
        var calls = List.of(call("decide", "k", "decision"), call("use_skill", "k", "ignored"), call("lookup", "k", "other"));
        var assembled = GraderContextAssembler.assemble(input(calls), config);
        var envelope = JsonUtil.fromJson(JsonNode.class, assembled.json());
        assertEquals(3, envelope.get("tools_called").size());
        assertEquals(1, envelope.get("tool_evidence").size());
        assertEquals("decision", envelope.at("/tool_evidence/0/result").textValue());
        assertFalse(assembled.evidenceTruncated());
        assertThrows(IllegalArgumentException.class, () -> new GraderEnvelopeConfig(0, null, null));
    }

    @Test
    void clipsTaskSafelyAndNeverClipsCandidateEvenWithTinyQuota() {
        var candidate = "complete".repeat(5_000);
        var calls = List.of(call("a", "x", "🌐🌐"), call("b", "y", "text"));
        var input = new GradingInput("a".repeat(1999) + "🌐tail", candidate, calls, null, null, null, null, null, 1, null);
        var result = GraderContextAssembler.assemble(input, new GraderEnvelopeConfig(1, null, null));
        var data = JsonUtil.fromJson(JsonNode.class, result.json());
        assertEquals("a".repeat(1999), data.get("task_input").asText());
        assertEquals(candidate, data.get("candidate_output").asText());
        assertTrue(result.evidenceTruncated());
        assertEquals("", data.at("/tool_evidence/0/result").asText());
        assertEquals("t", data.at("/tool_evidence/1/result").asText());
    }

    private GradingInput input(List<ToolEvidenceRecord> calls) {
        return new GradingInput("query", "answer", calls, "rubric", null, null, null, null, 1, null);
    }

    private ToolEvidenceRecord call(String tool, String args, String result) {
        return new ToolEvidenceRecord(1, "id", tool, args, result, false);
    }
}
