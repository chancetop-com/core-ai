package ai.core.server.knowledge.tool;

import ai.core.agent.ExecutionContext;
import ai.core.server.knowledge.KnowledgeChannel;
import ai.core.server.knowledge.KnowledgeValues;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameters;
import ai.core.tool.ToolCallResult;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.time.LocalDate;
import java.util.List;
import java.util.TreeMap;

/**
 * {@code knowledge_ls}: lists mounted spaces, or returns a space's auto-generated index (paths, titles and summaries).
 * Large spaces (> {@value #INDEX_THRESHOLD} documents) without a prefix return top-level folder counts first so the
 * agent can drill into a folder or switch to {@code knowledge_grep}.
 *
 * @author xander
 */
public final class KnowledgeLsTool extends ToolCall {
    public static final String TOOL_NAME = "knowledge_ls";
    static final int INDEX_THRESHOLD = 200;
    private static final int MAX_ROWS = 200;

    public static KnowledgeLsTool create(KnowledgeToolScope scope) {
        var tool = new KnowledgeLsTool(scope);
        tool.setName(TOOL_NAME);
        tool.setDescription("Browse mounted knowledge spaces or read a space's document index (path, title and one-line summary). "
            + "For small/medium spaces (<= 200 docs), call this first to see what exists, handle synonyms and confirm NOT_FOUND quickly; "
            + "for large spaces, it returns top-level folders so you can pass prefix or switch to knowledge_grep.");
        tool.setParameters(ToolCallParameters.of(
            ToolCallParameters.ParamSpec.of(String.class, "space", "Space id or name; omit to list mounted spaces"),
            ToolCallParameters.ParamSpec.of(String.class, "prefix", "Path prefix filter, e.g. /processes/ or /agents/")
        ));
        tool.setNeedAuth(Boolean.FALSE);
        tool.setDirectReturn(Boolean.FALSE);
        tool.setLlmVisible(Boolean.TRUE);
        tool.setDiscoverable(Boolean.FALSE);
        return tool;
    }

    static String renderIndex(String spaceName, String prefix, List<PgKnowledgeDocumentRow> docs) {
        var out = new StringBuilder(1024);
        boolean hasPrefix = prefix != null && !prefix.isBlank();
        if (!hasPrefix && docs.size() > INDEX_THRESHOLD) {
            out.append(spaceName).append(" — ").append(docs.size()).append(" published documents (large space; showing top-level folders):\n");
            var counts = new TreeMap<String, Integer>();
            for (var doc : docs) {
                counts.merge(topFolder(doc.path), 1, Integer::sum);
            }
            for (var entry : counts.entrySet()) {
                out.append("- ").append(entry.getKey()).append(" (").append(entry.getValue()).append(" docs)\n");
            }
            out.append("Pass prefix (e.g. /processes/) to list one folder, or use knowledge_grep with 1-4 keywords.\n");
            return out.toString();
        }
        out.append(spaceName).append(" — ").append(docs.size()).append(" published documents");
        if (docs.size() > MAX_ROWS) out.append(" (showing first ").append(MAX_ROWS).append(')');
        out.append('\n');
        var today = LocalDate.now();
        for (int i = 0; i < Math.min(MAX_ROWS, docs.size()); i++) {
            var doc = docs.get(i);
            out.append(doc.path).append(" — ").append(doc.title);
            if (doc.summary != null && !doc.summary.isBlank()) out.append(": ").append(doc.summary.strip());
            out.append(" (doc_id: ").append(doc.id).append(", v").append(doc.version);
            if (Boolean.TRUE.equals(doc.pinned)) out.append(", PINNED");
            if (KnowledgeValues.MANAGED_EXTERNAL.equals(doc.managedBy)) out.append(", EXTERNAL");
            if (doc.staleAfter != null && !doc.staleAfter.isAfter(today)) out.append(", STALE");
            out.append(")\n");
        }
        return out.toString();
    }

    private static String topFolder(String path) {
        if (path == null || path.length() <= 1) return "/";
        int secondSlash = path.indexOf('/', 1);
        return secondSlash > 0 ? path.substring(0, secondSlash + 1) : "/";
    }

    private final KnowledgeToolScope scope;

    private KnowledgeLsTool(KnowledgeToolScope scope) {
        this.scope = scope;
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return execute(arguments, null);
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        var args = parseArguments(arguments);
        var accessible = scope.accessible();
        if (accessible.isEmpty()) return ToolCallResult.failed("no knowledge space is accessible from this session");
        var spaceRef = getStringValue(args, "space");
        try {
            if (spaceRef == null || spaceRef.isBlank()) {
                var out = new StringBuilder(512).append("Mounted knowledge spaces:\n");
                for (var access : accessible) {
                    var base = access.base();
                    out.append("- ").append(base.name).append(" (id: ").append(base.id).append(", ").append(base.visibility).append(')');
                    if (base.description != null && !base.description.isBlank()) out.append(": ").append(base.description.strip());
                    out.append('\n');
                }
                return ToolCallResult.completed(out.toString());
            }
            var access = scope.resolve(spaceRef, accessible);
            var prefix = getStringValue(args, "prefix");
            var docs = scope.searchService.list(scope.userId, access.base().id, prefix, KnowledgeChannel.AGENT);
            return ToolCallResult.completed(renderIndex(access.base().name, prefix, docs));
        } catch (IllegalArgumentException | ForbiddenException | NotFoundException e) {
            return ToolCallResult.failed(e.getMessage());
        }
    }
}
