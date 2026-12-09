package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.KnowledgeProposalView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link KnowledgeProposeCommand}.
 *
 * @author xander
 */
class KnowledgeProposeCommandTest {
    @Test
    void buildsCreateAndReplaceRequestsFromFlagsAndFiles(@TempDir Path tempDir) throws Exception {
        var oldFile = tempDir.resolve("old.md");
        var newFile = tempDir.resolve("new.md");
        Files.writeString(oldFile, "old snippet");
        Files.writeString(newFile, "new snippet");

        var create = KnowledgeProposeCommand.buildRequest(new KnowledgeProposeCommand.ProposalInput(
            "create", null, "/processes/refund.md", null, null, null, null, "# Refund\nSteps", null,
            "Refund", "Process", "capture process", null, "2027-06-01"));
        assertEquals("CREATE", create.patchMode);
        assertEquals("/processes/refund.md", create.targetPath);
        assertNull(create.targetDocumentId);
        assertEquals("cli", create.evidenceRef);
        assertEquals(LocalDate.of(2027, 6, 1), create.staleAfter);

        var replace = KnowledgeProposeCommand.buildRequest(new KnowledgeProposeCommand.ProposalInput(
            "replace_section", "doc-42", null, 3, "Limits", null, oldFile, null, newFile,
            null, null, "tighten limit", "cli:laptop", null));
        assertEquals("REPLACE_SECTION", replace.patchMode);
        assertEquals("doc-42", replace.targetDocumentId);
        assertEquals("old snippet", replace.oldText);
        assertEquals("new snippet", replace.newText);
        assertEquals(3, replace.baseVersion);
        assertEquals("cli:laptop", replace.evidenceRef);
    }

    @Test
    void rejectsConflictingInlineAndFileInputsOrBadDate(@TempDir Path tempDir) throws Exception {
        var file = tempDir.resolve("new.md");
        Files.writeString(file, "from file");
        assertThrows(IllegalArgumentException.class, () -> KnowledgeProposeCommand.buildRequest(
            new KnowledgeProposeCommand.ProposalInput("append", "doc-1", null, null, null, null, null,
                "inline", file, null, null, "reason", null, null)));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeProposeCommand.buildRequest(
            new KnowledgeProposeCommand.ProposalInput("append", "doc-1", null, null, null, null, null,
                "inline", null, null, null, "reason", null, "bad-date")));
    }

    @Test
    void rendersProposalSummaryAndRegistersSubcommand() {
        var view = new KnowledgeProposalView();
        view.id = "prop-1";
        view.kbId = "kb-1";
        view.patchMode = "APPEND";
        view.targetDocumentId = "doc-1";
        view.targetPath = "/processes/refund.md";
        view.baseVersion = 4;
        view.status = "PENDING";
        view.reason = "add holiday exception";

        var rendered = KnowledgeProposeCommand.render("Biz", view);
        assertTrue(rendered.contains("prop-1"));
        assertTrue(rendered.contains("APPEND"));
        assertTrue(rendered.contains("base_version: v4"));

        var cmd = new CommandLine(new KnowledgeCommand());
        assertTrue(cmd.getSubcommands().containsKey("propose"));
    }
}
