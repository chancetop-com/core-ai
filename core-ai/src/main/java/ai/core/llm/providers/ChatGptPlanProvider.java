package ai.core.llm.providers;

import ai.core.llm.ContextWindowErrors;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.media.MediaHydrator;
import ai.core.utils.JsonUtil;
import core.framework.http.ContentType;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

/**
 * Runs the agent on the user's ChatGPT plan through OpenAI's public Responses API, with the OAuth
 * token the user granted this app.
 *
 * @author xander
 */
public class ChatGptPlanProvider extends LiteLLMProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatGptPlanProvider.class);
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "localhost", "[::1]");

    /** The token is good for the user's whole plan, so it is only ever sent to OpenAI (or to a test server on this machine). */
    public static boolean trustedEndpoint(String url, String host) {
        try {
            var uri = URI.create(url);
            if (host.equalsIgnoreCase(uri.getHost())) return "https".equalsIgnoreCase(uri.getScheme());
            return uri.getHost() != null && LOOPBACK.contains(uri.getHost());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private final AccessTokenSource tokens;
    private final ReasoningReplay replay = new ReasoningReplay();

    public ChatGptPlanProvider(LLMProviderConfig config, String url, AccessTokenSource tokens) {
        this(config, url, tokens, null);
    }

    /** @param proxy the HTTP proxy to reach OpenAI through, or null to connect directly */
    public ChatGptPlanProvider(LLMProviderConfig config, String url, AccessTokenSource tokens, @Nullable InetSocketAddress proxy) {
        // the token is personal, so unlike a gateway key it only goes to a server that proves its identity
        super(config, url, null, new Transport(true, proxy));
        if (!trustedEndpoint(url, "api.openai.com")) {
            throw new IllegalArgumentException("a ChatGPT plan can only be used with api.openai.com, not " + url);
        }
        this.tokens = tokens;
    }

    @Override
    public String name() {
        return "chatgpt-plan";
    }

    @Override
    public boolean chargesPerToken() {
        return false;
    }

    @Override
    public EmbeddingResponse embeddings(EmbeddingRequest request) {
        throw new UnsupportedOperationException("embeddings are not available on a ChatGPT plan");
    }

    @Override
    protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
        MediaHydrator.assertNoUnhydratedRefs(request.messages);
        var tracker = new LLMRetrySupport.OutputTrackingCallback(callback, request.isPassthrough());
        var attempts = new Attempts(tokens.current());
        while (!callback.isCancelled()) {
            try {
                var response = send(request, attempts.token, tracker);
                return callback.isCancelled() ? ResponsesStream.cancelled(response, callback) : ResponsesStream.completed(response, callback);
            } catch (RuntimeException e) {
                if (callback.isCancelled()) break;
                if (tracker.outputEmitted()) throw interrupted(e);
                if (!recover(attempts, e, callback)) break;
            }
        }
        return ResponsesStream.cancelled(null, callback);
    }

    private CompletionResponse send(CompletionRequest request, String token, StreamingCallback tracker) {
        var result = ResponsesStream.read(client(), httpRequest(request, token), tracker);
        if (!result.terminated() && !tracker.isCancelled()) {
            throw LLMRetrySupport.incompleteStream(endpoint(), false, "before the response was complete");
        }
        replay.remember(request.model, result.reasoningItems(), result.response().choices.getFirst().message.toolCalls);
        return result.response();
    }

    private HTTPRequest httpRequest(CompletionRequest request, String token) {
        var req = new HTTPRequest(HTTPMethod.POST, endpoint() + "/responses");
        if (request.getTimeoutSeconds() != null) {
            req.timeout = Duration.ofSeconds(request.getTimeoutSeconds());
        }
        req.headers.put("Authorization", "Bearer " + token);
        var extraBody = request.getExtraBody() != null ? request.getExtraBody() : config.resolveExtraBody(request.model);
        var body = ChatGptPlanRequest.body(request, extraBody, replay);
        req.body(JsonUtil.toJson(body).getBytes(StandardCharsets.UTF_8), ContentType.APPLICATION_JSON);
        return req;
    }

    /** Prepares the next attempt, or throws when another one cannot help. False means the turn was cancelled meanwhile. */
    private boolean recover(Attempts attempts, RuntimeException error, StreamingCallback callback) {
        var failure = ChatGptPlanFailure.of(error);
        if (!attempts.tokenReplaced && failure.tokenRefused()) {
            attempts.tokenReplaced = true;
            var replacement = tokens.replace(attempts.token);
            if (replacement != null) {
                attempts.token = replacement;
                return true;
            }
        }
        if (failure.reasoningRefused() && !replay.isEmpty()) {
            replay.clear();
            return true;
        }
        if (ContextWindowErrors.matches(failure.detail())) {
            throw new LLMContextWindowExceededException(failure.message(), error);
        }
        boolean retryable = failure.temporary() || !failure.planVerdict() && LLMRetrySupport.retryable(error);
        if (!retryable) {
            var refused = new LLMStreamException(failure.message(), failure.code());
            refused.addSuppressed(error);
            throw refused;
        }
        attempts.failures++;
        if (attempts.failures > LLMRetrySupport.MAX_RETRIES) {
            throw LLMRetrySupport.unavailable(endpoint(), false, attempts.failures, attempts.startedAt, error);
        }
        LOGGER.warn("chatgpt plan request failed, retrying, failures={}, error={}", attempts.failures, LLMRetrySupport.errorMessage(error));
        return LLMRetrySupport.sleep(LLMRetrySupport.RETRY_WAIT_MILLIS, callback);
    }

    private RuntimeException interrupted(RuntimeException error) {
        var failure = ChatGptPlanFailure.of(error);
        if (failure.limitReached()) return new LLMStreamException(failure.message(), failure.code());
        return LLMRetrySupport.interruptedStream(endpoint(), false, error);
    }

    private static final class Attempts {
        final long startedAt = System.nanoTime();
        String token;
        boolean tokenReplaced;
        int failures;

        Attempts(String token) {
            this.token = token;
        }
    }
}
