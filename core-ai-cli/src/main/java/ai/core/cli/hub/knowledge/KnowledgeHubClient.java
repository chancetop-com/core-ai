package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.CreateKnowledgeProposalRequest;
import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;
import ai.core.api.server.knowledge.KnowledgeProposalView;
import ai.core.api.server.knowledge.ListKnowledgeBasesResponse;
import ai.core.api.server.knowledge.ListKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.ReadKnowledgeResponse;
import ai.core.api.server.knowledge.SearchKnowledgeResponse;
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
        var query = prefix == null || prefix.isBlank() ? "" : "?prefix=" + encode(prefix);
        var body = apiClient(TIMEOUT).getRequired("/api/knowledge/bases/" + encode(kbId) + "/documents" + query);
        var response = JsonUtil.fromJson(ListKnowledgeDocumentsResponse.class, body);
        return response.documents != null ? response.documents : List.of();
    }

    public SearchKnowledgeResponse search(String kbId, SearchQuery query) {
        var params = new StringBuilder(128).append("?q=").append(encode(query.query()));
        if (query.prefix() != null && !query.prefix().isBlank()) params.append("&prefix=").append(encode(query.prefix()));
        if (query.excludeDocId() != null && !query.excludeDocId().isBlank()) params.append("&exclude_doc_id=").append(encode(query.excludeDocId()));
        if (query.limit() != null) params.append("&limit=").append(query.limit());
        var body = apiClient(TIMEOUT).getRequired("/api/knowledge/bases/" + encode(kbId) + "/search" + params);
        return JsonUtil.fromJson(SearchKnowledgeResponse.class, body);
    }

    public ReadKnowledgeResponse read(String kbId, ReadQuery query) {
        var params = new StringBuilder(64);
        appendParam(params, query.docRefIsPath() ? "path" : "doc_id", query.docRef());
        if (query.version() != null) appendParam(params, "version", String.valueOf(query.version()));
        if (query.startLine() != null) appendParam(params, "start_line", String.valueOf(query.startLine()));
        if (query.maxLines() != null) appendParam(params, "max_lines", String.valueOf(query.maxLines()));
        var body = apiClient(TIMEOUT).getRequired("/api/knowledge/bases/" + encode(kbId) + "/read" + params);
        return JsonUtil.fromJson(ReadKnowledgeResponse.class, body);
    }

    private void appendParam(StringBuilder params, String name, String value) {
        params.append(params.isEmpty() ? '?' : '&').append(name).append('=').append(encode(value));
    }

    public BatchUpsertKnowledgeDocumentsResponse batchUpsert(String kbId, BatchUpsertKnowledgeDocumentsRequest request) {
        var body = apiClient(UPLOAD_TIMEOUT).postRequired("/api/knowledge/bases/" + encode(kbId) + "/documents/batch-upsert", request);
        return JsonUtil.fromJson(BatchUpsertKnowledgeDocumentsResponse.class, body);
    }

    public KnowledgeProposalView createProposal(String kbId, CreateKnowledgeProposalRequest request) {
        var body = apiClient(TIMEOUT).postRequired("/api/knowledge/bases/" + encode(kbId) + "/proposals", request);
        return JsonUtil.fromJson(KnowledgeProposalView.class, body);
    }

    public void archive(String kbId, String docId) {
        apiClient(TIMEOUT).delete("/api/knowledge/bases/" + encode(kbId) + "/documents/" + encode(docId));
    }

    private RemoteApiClient apiClient(Duration timeout) {
        return new RemoteApiClient(serverUrl, apiKey, timeout, Map.of(CLIENT_HEADER, "cli"), insecure);
    }

    public record SearchQuery(String query, String prefix, String excludeDocId, Integer limit) {
    }

    public record ReadQuery(String docRef, boolean docRefIsPath, Integer version, Integer startLine, Integer maxLines) {
    }
}
