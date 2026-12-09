package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.SearchKnowledgeResponse;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * {@code core-ai-cli knowledge grep}: keyword search inside one knowledge space (AND-matched first, falling back to
 * partial matches only when AND returns nothing).
 *
 * @author xander
 */
@Command(name = "grep", description = "Search a knowledge space by keywords (AND-matched first)")
class KnowledgeGrepCommand extends HubCommandBase {
    static String render(String spaceName, SearchKnowledgeResponse response) {
        var out = new StringBuilder(1024);
        if (response.parsedTerms != null && !response.parsedTerms.isEmpty()) {
            out.append("terms: ").append(String.join(" ", response.parsedTerms)).append('\n');
        }
        if (response.hits == null || response.hits.isEmpty()) {
            out.append("no hits in ").append(spaceName).append('\n');
        } else {
            for (int i = 0; i < response.hits.size(); i++) {
                var hit = response.hits.get(i);
                out.append('[').append(i + 1).append("] ").append(hit.title).append(" — ").append(hit.path)
                    .append(" (doc_id: ").append(hit.docId).append(", v").append(hit.docVersion).append(')');
                if (hit.headingPath != null) out.append(" § ").append(hit.headingPath);
                if (Boolean.TRUE.equals(hit.pinned)) out.append(" [PINNED]");
                if ("EXTERNAL".equals(hit.managedBy)) out.append(" [EXTERNAL]");
                if (Boolean.TRUE.equals(hit.stale)) out.append(" [STALE]");
                out.append("\n    lines ").append(hit.snippetStartLine).append('-').append(hit.snippetEndLine)
                    .append(", coverage ").append(hit.coverage)
                    .append(", cite ").append(hit.citation).append('\n');
                if (hit.snippet != null && !hit.snippet.isBlank()) {
                    for (var line : hit.snippet.split("\n", -1)) {
                        out.append("    > ").append(line).append('\n');
                    }
                }
            }
        }
        if (response.hint != null && !response.hint.isBlank()) {
            out.append("hint: ").append(response.hint).append('\n');
        }
        return out.toString();
    }

    @Parameters(index = "0", paramLabel = "space", description = "Knowledge space id or name")
    String space;

    @Parameters(index = "1", paramLabel = "keywords", description = "1-4 space-separated keywords (quote phrases)")
    String query;

    @Option(names = "--prefix", description = "Only search paths under this prefix, e.g. /processes/")
    String prefix;

    @Option(names = "--exclude-doc", description = "Exclude a document id from results")
    String excludeDocId;

    @Option(names = "--limit", description = "Maximum hits (default 8, max 20)")
    Integer limit;

    @Override
    protected Integer execute() {
        var credentials = credentials();
        var client = new KnowledgeHubClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure());
        var base = KnowledgeSyncRunner.resolveBase(client.bases(), space);
        var normalizedPrefix = prefix == null || prefix.isBlank() ? null : KnowledgeSyncPlan.normalizePrefix(prefix);
        var response = client.search(base.id, new KnowledgeHubClient.SearchQuery(query, normalizedPrefix, excludeDocId, limit));
        if (json()) {
            HubRenderer.printJson(response);
            return HubExitCodes.SUCCESS;
        }
        if (!quiet()) ConsoleWriter.print(render(base.name, response));
        return HubExitCodes.SUCCESS;
    }
}
