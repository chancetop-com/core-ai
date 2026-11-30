package ai.core.cli.hub.model;

import ai.core.api.server.hubmodels.ListHubModelsResponse;
import ai.core.cli.http.RemoteApiClient;
import ai.core.utils.JsonUtil;

import java.time.Duration;
import java.util.Map;

/**
 * Thin typed client over the model hub surface: {@code /api/hub/models} lists the chat models the
 * caller may use (with the reasoning-effort levels each model declares), and the gateway's
 * OpenAI-compatible {@code /api/gateway/v1/chat/completions} runs one ad-hoc completion whose
 * messages are fully defined by the client.
 *
 * @author stephen
 */
public class ModelHubClient {
    private static final String CLIENT_HEADER = "X-Core-AI-Client";
    private static final String AGENT_NAME_HEADER = "x-agent-name";
    private static final String AGENT_NAME = "core-ai-cli-model-call";
    private static final String CHAT_COMPLETIONS_PATH = "/api/gateway/v1/chat/completions";
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(8);

    private final String serverUrl;
    private final String apiKey;
    private final boolean insecure;

    public ModelHubClient(String serverUrl, String apiKey, boolean insecure) {
        this.serverUrl = serverUrl;
        this.apiKey = apiKey;
        this.insecure = insecure;
    }

    public ListHubModelsResponse models() {
        return JsonUtil.fromJson(ListHubModelsResponse.class,
                new RemoteApiClient(serverUrl, apiKey, DEFAULT_TIMEOUT, Map.of(CLIENT_HEADER, "cli"), insecure)
                        .getRequired("/api/hub/models"));
    }

    public Map<String, Object> chatCompletions(Map<String, Object> body, Duration timeout) {
        var client = new RemoteApiClient(serverUrl, apiKey, timeout,
                Map.of(CLIENT_HEADER, "cli", AGENT_NAME_HEADER, AGENT_NAME), insecure);
        return JsonUtil.toMap(client.postRequired(CHAT_COMPLETIONS_PATH, body));
    }
}
