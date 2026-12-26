package ai.core.cli.auth;

import ai.core.llm.providers.AccessTokenSource;
import ai.core.llm.providers.ChatGptPlanProvider;
import ai.core.utils.AtomicFiles;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * The ChatGPT sign-in the desktop app saved, renewed here while the engine is using it. Every renewal
 * invalidates the previous refresh token, so all processes take turns through a lock file and first
 * look whether another one has already renewed it. The desktop's {@code ChatGptAccounts.ts} reads and
 * writes the same two files.
 *
 * @author xander
 */
public final class ChatGptPlanSignIn implements AccessTokenSource {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatGptPlanSignIn.class);
    private static final String DEFAULT_TOKEN_ENDPOINT = "https://auth.openai.com/api/accounts/oauth/token";
    private static final String RESOURCE = "https://api.openai.com/v1";
    private static final String SIGN_IN_AGAIN = "Sign in to ChatGPT again in the desktop app under Settings > Models.";
    /** Renewed this long before it expires, so a token does not run out between the check and the request. */
    private static final long EARLY_MILLIS = Duration.ofMinutes(5).toMillis();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    /** Answers that mean the refresh token is spent; anything else may be temporary and must not end the sign-in. */
    private static final Set<String> SIGNED_OUT_CODES = Set.of("invalid_grant", "invalid_refresh_token", "token_expired",
            "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused");

    private static String text(JsonNode node, String field) {
        var value = node == null ? null : node.get(field);
        return value != null && value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    private static ObjectNode activeAccount(ObjectNode file) {
        return account(file, text(file, "active"));
    }

    private static ObjectNode account(ObjectNode file, String clientId) {
        if (clientId == null) return null;
        for (var account : file.path("accounts")) {
            if (account instanceof ObjectNode node && clientId.equals(text(node, "clientId"))) return node;
        }
        return null;
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private final Path file;
    private final InetSocketAddress proxy;
    private final Clock clock;
    private final Duration requestTimeout;
    private final SignInLock lock;

    /** @param proxy the HTTP proxy to reach OpenAI through, or null to connect directly */
    public ChatGptPlanSignIn(Path file, InetSocketAddress proxy) {
        this(file, proxy, Clock.systemUTC(), REQUEST_TIMEOUT);
    }

    ChatGptPlanSignIn(Path file, InetSocketAddress proxy, Clock clock, Duration requestTimeout) {
        this.file = file;
        this.proxy = proxy;
        this.clock = clock;
        this.requestTimeout = requestTimeout;
        this.lock = new SignInLock(file.resolveSibling(file.getFileName() + ".lock"));
    }

    @Override
    public String current() {
        var account = requireAccount();
        var token = text(account, "accessToken");
        if (token != null && !renewalDue(account)) return token;
        return renew(token);
    }

    @Override
    public String replace(String refused) {
        var token = renew(refused);
        return token.equals(refused) ? null : token;
    }

    private boolean renewalDue(ObjectNode account) {
        return account.path("expiresAt").asLong(0) - EARLY_MILLIS <= clock.millis();
    }

    /** @param known the token the caller has; a different one in the file means another process was faster. */
    private String renew(String known) {
        return lock.hold(() -> {
            var account = activeAccount(read());
            var token = text(account, "accessToken");
            if (token != null && !token.equals(known) && !renewalDue(account)) return token;
            var refreshToken = text(account, "refreshToken");
            if (refreshToken == null) throw new IllegalStateException("Your ChatGPT sign-in has ended. " + SIGN_IN_AGAIN);
            try {
                var answer = requestRenewal(account, refreshToken);
                return requireToken(update(account, refreshToken, latest -> apply(latest, answer)), null);
            } catch (SignedOutException e) {
                return requireToken(update(account, refreshToken, latest -> latest.remove(List.of("accessToken", "refreshToken"))), e);
            } catch (IOException e) {
                // still valid for a few minutes: use it and try again with the next request
                if (token != null && account.path("expiresAt").asLong(0) > clock.millis()) {
                    LOGGER.warn("failed to renew the chatgpt sign-in, using the current token, error={}", e.getMessage());
                    return token;
                }
                throw new IllegalStateException("Could not renew your ChatGPT sign-in: " + e.getMessage(), e);
            }
        });
    }

    /**
     * Changes the account as it is in the file now, and only while it still has the refresh token that was
     * used: this process may have been suspended until another one took over the lock, and must not bring
     * back an older state. Returns the access token in the file afterwards.
     */
    private String update(ObjectNode known, String usedRefreshToken, Consumer<ObjectNode> change) {
        var content = read();
        var account = account(content, text(known, "clientId"));
        if (usedRefreshToken.equals(text(account, "refreshToken"))) {
            change.accept(account);
            write(content);
        }
        return text(account, "accessToken");
    }

    private String requireToken(String token, SignedOutException reason) {
        if (token != null) return token;
        var detail = reason == null ? "" : " (" + reason.getMessage() + ")";
        throw new IllegalStateException("Your ChatGPT sign-in has ended" + detail + ". " + SIGN_IN_AGAIN, reason);
    }

    private JsonNode requestRenewal(ObjectNode account, String refreshToken) throws IOException {
        var saved = text(account, "tokenEndpoint");
        var endpoint = saved == null ? DEFAULT_TOKEN_ENDPOINT : saved;
        if (!ChatGptPlanProvider.trustedEndpoint(endpoint, "auth.openai.com")) {
            throw new IOException("the saved token endpoint is not OpenAI's: " + endpoint);
        }
        var body = form(Map.of("grant_type", "refresh_token", "client_id", text(account, "clientId"),
                "refresh_token", refreshToken, "resource", RESOURCE));
        var request = HttpRequest.newBuilder(URI.create(endpoint))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var response = exchange(request);
        var answer = parse(response.body());
        if (response.statusCode() == 200 && text(answer, "access_token") != null) return answer;
        var error = answer.get("error");
        var code = error != null && error.isObject() ? text(error, "code") : text(answer, "error");
        if (code != null && SIGNED_OUT_CODES.contains(code)) throw new SignedOutException(code);
        throw new IOException("HTTP " + response.statusCode() + (code == null ? "" : " " + code));
    }

    /** The time limit covers the whole answer, because others consider the lock abandoned after a while. */
    private HttpResponse<String> exchange(HttpRequest request) throws IOException {
        var builder = HttpClient.newBuilder().connectTimeout(requestTimeout);
        if (proxy != null) builder.proxy(ProxySelector.of(proxy));
        var client = builder.build();
        try {
            return client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("no answer within " + requestTimeout.toSeconds() + " seconds", e);
        } catch (ExecutionException e) {
            throw new IOException(String.valueOf(e.getCause().getMessage()), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } finally {
            client.shutdownNow();
        }
    }

    private void apply(ObjectNode account, JsonNode answer) {
        account.put("accessToken", text(answer, "access_token"));
        account.put("expiresAt", clock.millis() + Duration.ofSeconds(answer.path("expires_in").asLong(3600)).toMillis());
        account.put("savedAt", clock.millis());
        if (text(answer, "refresh_token") != null) account.put("refreshToken", text(answer, "refresh_token"));
        if (text(answer, "id_token") != null) account.put("idToken", text(answer, "id_token"));
    }

    private JsonNode parse(String body) {
        try {
            var node = JsonUtil.OBJECT_MAPPER.readTree(body);
            return node == null ? JsonUtil.OBJECT_MAPPER.createObjectNode() : node;
        } catch (IOException e) {
            return JsonUtil.OBJECT_MAPPER.createObjectNode();
        }
    }

    private ObjectNode requireAccount() {
        var account = activeAccount(read());
        if (account == null || text(account, "accessToken") == null && text(account, "refreshToken") == null) {
            throw new IllegalStateException("You are not signed in to ChatGPT. " + SIGN_IN_AGAIN);
        }
        return account;
    }

    private ObjectNode read() {
        try {
            if (Files.exists(file) && JsonUtil.OBJECT_MAPPER.readTree(Files.readString(file)) instanceof ObjectNode node) return node;
        } catch (IOException e) {
            LOGGER.warn("failed to read the chatgpt sign-in, file={}, error={}", file, e.getMessage());
        }
        return JsonUtil.OBJECT_MAPPER.createObjectNode();
    }

    private void write(ObjectNode content) {
        AtomicFiles.writeString(file, content.toPrettyString());
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows: the file inherits the access rules of the user's profile folder
        }
    }

    private static final class SignedOutException extends IOException {
        private static final long serialVersionUID = 2718281828459045235L;

        SignedOutException(String code) {
            super(code);
        }
    }
}
