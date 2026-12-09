package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.CreateKnowledgeProposalRequest;
import ai.core.api.server.knowledge.KnowledgeProposalView;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * {@code core-ai-cli knowledge propose}: submits a CREATE, APPEND or REPLACE_SECTION change proposal against a NATIVE
 * document in a CLI-accessible knowledge space.
 *
 * @author xander
 */
@Command(name = "propose", description = "Submit a CREATE, APPEND or REPLACE_SECTION proposal for a NATIVE document")
class KnowledgeProposeCommand extends HubCommandBase {
    static String render(String spaceName, KnowledgeProposalView proposal) {
        var out = new StringBuilder(512);
        out.append("proposal submitted: ").append(proposal.id)
            .append("\n  space: ").append(spaceName).append(" (id: ").append(proposal.kbId)
            .append(")\n  mode: ").append(proposal.patchMode).append("  path: ").append(proposal.targetPath);
        if (proposal.baseVersion != null) out.append("  base_version: v").append(proposal.baseVersion);
        out.append('\n');
        if (proposal.targetDocumentId != null) out.append("  target_doc_id: ").append(proposal.targetDocumentId).append('\n');
        out.append("  status: ").append(proposal.status)
            .append("\n  reason: ").append(proposal.reason).append('\n');
        return out.toString();
    }

    static String resolveText(String inline, Path file, String label) {
        if (inline != null && file != null) {
            throw new IllegalArgumentException("pass either --" + label + "-text or --" + label + "-file, not both");
        }
        if (file != null) {
            try {
                return Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalArgumentException("failed to read --" + label + "-file " + file + ": " + e.getMessage(), e);
            }
        }
        return inline;
    }

    static CreateKnowledgeProposalRequest buildRequest(ProposalInput input) {
        var request = new CreateKnowledgeProposalRequest();
        var mode = input.mode() == null ? "" : input.mode().trim().toUpperCase(Locale.ROOT);
        if (mode.isEmpty()) throw new IllegalArgumentException("--mode is required (create, append, or replace_section)");
        request.patchMode = mode;
        var newText = resolveText(input.newText(), input.newFile(), "new");
        if (newText == null || newText.isBlank()) throw new IllegalArgumentException("--new-text or --new-file is required");
        request.newText = newText;
        request.oldText = resolveText(input.oldText(), input.oldFile(), "old");
        if (input.reason() == null || input.reason().isBlank()) throw new IllegalArgumentException("--reason is required");
        request.reason = input.reason().trim();
        if (input.doc() != null && !input.doc().isBlank()) {
            if (KnowledgeReadCommand.isPath(input.doc())) request.targetPath = input.doc().trim();
            else request.targetDocumentId = input.doc().trim();
        }
        if (input.path() != null && !input.path().isBlank()) request.targetPath = input.path().trim();
        request.baseVersion = input.baseVersion();
        request.headingPath = input.headingPath();
        request.docType = input.docType();
        request.title = input.title();
        request.evidenceRef = input.evidenceRef() != null && !input.evidenceRef().isBlank() ? input.evidenceRef().trim() : "cli";
        if (input.staleAfter() != null && !input.staleAfter().isBlank()) {
            try {
                request.staleAfter = LocalDate.parse(input.staleAfter().trim());
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("--stale-after must be YYYY-MM-DD: " + input.staleAfter(), e);
            }
        }
        return request;
    }

    @Parameters(index = "0", paramLabel = "space", description = "Knowledge space id or name")
    String space;

    @Option(names = "--mode", required = true, description = "Patch mode: create, append, or replace_section")
    String mode;

    @Option(names = "--doc", description = "Target document id or path for append / replace_section")
    String doc;

    @Option(names = "--path", description = "Normalized path such as /processes/order-refund.md (required for create)")
    String path;

    @Option(names = "--base-version", description = "Observed document version for CAS verification")
    Integer baseVersion;

    @Option(names = "--heading", description = "Optional heading path to scope replace_section")
    String headingPath;

    @Option(names = "--old-text", description = "Exact text snippet to replace (for replace_section)")
    String oldText;

    @Option(names = "--old-file", description = "File containing exact text snippet to replace (for replace_section)")
    Path oldFile;

    @Option(names = "--new-text", description = "Markdown text to create, append, or substitute")
    String newText;

    @Option(names = "--new-file", description = "File containing Markdown text to create, append, or substitute")
    Path newFile;

    @Option(names = "--title", description = "Document title (recommended for create, optional for updates)")
    String title;

    @Option(names = "--doc-type", description = "Process, Guide, Rule, Reference, Decision, or Note")
    String docType;

    @Option(names = "--reason", required = true, description = "Short explanation for reviewers")
    String reason;

    @Option(names = "--evidence", description = "Optional provenance reference (default: cli)")
    String evidenceRef;

    @Option(names = "--stale-after", description = "Optional review date in YYYY-MM-DD format")
    String staleAfter;

    @Override
    protected Integer execute() {
        var request = buildRequest(new ProposalInput(mode, doc, path, baseVersion, headingPath, oldText, oldFile,
            newText, newFile, title, docType, reason, evidenceRef, staleAfter));
        var credentials = credentials();
        var client = new KnowledgeHubClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure());
        var base = KnowledgeSyncRunner.resolveBase(client.bases(), space);
        var proposal = client.createProposal(base.id, request);
        if (json()) {
            HubRenderer.printJson(proposal);
            return HubExitCodes.SUCCESS;
        }
        if (!quiet()) ConsoleWriter.print(render(base.name, proposal));
        return HubExitCodes.SUCCESS;
    }

    record ProposalInput(String mode, String doc, String path, Integer baseVersion, String headingPath,
                         String oldText, Path oldFile, String newText, Path newFile, String title,
                         String docType, String reason, String evidenceRef, String staleAfter) {
    }
}
