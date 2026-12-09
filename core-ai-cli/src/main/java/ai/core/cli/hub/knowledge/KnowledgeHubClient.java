package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;
import ai.core.api.server.knowledge.ListKnowledgeBasesResponse;
import ai.core.api.server.knowledge.ListKnowledgeDocumentsResponse;
import ai.core.cli.http.RemoteApiClient;
import ai.core.utils.JsonUtil;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Thin client of the knowledge endpoints used by {@code core-ai-cli knowledge}. Requests carry the caller's bearer key, so
 * the server treats them as the CLI channel and only exposes spaces with {@code allow_cli_access}.
 *
 * @author xander
 */
public class KnowledgeHubClient {
    private static final String CLIENT_HEADER = "x-core-ai-client";
    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    private static final Duration UPLOAD_TIMEOUT = Duration.ofMinutes(3);

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private final String serverUrl;
    private final String apiKey;
    private final boolean insecure;

    public KnowledgeHubClient(String serverUrl, String apiKey, boolean insecure) {
        this.serverUrl = serverUrl;
        this.apiKey = apiKey;
        this.insecure = insecure;
    }

    public List<KnowledgeBaseView> bases() {
        var body = apiClient(TIMEOUT).getRequired("/api/knowledge/bases");
        var response = JsonUtil.fromJson(ListKnowledgeBasesResponse.class, body);
        return response.bases != null ? response.bases : List.of();
    }

    public List<KnowledgeDocumentSummaryView> documents(String kbId, String prefix) {
        var body = apiClient(TIMEOUT).getRequired("/api/knowledge/bases/" + encode(kbId) + "/documents?prefix=" + encode(prefix));
        var response = JsonUtil.fromJson(ListKnowledgeDocumentsResponse.class, body);
        return response.documents != null ? response.documents : List.of();
    }

    public BatchUpsertKnowledgeDocumentsResponse batchUpsert(String kbId, BatchUpsertKnowledgeDocumentsRequest request) {
        var body = apiClient(UPLOAD_TIMEOUT).postRequired("/api/knowledge/bases/" + encode(kbId) + "/documents/batch-upsert", request);
        return JsonUtil.fromJson(BatchUpsertKnowledgeDocumentsResponse.class, body);
    }

    public void archive(String kbId, String docId) {
        apiClient(TIMEOUT).delete("/api/knowledge/bases/" + encode(kbId) + "/documents/" + encode(docId));
    }

    private RemoteApiClient apiClient(Duration timeout) {
        return new RemoteApiClient(serverUrl, apiKey, timeout, Map.of(CLIENT_HEADER, "cli"), insecure);
    }
}
