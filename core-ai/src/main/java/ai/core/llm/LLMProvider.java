package ai.core.llm;

import ai.core.agent.AttachedContent;
import ai.core.agent.internal.AgentHelper;
import ai.core.llm.streaming.AsyncStreamingCallback;
import ai.core.llm.streaming.BufferedStreamingCallback;
import ai.core.llm.streaming.DefaultStreamingCallback;
import ai.core.llm.streaming.FirstTokenListener;
import ai.core.llm.streaming.FirstTokenProbe;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.ResponseFormat;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.StreamOptions;
import ai.core.media.MediaHydrator;
import ai.core.telemetry.LLMTracer;
import ai.core.utils.JsonUtil;
import core.framework.util.Strings;
import io.opentelemetry.api.trace.SpanContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/**
 * @author stephen
 */
public abstract class LLMProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(LLMProvider.class);
    private static final Pattern IMAGE_REJECTION_PATTERN = Pattern.compile(
            "unknown variant .{0,2}image_url|image[ _a-z]{0,24}not supported|does not support image", Pattern.CASE_INSENSITIVE);
    // an oversized body is rejected by the upstream edge (openresty/nginx) before the model endpoint
    // runs, so the failure carries a status code and an html body instead of a json error.
    // the CLI proxy of core-ai-server rejects a body over its own 10MB limit the same way, but with no
    // content-type and an empty body, which is how a long session with an oversized inline image dies
    private static final Pattern REQUEST_TOO_LARGE_PATTERN = Pattern.compile(
            "statusCode=413|request entity too large|request body too large|payload too large|content too large"
                    + "|statusCode=400, content-type=null", Pattern.CASE_INSENSITIVE);
    private static final Pattern REQUEST_REJECTED_PATTERN = Pattern.compile("statusCode=4(?:00|15|22)\\b");
    private static final Set<String> UNKNOWN_MODALITY_WARNED = ConcurrentHashMap.newKeySet();

    private static boolean isRequestTooLarge(RuntimeException e) {
        return e.getMessage() != null && REQUEST_TOO_LARGE_PATTERN.matcher(e.getMessage()).find();
    }

    private static boolean isRequestRejected(RuntimeException e) {
        return e.getMessage() != null && REQUEST_REJECTED_PATTERN.matcher(e.getMessage()).find()
                && !ContextWindowErrors.isContextWindowExceeded(e);
    }

    private static int lastUserIndex(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role == RoleType.USER) return i;
        }
        return -1;
    }

    /** Replaces the inline images of the first {@code count} messages by text; false when there are none. */
    private static boolean dropImages(CompletionRequest request, int count, RuntimeException e) {
        if (count <= 0) return false;
        var pruned = InlineImagePruner.prune(request.messages.subList(0, count), 0, 0);
        if (pruned.prunedCount() == 0) return false;
        LOGGER.warn("upstream refused the request, retrying without {} inline image(s), model={}, error={}",
                pruned.prunedCount(), request.model, e.getMessage());
        var messages = new ArrayList<>(pruned.messages());
        messages.addAll(request.messages.subList(count, request.messages.size()));
        request.messages = messages;
        return true;
    }

    private static void applyTtft(CompletionResponse response, FirstTokenProbe probe) {
        if (response == null) return;
        response.ttftMs = probe.ttftMillis();
        response.firstContentMs = probe.firstContentMillis();
    }

    public static CompletionRequest stripHistoricalReasoningContent(CompletionRequest request) {
        if (request == null || request.messages == null || request.messages.isEmpty()) {
            return request;
        }
        int lastUserIndex = lastUserIndex(request.messages);
        boolean modified = false;
        var projected = new ArrayList<Message>(request.messages.size());
        for (int i = 0; i < request.messages.size(); i++) {
            var message = request.messages.get(i);
            boolean strip = message.reasoningContent != null
                    && (i < lastUserIndex || message.reasoningContent.isEmpty());
            if (strip) {
                projected.add(copyWithoutReasoningContent(message));
                modified = true;
            } else {
                projected.add(message);
            }
        }
        return modified ? request.withMessages(projected) : request;
    }

    private static Message copyWithoutReasoningContent(Message source) {
        var copy = new Message();
        copy.role = source.role;
        copy.content = source.content;
        copy.name = source.name;
        copy.toolCallId = source.toolCallId;
        copy.toolCalls = source.toolCalls;
        return copy;
    }

    protected LLMTracer tracer;
    protected ModelModalityRegistry modalityRegistry = SeedModelModalityRegistry.INSTANCE;
    public LLMProviderConfig config;

    public LLMProvider(LLMProviderConfig config) {
        this.config = config;
    }

    public void setModalityRegistry(ModelModalityRegistry modalityRegistry) {
        this.modalityRegistry = modalityRegistry;
    }

    public ModelModalityRegistry getModalityRegistry() {
        return modalityRegistry;
    }

    /** False when the user pays for the connection as a whole, so a price per token would be made up. */
    public boolean chargesPerToken() {
        return true;
    }

    public void setConfig(LLMProviderConfig config) {
        this.config = config;
    }

    public void setTracer(LLMTracer tracer) {
        this.tracer = tracer;
    }

    public LLMTracer getTracer() {
        return tracer;
    }

    public final <T> T completionFormatAttachedContent(String systemPrompt, String query, AttachedContent attachedContent, String model, Class<T> clazz) {
        return completionFormatAttachedContent(systemPrompt, query, attachedContent, model, clazz, null);
    }

    public final <T> T completionFormatAttachedContent(String systemPrompt, String query, AttachedContent attachedContent, String model, Class<T> clazz, Integer timeoutSeconds) {
        var request = CompletionRequest.of(new CompletionRequest.CompletionRequestOptions(
                List.of(Message.of(RoleType.SYSTEM, systemPrompt),
                        AgentHelper.buildUserMessage(query, attachedContent)),
                null,
                null,
                model,
                null,
                Boolean.FALSE,
                ResponseFormat.of(clazz),
                null
        ));
        request.setTimeoutSeconds(timeoutSeconds);
        return completionFormat(request, clazz);
    }

    public final <T> T completionFormat(String systemPrompt, String userPrompt, String model, Class<T> clazz) {
        return completionFormat(systemPrompt, userPrompt, model, clazz, null);
    }

    public final <T> T completionFormat(String systemPrompt, String userPrompt, String model, Class<T> clazz, Integer timeoutSeconds) {
        return completionFormat(systemPrompt, userPrompt, model, clazz, ResponseFormat.of(clazz), timeoutSeconds);
    }

    public final <T> T completionFormat(String systemPrompt, String userPrompt, String model, Class<T> clazz, ResponseFormat responseFormat, Integer timeoutSeconds) {
        var request = CompletionRequest.of(new CompletionRequest.CompletionRequestOptions(
                List.of(Message.of(RoleType.SYSTEM, systemPrompt),
                        Message.of(RoleType.USER, userPrompt)),
                null,
                null,
                model,
                null,
                Boolean.FALSE,
                responseFormat,
                null
        ));
        request.setTimeoutSeconds(timeoutSeconds);
        return completionFormat(request, clazz);
    }

    public <T> T completionFormat(CompletionRequest request, Class<T> clazz) {
        var response = completion(request);
        var content = response.choices.getFirst().message.content;
        return JsonUtil.fromJson(clazz, content);
    }

    public final CompletionResponse completion(CompletionRequest request) {
        return completionStream(request, new DefaultStreamingCallback());
    }

    public final CompletionResponse completionStream(CompletionRequest request, StreamingCallback callback) {
        return completionStream(request, callback, null);
    }

    public final CompletionResponse completionStream(CompletionRequest request, StreamingCallback callback, Consumer<SpanContext> llmSpanContextSink) {
        return completionStream(request, callback, llmSpanContextSink, true);
    }

    public final CompletionResponse completionStream(CompletionRequest request, StreamingCallback callback, Consumer<SpanContext> llmSpanContextSink, boolean withTracing) {
        request.model = getModel(request);
        enforceModalities(request);
        preprocess(request);
        request.stream = Boolean.TRUE;
        request.streamOptions = new StreamOptions();
        if (request.getExtraBody() != null && config.resolveExtraBody(request.model) != null) {
            LOGGER.warn("both request and provider config set extra body, provider config extra body will be ignored, request extra body={}, config extra body={}",
                    request.getExtraBody(), config.resolveExtraBody(request.model));
        }
        var wrappedCallback = wrapCallback(callback);
        LongConsumer firstTokenSink = callback instanceof FirstTokenListener listener ? listener::onFirstToken : null;
        // measured outside the buffering/async wrappers: this is the transport's latency to the first
        // token, which is what TTFT means for an LLM call
        var probe = firstTokenSink == null ? new FirstTokenProbe(wrappedCallback) : new FirstTokenProbe(wrappedCallback, firstTokenSink);
        CompletionResponse response;
        try {
            response = invokeCompletionStream(request, probe, llmSpanContextSink, withTracing);
        } catch (RuntimeException e) {
            if (request.isPassthrough()) throw e;
            response = retryHealed(request, e, probe, llmSpanContextSink, withTracing);
        }
        postprocess(request, response);
        return response;
    }

    private CompletionResponse retryHealed(CompletionRequest request, RuntimeException error, FirstTokenProbe probe,
                                           Consumer<SpanContext> llmSpanContextSink, boolean withTracing) {
        var messages = request.messages;
        if (!healRequest(request, error)) throw error;
        // safe to reuse the wrapped callback: image-rejection 400s and oversized-body 413s both fail
        // at connection time, before any SSE data reaches the callback; mid-stream failures never
        // match the pattern checks in healRequest
        try {
            return invokeCompletionStream(request, probe, llmSpanContextSink, withTracing);
        } catch (RuntimeException e) {
            // the images were not the reason; whoever tries this request again for another one needs them
            request.messages = messages;
            throw e;
        }
    }

    private boolean healRequest(CompletionRequest request, RuntimeException e) {
        if (isRequestTooLarge(e)) return dropImages(request, request.messages.size(), e);
        if (shouldRetryWithoutImages(request, e)) {
            LOGGER.warn("upstream rejected image input, marking model={} as text-only and retrying downgraded, error={}", request.model, e.getMessage());
            ModalityRuntimeOverrides.markUnsupported(request.model, InputModality.IMAGE);
            enforceModalities(request);
            return true;
        }
        // a provider refuses the whole request over one image it cannot decode, each in words of its own, and
        // the image stays in the conversation: without this every later message would fail over it as well.
        // What was sent just now is what the call is about, so its refusal is an error and must be seen as one
        return isRequestRejected(e) && dropImages(request, lastUserIndex(request.messages), e);
    }

    private CompletionResponse invokeCompletionStream(CompletionRequest request, FirstTokenProbe probe, Consumer<SpanContext> llmSpanContextSink, boolean withTracing) {
        // the tracer must see the refs, not the bytes: hydrate only inside the operation, so the span
        // keeps a small, stable payload and the wire copy lives for exactly one HTTP call
        var wireRequest = stripHistoricalReasoningContent(MediaHydrator.hydrate(request));
        if (tracer != null && withTracing) {
            // TTFT is assigned inside the traced operation: the span records the response before the
            // call returns, so setting it afterwards would leave every engine span without a TTFT
            return tracer.traceLLMCompletion(name(), request, () -> {
                var response = doCompletionStream(wireRequest, probe);
                applyTtft(response, probe);
                return response;
            }, llmSpanContextSink, probe::isCancelled);
        }
        var response = doCompletionStream(wireRequest, probe);
        applyTtft(response, probe);
        return response;
    }

    private void enforceModalities(CompletionRequest request) {
        if (request.isPassthrough()) return;
        var result = ModalityEnforcer.enforce(request.messages, request.model, modalityRegistry);
        if (result.downgradedCount() > 0) {
            LOGGER.warn("downgraded {} content part(s) not supported by model={}", result.downgradedCount(), request.model);
        }
        if (result.unknownModalityPresent() && UNKNOWN_MODALITY_WARNED.add(request.model)) {
            LOGGER.warn("model modality unknown, passing non-text content through, model={}", request.model);
        }
        request.messages = pruneInlineImages(result.messages(), request.model);
    }

    private List<Message> pruneInlineImages(List<Message> messages, String model) {
        var pruned = InlineImagePruner.prune(messages, config.getMaxInlineImages(), config.getMaxInlineImageBytes());
        if (pruned.prunedCount() > 0) {
            LOGGER.warn("dropped {} inline image(s) totalling {} bytes over the request budget, model={}",
                    pruned.prunedCount(), pruned.prunedBytes(), model);
        }
        return pruned.messages();
    }

    private boolean shouldRetryWithoutImages(CompletionRequest request, RuntimeException e) {
        if (e.getMessage() == null || !IMAGE_REJECTION_PATTERN.matcher(e.getMessage()).find()) return false;
        return request.messages != null && request.messages.stream().anyMatch(message -> message.content != null
                && message.content.stream().anyMatch(part -> part.type == Content.ContentType.IMAGE_URL
                        || part.type == Content.ContentType.IMAGE_REF));
    }

    private StreamingCallback wrapCallback(StreamingCallback callback) {
        int bufferSize = config.getStreamBufferSize();
        if (bufferSize <= 0) return new AsyncStreamingCallback(callback);
        return new BufferedStreamingCallback(new AsyncStreamingCallback(callback), bufferSize);
    }

    public void preprocess(CompletionRequest dto) {
        dto.temperature = dto.temperature != null ? dto.temperature : config.getTemperature();
        if (dto.model.startsWith("o1") || dto.model.startsWith("o3")) {
            dto.temperature = null;
        }
        dto.messages.forEach(message -> {
            message.name = null;
            if (message.role == RoleType.SYSTEM && dto.model.startsWith("o1")) {
                message.role = RoleType.USER;
            }
            if (message.toolCalls != null && message.toolCalls.isEmpty()) {
                message.toolCalls = null;
            }
        });
    }

    private void postprocess(CompletionRequest request, CompletionResponse response) {
        // todo: reasoning effort finish reason handling can be more generic
        var m = response.choices.getFirst().message;
        // gpt-5.1 also tool call return finish reason stop
        if (m.toolCalls != null && !m.toolCalls.isEmpty()) {
            response.choices.getFirst().finishReason = FinishReason.TOOL_CALLS;
        }
        if (request.model.contains("gpt-5") && !Strings.isBlank(m.reasoningContent)) {
            m.content = Strings.format("<think>{}</think>\n{}", m.reasoningContent, m.content);
        }
    }

    protected abstract CompletionResponse doCompletion(CompletionRequest request);

    protected abstract CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback);

    public abstract EmbeddingResponse embeddings(EmbeddingRequest request);

    public abstract RerankingResponse rerankings(RerankingRequest request);

    public abstract CaptionImageResponse captionImage(CaptionImageRequest request);

    public int maxTokens() {
        var info = LLMModelContextRegistry.getInstance().getModelInfo(config.getModel());
        return info != null ? info.contextWindow() : 0;
    }

    public abstract String name();

    public String getModel(CompletionRequest request) {
        return Strings.isBlank(request.model) ? config.getModel() : request.model;
    }
}
