package ai.core.server.knowledge.tool;

import ai.core.agent.ExecutionContext;
import ai.core.server.knowledge.KnowledgeChannel;
import ai.core.server.knowledge.KnowledgeSearchService;
import ai.core.server.knowledge.KnowledgeValues;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameters;
import ai.core.tool.ToolCallResult;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.time.LocalDate;
import java.util.ArrayList;

/**
 * {@code knowledge_grep}: keyword search across the mounted spaces (or one space), returning the best section per
 * document with a line window and a citation the answer must reuse.
 *
 * @author xander
 */
public final class KnowledgeGrepTool extends ToolCall {
    public static final String TOOL_NAME = "knowledge_grep";

    public static KnowledgeGrepTool create(KnowledgeToolScope scope) {
        var tool = new KnowledgeGrepTool(scope);
        tool.setName(TOOL_NAME);
        tool.setDescription("Search the company knowledge base mounted on this chat (business processes, rules, Agent/Skill usage handbooks, "
            + "brand truths). Pass 1-4 clean keywords separated by spaces (quote phrases if needed); identifiers such as agent names stay intact. "
            + "Strict AND matching runs first, falling back to partial matches only when AND returns nothing. Open hits with knowledge_read.");
        tool.setParameters(ToolCallParameters.of(
            ToolCallParameters.ParamSpec.of(String.class, "query", "Space-separated keywords, e.g. \"退款 优惠券 部分退款\" or \"refund-assistant 限制\"").required(),
            ToolCallParameters.ParamSpec.of(String.class, "space", "Space id or name; omit to search all mounted spaces"),
            ToolCallParameters.ParamSpec.of(String.class, "prefix", "Only search paths under this prefix, e.g. /processes/"),
            ToolCallParameters.ParamSpec.of(String.class, "exclude_doc_id", "Skip this document, e.g. the page being written"),
            ToolCallParameters.ParamSpec.of(Integer.class, "limit", "Maximum hits, default 8, max 20")
        ));
        tool.setNeedAuth(Boolean.FALSE);
        tool.setDirectReturn(Boolean.FALSE);
        tool.setLlmVisible(Boolean.TRUE);
        tool.setDiscoverable(Boolean.FALSE);
        return tool;
    }

    static String render(KnowledgeSearchService.SearchResult result) {
        var out = new StringBuilder(2048);
        out.append("terms: ").append(String.join(" ", result.parsedTerms())).append('\n');
        var hits = result.ranked().hits();
        if (hits.isEmpty()) out.append("no hits\n");
        var today = LocalDate.now();
        for (int i = 0; i < hits.size(); i++) {
            var hit = hits.get(i);
            var candidate = hit.candidate();
            out.append('[').append(i + 1).append("] ").append(candidate.title()).append(" — ")
                .append(result.spaceNames().getOrDefault(candidate.kbId(), candidate.kbId())).append(':').append(candidate.path())
                .append(" (doc_id: ").append(candidate.documentId()).append(", v").append(candidate.version()).append(')');
            if (candidate.headingPath() != null) out.append(" § ").append(candidate.headingPath());
            if (Boolean.TRUE.equals(candidate.pinned())) out.append(" [PINNED]");
            if (KnowledgeValues.MANAGED_EXTERNAL.equals(candidate.managedBy())) out.append(" [EXTERNAL]");
            if (candidate.staleAfter() != null && !candidate.staleAfter().isAfter(today)) out.append(" [STALE since ").append(candidate.staleAfter()).append(']');
            out.append("\n    lines ").append(hit.snippetStartLine()).append('-').append(hit.snippetEndLine())
                .append(", coverage ").append(hit.coverage())
                .append(", cite as ").append(KnowledgeSearchService.citation(candidate.kbId(), candidate.documentId(), candidate.version(),
                    hit.snippetStartLine(), hit.snippetEndLine())).append('\n');
            for (var line : hit.snippet().split("\n", -1)) {
                out.append("    > ").append(line).append('\n');
            }
        }
        if (result.ranked().hint() != null) out.append("hint: ").append(result.ranked().hint()).append('\n');
        return out.toString();
    }

    private final KnowledgeToolScope scope;

    private KnowledgeGrepTool(KnowledgeToolScope scope) {
        this.scope = scope;
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return execute(arguments, null);
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        var args = parseArguments(arguments);
        var query = getStringValue(args, "query");
        if (query == null || query.isBlank()) return ToolCallResult.failed("query is required");
        var accessible = scope.accessible();
        if (accessible.isEmpty()) return ToolCallResult.failed("no knowledge space is accessible from this session");
        try {
            var kbIds = new ArrayList<String>();
            var spaceRef = getStringValue(args, "space");
            if (spaceRef != null && !spaceRef.isBlank()) {
                kbIds.add(scope.resolve(spaceRef, accessible).base().id);
            } else {
                for (var access : accessible) kbIds.add(access.base().id);
            }
            var limit = args.get("limit") instanceof Number number ? number.intValue() : null;
            var result = scope.searchService.search(new KnowledgeSearchService.SearchRequest(scope.userId, kbIds, query,
                getStringValue(args, "prefix"), getStringValue(args, "exclude_doc_id"), limit, KnowledgeChannel.AGENT, scope.agentId,
                scope.sessionId));
            return ToolCallResult.completed(render(result));
        } catch (IllegalArgumentException | BadRequestException | ForbiddenException | NotFoundException e) {
            return ToolCallResult.failed(e.getMessage());
        }
    }
}
