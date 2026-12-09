package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;

/**
 * {@code core-ai-cli knowledge ls}: displays a space's auto-generated index (paths, titles and summaries). Large spaces
 * (> {@value #INDEX_THRESHOLD} documents) without {@code --prefix} or {@code --all} summarize top-level folders first.
 *
 * @author xander
 */
@Command(name = "ls", description = "List documents and summaries in a knowledge space")
class KnowledgeLsCommand extends HubCommandBase {
    static final int INDEX_THRESHOLD = 200;

    static String render(String spaceName, String prefix, boolean showAll, List<KnowledgeDocumentSummaryView> docs) {
        if (docs == null || docs.isEmpty()) {
            return spaceName + " — 0 documents\n";
        }
        var out = new StringBuilder(1024);
        boolean hasPrefix = prefix != null && !prefix.isBlank();
        if (!showAll && !hasPrefix && docs.size() > INDEX_THRESHOLD) {
            out.append(spaceName).append(" — ").append(docs.size()).append(" documents (large space; showing top-level folders):\n");
            var counts = new TreeMap<String, Integer>();
            for (var doc : docs) {
                counts.merge(topFolder(doc.path), 1, Integer::sum);
            }
            for (var entry : counts.entrySet()) {
                out.append("  ").append(entry.getKey()).append(" (").append(entry.getValue()).append(" docs)\n");
            }
            out.append("Pass --prefix /dir/ to drill in, --all to list all, or use 'core-ai-cli knowledge grep'.\n");
            return out.toString();
        }
        out.append(spaceName).append(" — ").append(docs.size()).append(" documents\n");
        for (var doc : docs) {
            out.append("  ").append(doc.path).append(" — ").append(doc.title);
            if (doc.summary != null && !doc.summary.isBlank()) out.append(": ").append(doc.summary.strip());
            out.append(" (doc_id: ").append(doc.id).append(", v").append(doc.version);
            if (Boolean.TRUE.equals(doc.pinned)) out.append(", PINNED");
            if ("EXTERNAL".equals(doc.managedBy)) out.append(", EXTERNAL");
            if (Boolean.TRUE.equals(doc.stale)) out.append(", STALE");
            out.append(")\n");
        }
        return out.toString();
    }

    private static String topFolder(String path) {
        if (path == null || path.length() <= 1) return "/";
        int secondSlash = path.indexOf('/', 1);
        return secondSlash > 0 ? path.substring(0, secondSlash + 1) : "/";
    }

    @Parameters(index = "0", paramLabel = "space", description = "Knowledge space id or name")
    String space;

    @Option(names = "--prefix", description = "Only list paths starting with this prefix, e.g. /processes/")
    String prefix;

    @Option(names = "--all", description = "List every document even when the space has more than 200 documents")
    boolean all;

    @Override
    protected Integer execute() {
        var credentials = credentials();
        var client = new KnowledgeHubClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure());
        var base = KnowledgeSyncRunner.resolveBase(client.bases(), space);
        var normalizedPrefix = prefix == null || prefix.isBlank() ? null : KnowledgeSyncPlan.normalizePrefix(prefix);
        var docs = client.documents(base.id, normalizedPrefix);
        if (json()) {
            var out = new LinkedHashMap<String, Object>();
            out.put("kb_id", base.id);
            out.put("kb_name", base.name);
            out.put("prefix", normalizedPrefix);
            out.put("documents", docs);
            HubRenderer.printJson(out);
            return HubExitCodes.SUCCESS;
        }
        if (!quiet()) ConsoleWriter.print(render(base.name, normalizedPrefix, all, docs));
        return HubExitCodes.SUCCESS;
    }
}
