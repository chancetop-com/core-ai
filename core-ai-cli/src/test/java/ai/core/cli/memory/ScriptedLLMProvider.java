package ai.core.cli.memory;

import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.utils.JsonUtil;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Plays back scripted tool calls and records what the agent was offered and what each tool answered.
 *
 * @author xander
 */
final class ScriptedLLMProvider extends LLMProvider {
    final List<Set<String>> offeredTools = new ArrayList<>();
    final List<String> toolResults = new ArrayList<>();
    private final Deque<FunctionCall> calls = new ArrayDeque<>();
    private boolean repeatLastCall;

    ScriptedLLMProvider() {
        super(new LLMProviderConfig("scripted", 0.0, "scripted-embedding"));
    }

    ScriptedLLMProvider call(String toolName, Map<String, Object> arguments) {
        calls.add(FunctionCall.of("call-" + calls.size(), "function", toolName, JsonUtil.toJson(arguments)));
        return this;
    }

    ScriptedLLMProvider neverFinish() {
        repeatLastCall = true;
        return this;
    }

    @Override
    protected CompletionResponse doCompletion(CompletionRequest request) {
        return next(request);
    }

    @Override
    protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
        return next(request);
    }

    private CompletionResponse next(CompletionRequest request) {
        var names = new TreeSet<String>();
        if (request.tools != null) request.tools.forEach(tool -> names.add(tool.function.name));
        offeredTools.add(names);
        var last = request.messages.getLast();
        if (last.role == RoleType.TOOL) toolResults.add(last.getTextContent());
        var call = repeatLastCall && calls.size() == 1 ? calls.peek() : calls.poll();
        var choice = call == null
                ? Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "done"))
                : Choice.of(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "", null, null, List.of(call)));
        return CompletionResponse.of(List.of(choice), new Usage(1, 1, 2));
    }

    @Override
    public EmbeddingResponse embeddings(EmbeddingRequest request) {
        return null;
    }

    @Override
    public RerankingResponse rerankings(RerankingRequest request) {
        return null;
    }

    @Override
    public CaptionImageResponse captionImage(CaptionImageRequest request) {
        return null;
    }

    @Override
    public String name() {
        return "scripted";
    }
}
