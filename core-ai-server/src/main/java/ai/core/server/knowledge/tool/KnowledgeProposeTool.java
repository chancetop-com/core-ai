package ai.core.server.knowledge.tool;

import ai.core.agent.ExecutionContext;
import ai.core.server.knowledge.KnowledgeBaseService;
import ai.core.server.knowledge.KnowledgeChannel;
import ai.core.server.knowledge.KnowledgeProposalService;
import ai.core.server.knowledge.KnowledgeValues;
import ai.core.server.knowledge.store.PgKnowledgeProposalRow;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameters;
import ai.core.tool.ToolCallResult;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * In-process chat tool {@code knowledge_propose}: submits a CREATE, APPEND or REPLACE_SECTION proposal against a NATIVE
 * document in a space mounted with {@code allow_propose=true}. Proposals are never auto-merged; a space editor approves
 * them with version CAS.
 *
 * @author xander
 */
public final class KnowledgeProposeTool extends ToolCall {
    public static final String TOOL_NAME = "knowledge_propose";

    public static KnowledgeProposeTool create(KnowledgeToolScope scope) {
        var tool = new KnowledgeProposeTool(scope);
        tool.setName(TOOL_NAME);
        tool.setDescription("Submit a change proposal (CREATE, APPEND or REPLACE_SECTION only; never whole-file overwrite) "
            + "against a NATIVE document in a knowledge space that has proposals enabled. An editor must approve it "
            + "before the document changes.");
        tool.setParameters(ToolCallParameters.of(
            ToolCallParameters.ParamSpec.of(String.class, "space", "Mounted space id or name (optional when only one space allows proposals)"),
            ToolCallParameters.ParamSpec.of(String.class, "patch_mode", "CREATE, APPEND, or REPLACE_SECTION").required(),
            ToolCallParameters.ParamSpec.of(String.class, "doc_id", "Immutable document id from knowledge_read or knowledge_grep (preferred for APPEND / REPLACE_SECTION)"),
            ToolCallParameters.ParamSpec.of(String.class, "path", "Normalized Markdown path such as /processes/order-refund.md (required for CREATE; fallback for updates)"),
            ToolCallParameters.ParamSpec.of(Integer.class, "base_version", "Document version observed via knowledge_read (recommended for APPEND / REPLACE_SECTION)"),
            ToolCallParameters.ParamSpec.of(String.class, "heading_path", "Optional section heading path to scope REPLACE_SECTION"),
            ToolCallParameters.ParamSpec.of(String.class, "old_text", "Exact existing text to replace (required and must match uniquely for REPLACE_SECTION)"),
            ToolCallParameters.ParamSpec.of(String.class, "new_text", "Markdown text to create, append, or substitute for old_text").required(),
            ToolCallParameters.ParamSpec.of(String.class, "title", "Document title (recommended for CREATE, optional for updates)"),
            ToolCallParameters.ParamSpec.of(String.class, "doc_type", "Process, Guide, Rule, Reference, Decision, or Note (default " + KnowledgeValues.DEFAULT_DOC_TYPE + ")"),
            ToolCallParameters.ParamSpec.of(String.class, "stale_after", "Optional YYYY-MM-DD review date"),
            ToolCallParameters.ParamSpec.of(String.class, "reason", "Concise explanation of why this knowledge update is needed").required()
        ));
        tool.setNeedAuth(Boolean.FALSE);
        tool.setDirectReturn(Boolean.FALSE);
        tool.setLlmVisible(Boolean.TRUE);
        tool.setDiscoverable(Boolean.FALSE);
        return tool;
    }

    private static String render(KnowledgeBaseService.Access access, PgKnowledgeProposalRow proposal) {
        var out = new StringBuilder(512);
        out.append("Proposal submitted for review (pending editor approval).\nproposal_ref: kb_proposal:")
            .append(proposal.kbId).append(':').append(proposal.id)
            .append("\nspace: ").append(access.base().name).append(" (id: ").append(proposal.kbId)
            .append(")\nmode: ").append(proposal.patchMode).append("  path: ").append(proposal.targetPath);
        if (proposal.baseVersion != null) out.append("  base_version: v").append(proposal.baseVersion);
        out.append("\nreason: ").append(proposal.reason)
            .append("\nInclude kb_proposal:").append(proposal.kbId).append(':').append(proposal.id)
            .append(" in your reply so the user can review and approve the diff inline.");
        return out.toString();
    }

    private static Integer toInteger(Object raw) {
        if (raw instanceof Number number) return number.intValue();
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static LocalDate toDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("stale_after must be YYYY-MM-DD: " + raw, e);
        }
    }

    private final KnowledgeToolScope scope;

    private KnowledgeProposeTool(KnowledgeToolScope scope) {
        this.scope = scope;
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return execute(arguments, null);
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        if (scope.proposalService == null) {
            return ToolCallResult.failed("knowledge proposals are not available on this server");
        }
        Map<String, Object> args;
        try {
            args = parseArguments(arguments);
        } catch (RuntimeException e) {
            return ToolCallResult.failed("invalid arguments: " + e.getMessage());
        }
        var spaceRef = getStringValue(args, "space");
        var mode = getStringValue(args, "patch_mode");
        var reason = getStringValue(args, "reason");
        var newText = getStringValue(args, "new_text");
        if (isBlank(mode) || isBlank(reason) || isBlank(newText)) {
            return ToolCallResult.failed("patch_mode, new_text and reason are required");
        }
        try {
            var access = resolveWritableSpace(spaceRef);
            var evidence = scope.sessionId != null ? "session:" + scope.sessionId : null;
            var proposal = scope.proposalService.create(scope.userId, access.base().id,
                new KnowledgeProposalService.CreateProposal(
                    mode,
                    getStringValue(args, "doc_id"),
                    getStringValue(args, "path"),
                    toInteger(args.get("base_version")),
                    getStringValue(args, "heading_path"),
                    getStringValue(args, "old_text"),
                    newText,
                    getStringValue(args, "doc_type"),
                    getStringValue(args, "title"),
                    reason,
                    evidence,
                    toDate(getStringValue(args, "stale_after")),
                    scope.sessionId),
                KnowledgeChannel.AGENT);
            return ToolCallResult.completed(render(access, proposal));
        } catch (IllegalArgumentException | BadRequestException | ConflictException | ForbiddenException | NotFoundException e) {
            return ToolCallResult.failed(e.getMessage());
        }
    }

    private KnowledgeBaseService.Access resolveWritableSpace(String spaceRef) {
        var accessible = scope.accessible();
        var allowed = accessible.stream().filter(a -> scope.canPropose(a.base().id)).toList();
        if (allowed.isEmpty()) {
            throw new IllegalArgumentException("no mounted knowledge space allows proposals in this chat");
        }
        if (spaceRef == null || spaceRef.isBlank()) {
            if (allowed.size() == 1) return allowed.getFirst();
            throw new IllegalArgumentException("multiple spaces allow proposals; pass 'space' with one of: " + spaceNames(allowed));
        }
        var access = scope.resolve(spaceRef, accessible);
        if (!scope.canPropose(access.base().id)) {
            throw new IllegalArgumentException("proposals are disabled for mounted space: " + access.base().name);
        }
        return access;
    }

    private String spaceNames(List<KnowledgeBaseService.Access> spaces) {
        var out = new StringBuilder();
        for (int i = 0; i < spaces.size(); i++) {
            if (i > 0) out.append(", ");
            out.append(spaces.get(i).base().name).append(" (").append(spaces.get(i).base().id).append(')');
        }
        return out.toString();
    }
}
