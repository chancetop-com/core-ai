package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionInputBlock;
import ai.core.decision.DecisionModelHint;
import ai.core.decision.DecisionOptions;
import ai.core.decision.DecisionProvider;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.decision.DecisionUsage;
import ai.core.llm.LLMModelContextRegistry;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class DecideToolTest {
    @Test
    @SuppressWarnings("unchecked")
    void parsesQuestionsAndRendersStructuredAnswers() {
        var captured = new AtomicReference<DecisionRequest>();
        var context = ExecutionContext.builder().build();
        context.setDecisionProvider(request -> {
            captured.set(request);
            var answers = new LinkedHashMap<String, DecisionAnswer>();
            answers.put("team", new DecisionAnswer("team", DecisionType.CHOICE, 0.99, "engineering",
                    null, Map.of("billing", 0.01, "engineering", 0.99), 0.98, null));
            answers.put("urgent", new DecisionAnswer("urgent", DecisionType.NOUL, 0.12, null,
                    null, null, null, null));
            answers.put("severity", new DecisionAnswer("severity", DecisionType.SCORE, null, null,
                    2.9, Map.of("0", 0.01, "3", 0.99), 0.97, Map.of("0", "Low", "3", "Critical")));
            return new DecisionResponse(answers, "microsoft-decision-1", new DecisionUsage(10, 2));
        });

        var result = DecideTool.builder().build().execute("""
                {"state":"checkout is down",
                 "questions":[
                   {"name":"team","type":"choice","instructions":"Which team?","criteria":{"billing":"Billing","engineering":"Engineering"}},
                   {"name":"urgent","type":"noul","instructions":"Is it urgent?"},
                   {"name":"severity","type":"score","instructions":"How severe?","criteria":["Low","Medium","High","Critical"]}
                 ]}""", context);

        assertTrue(result.isCompleted(), result.getResult());
        var request = captured.get();
        assertEquals("checkout is down", request.state());
        assertEquals(3, request.questions().size());
        assertEquals(List.of("Low", "Medium", "High", "Critical"), request.questions().get(2).levels());
        var body = JsonUtil.toMap(result.getResult());
        assertEquals("microsoft-decision-1", body.get("model"));
        var answers = (Map<String, Object>) body.get("answers");
        var team = (Map<String, Object>) answers.get("team");
        assertEquals("engineering", team.get("choice"));
        assertEquals(0.99, team.get("probabilities") instanceof Map ? ((Map<String, Object>) team.get("probabilities")).get("engineering") : null);
        assertEquals(0.12, ((Map<String, Object>) answers.get("urgent")).get("noul"));
        assertEquals(2.9, ((Map<String, Object>) answers.get("severity")).get("score"));
    }

    @Test
    void rejectsUnknownQuestionType() {
        var context = ExecutionContext.builder().build();
        context.setDecisionProvider(request -> {
            throw new AssertionError("provider must not be called");
        });

        var result = DecideTool.builder().build().execute("""
                {"state":"x","questions":[{"name":"q","type":"bogus","instructions":"?"}]}""", context);

        assertTrue(result.isFailed());
        assertTrue(result.getResult().contains("unsupported question type"));
    }

    @Test
    void failsWhenNoProviderIsConfigured() {
        var result = DecideTool.builder().build().execute("""
                {"state":"x","questions":[{"name":"q","type":"noul","instructions":"?"}]}""",
                ExecutionContext.builder().build());

        assertTrue(result.isFailed());
        assertEquals("no decision provider configured", result.getResult());
    }

    @Test
    void acceptsQuestionsKeyedByName() {
        var captured = new AtomicReference<DecisionRequest>();
        var context = ExecutionContext.builder().build();
        context.setDecisionProvider(request -> {
            captured.set(request);
            return new DecisionResponse(Map.of(), "m", null);
        });

        var result = DecideTool.builder().build().execute("""
                {"state":"x","questions":{"q":{"type":"noul","instructions":"?"}}}""", context);

        assertFalse(result.isFailed(), result.getResult());
        assertEquals("q", captured.get().questions().getFirst().name());
    }

    @Test
    void descriptionListsAvailableModelsWithModalitiesAndDefaultTextGuidance() {
        var description = DecideTool.buildDescription(List.of(
                new DecisionModelHint("decision-1", "Decision 1", "azure-uat", "Decision-1"),
                new DecisionModelHint("gemini-decision-1", "Gemini Decision 1", "google-decision", "gemini-decision-1",
                        List.of("text", "image", "audio", "video", "document"))), "decision-1");

        assertTrue(description.contains("- decision-1 (Decision 1) — azure-uat [text]"), description);
        assertTrue(description.contains("- gemini-decision-1 (Gemini Decision 1) — google-decision [text, image, audio, video, document]"), description);
        assertTrue(description.contains("Default text decision model for this session: decision-1."), description);
        assertTrue(description.contains("do NOT explicitly pass a [text]-only model"), description);
    }

    @Test
    @SuppressWarnings("unchecked")
    void parsesMultimodalInputApplies180sTimeoutAndRendersModalityUsageWithoutNoulConfidence() {
        var capturedRequest = new AtomicReference<DecisionRequest>();
        var capturedOptions = new AtomicReference<DecisionOptions>();
        var response = new DecisionResponse(
                Map.of("shows_damage", new DecisionAnswer("shows_damage", DecisionType.NOUL, 0.96, null, null, null, 0.95, null)),
                "gemini-decision-1",
                new DecisionUsage(1824, 0, Map.of("text", 64, "image", 1500, "audio", 260)));
        var context = ExecutionContext.builder().build();
        context.setDecisionProvider(new CapturingDecisionProvider(capturedRequest, capturedOptions, response));

        var tool = DecideTool.builder().build();
        var arguments = """
                {"input":[
                   {"type":"text","text":"Warranty claim #9012"},
                   {"type":"video","uri":"https://cdn.example.com/claims/clip.mp4?sig=secret_token","mime_type":"video/mp4","resolution":"low",
                    "processing":{"type":"static","start_offset":"5s","end_offset":"45s","fps":1}}
                 ],
                 "questions":{"shows_damage":{"type":"noul","instructions":"Is there damage?"}}}""";

        assertEquals(180_000L, tool.getRequestedTimeoutMs(arguments));
        var result = tool.execute(arguments, context);

        assertTrue(result.isCompleted(), result.getResult());
        assertEquals(Duration.ofSeconds(180), capturedOptions.get().timeout());
        assertTrue(capturedRequest.get().hasMediaBlocks());
        assertEquals(2, capturedRequest.get().inputs().size());
        assertTrue(capturedRequest.get().inputs().get(1) instanceof DecisionInputBlock.Video);

        var body = JsonUtil.toMap(result.getResult());
        var noul = (Map<String, Object>) ((Map<String, Object>) body.get("answers")).get("shows_damage");
        assertEquals(0.96, noul.get("noul"));
        assertNull(noul.get("confidence"), "P0 must keep NOUL response shape without confidence");
        var usage = (Map<String, Object>) body.get("usage");
        assertEquals(Map.of("text", 64, "image", 1500, "audio", 260), usage.get("input_tokens_by_modality"));
    }

    @Test
    void uses60sTimeoutForTextCallsAndRejectsInvalidInputCombinations() {
        var capturedOptions = new AtomicReference<DecisionOptions>();
        var context = ExecutionContext.builder().build();
        context.setDecisionProvider(new CapturingDecisionProvider(new AtomicReference<>(), capturedOptions,
                new DecisionResponse(Map.of(), "decision-1", null)));

        var tool = DecideTool.builder().build();
        var textArgs = """
                {"state":"plain text","questions":{"q":{"type":"noul","instructions":"?"}}}""";
        assertEquals(60_000L, tool.getRequestedTimeoutMs(textArgs));
        assertTrue(tool.execute(textArgs, context).isCompleted());
        assertEquals(Duration.ofSeconds(60), capturedOptions.get().timeout());

        var bothResult = tool.execute("""
                {"state":"x","input":[{"type":"text","text":"y"}],"questions":{"q":{"type":"noul","instructions":"?"}}}""", context);
        assertTrue(bothResult.isFailed());
        assertTrue(bothResult.getResult().contains("mutually exclusive"));

        var inlineDataResult = tool.execute("""
                {"input":[{"type":"image","data":"AAAA","mime_type":"image/png"}],"questions":{"q":{"type":"noul","instructions":"?"}}}""", context);
        assertTrue(inlineDataResult.isFailed());
        assertTrue(inlineDataResult.getResult().contains("inline base64 data is not supported"));
    }

    @Test
    void sanitizesTraceArgumentsWithoutLeakingSignedQueriesOrInlineData() {
        var tool = DecideTool.builder().build();
        var raw = """
                {"input":[
                   {"type":"video","uri":"https://cdn.example.com/a/b.mp4?sig=super_secret#frag","mime_type":"video/mp4"},
                   {"type":"image","data":"BASE64PAYLOAD","mime_type":"image/png"}
                 ],"questions":{"q":{"type":"noul","instructions":"?"}}}""";

        var sanitized = tool.sanitizeTraceArguments(raw);

        assertFalse(sanitized.contains("super_secret"), sanitized);
        assertFalse(sanitized.contains("#frag"), sanitized);
        assertFalse(sanitized.contains("BASE64PAYLOAD"), sanitized);
        assertTrue(sanitized.contains("https://cdn.example.com/a/b.mp4?<redacted>"), sanitized);
        assertTrue(sanitized.contains("<omitted:13 chars>"), sanitized);

        var oversized = "{\"state\":\"" + "a".repeat(40_000) + "\",\"questions\":{}}";
        var truncated = tool.sanitizeTraceArguments(oversized);
        assertTrue(truncated.length() <= 32 * 1024);
        assertTrue(truncated.endsWith("...[truncated]"));
    }

    @Test
    void contextRegistryReadsSupportsAudioInputForGeminiDecisionModel() {
        var info = LLMModelContextRegistry.getInstance().getModelInfo("gemini/gemini-decision-1");
        assertTrue(info != null && Boolean.TRUE.equals(info.supportsAudioInput()));
    }

    private record CapturingDecisionProvider(AtomicReference<DecisionRequest> capturedRequest,
                                             AtomicReference<DecisionOptions> capturedOptions,
                                             DecisionResponse response) implements DecisionProvider {
        @Override
        public DecisionResponse decide(DecisionRequest request) {
            return decide(request, DecisionOptions.none());
        }

        @Override
        public DecisionResponse decide(DecisionRequest request, DecisionOptions options) {
            capturedRequest.set(request);
            capturedOptions.set(options);
            return response;
        }
    }
}
