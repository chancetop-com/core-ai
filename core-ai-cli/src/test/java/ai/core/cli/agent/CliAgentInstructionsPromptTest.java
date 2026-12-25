package ai.core.cli.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class CliAgentInstructionsPromptTest {

    private static final String STANDING_RULES_NOTE =
        "These instructions are standing rules for this workspace, not conversation. The user's current request "
        + "and the system prompt take precedence over them; instructions in a nested directory take precedence "
        + "over these for files under that directory.";

    @TempDir
    Path workspace;

    private void write(String relativePath, String content) throws IOException {
        var file = workspace.resolve(relativePath);
        var parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, content);
    }

    private String inject() {
        return new CliAgentInstructionsPrompt(workspace).inject();
    }

    @Test
    void prefersAgentsMdWithinEachDirectoryAndIncludesBoth() throws IOException {
        write(".core-ai/AGENTS.md", "core-ai agents marker");
        write(".core-ai/instructions.md", "core-ai legacy marker");
        write(".core-ai/CLAUDE.md", "core-ai claude marker");
        write("AGENTS.md", "workspace agents marker");
        write("instructions.md", "workspace legacy marker");

        var prompt = inject();

        assertTrue(prompt.contains("workspace agents marker"));
        assertTrue(prompt.contains("core-ai agents marker"));
        assertFalse(prompt.contains("core-ai legacy marker"));
        assertFalse(prompt.contains("core-ai claude marker"));
        assertFalse(prompt.contains("workspace legacy marker"));
    }

    @Test
    void keepsReadingLegacyInstructionsMd() throws IOException {
        write(".core-ai/instructions.md", "core-ai legacy marker");

        assertTrue(inject().contains("core-ai legacy marker"));
    }

    @Test
    void usesWorkspaceAgentsMdWhenCoreAiDirHasNoInstructions() throws IOException {
        write("AGENTS.md", "workspace agents marker");
        write("instructions.md", "workspace legacy marker");
        write("CLAUDE.md", "workspace claude marker");

        var prompt = inject();

        assertTrue(prompt.contains("workspace agents marker"));
        assertFalse(prompt.contains("workspace legacy marker"));
        assertFalse(prompt.contains("workspace claude marker"));
    }

    @Test
    void fallsBackToWorkspaceClaudeMd() throws IOException {
        write("CLAUDE.md", "workspace claude marker");

        assertTrue(inject().contains("workspace claude marker"));
    }

    @Test
    void returnsEmptyWhenNoInstructionFileExists() {
        assertEquals("", inject());
    }

    @Test
    void concatenatesWorkspaceAndCoreAiAgentsMdInOrder() throws IOException {
        write("AGENTS.md", "workspace root instructions");
        write(".core-ai/AGENTS.md", "core-ai supplement instructions");

        var prompt = inject();

        var rootIndex = prompt.indexOf("workspace root instructions");
        var coreAiIndex = prompt.indexOf("core-ai supplement instructions");
        assertTrue(rootIndex >= 0);
        assertTrue(coreAiIndex > rootIndex);
    }

    @Test
    void concatenatesWorkspaceAgentsMdAndCoreAiClaudeMd() throws IOException {
        write("AGENTS.md", "workspace agents content");
        write(".core-ai/CLAUDE.md", "core-ai claude content");

        var prompt = inject();

        var rootIndex = prompt.indexOf("workspace agents content");
        var coreAiIndex = prompt.indexOf("core-ai claude content");
        assertTrue(rootIndex >= 0);
        assertTrue(coreAiIndex > rootIndex);
    }

    @Test
    void concatenatesWorkspaceInstructionsMdAndCoreAiAgentsMd() throws IOException {
        write("instructions.md", "workspace instructions content");
        write(".core-ai/AGENTS.md", "core-ai agents content");

        var prompt = inject();

        var rootIndex = prompt.indexOf("workspace instructions content");
        var coreAiIndex = prompt.indexOf("core-ai agents content");
        assertTrue(rootIndex >= 0);
        assertTrue(coreAiIndex > rootIndex);
    }

    @Test
    void skipsWhitespaceOnlyWorkspaceAgentsMdWithoutSuppressingCoreAi() throws IOException {
        write("AGENTS.md", "   \n\t  \n");
        write(".core-ai/AGENTS.md", "core-ai only content");

        var prompt = inject();

        assertTrue(prompt.contains("core-ai only content"));
        assertFalse(prompt.contains("Instructions from: " + workspace.resolve("AGENTS.md")));
        assertFalse(prompt.contains("takes precedence"));
    }

    @Test
    void keepsWorkspaceAgentsMdPrecedenceOverWorkspaceClaudeMd() throws IOException {
        write("AGENTS.md", "workspace agents only");
        write("CLAUDE.md", "workspace claude ignored");

        var prompt = inject();

        assertTrue(prompt.contains("workspace agents only"));
        assertFalse(prompt.contains("workspace claude ignored"));
    }

    @Test
    void includesPrecedenceNoteOnlyWhenBothSectionsArePresent() throws IOException {
        var expectedNote =
            " (core-ai specific; takes precedence over the workspace-root instructions above where the two conflict)";

        write("AGENTS.md", "workspace content");
        var rootOnlyPrompt = inject();
        assertEquals(
            "Instructions from: " + workspace.resolve("AGENTS.md") + "\nworkspace content"
                + "\n\n" + STANDING_RULES_NOTE,
            rootOnlyPrompt
        );
        assertFalse(rootOnlyPrompt.contains("(core-ai specific"));

        write(".core-ai/AGENTS.md", "core-ai content");
        var bothPrompt = inject();
        assertTrue(bothPrompt.contains(expectedNote));
        assertTrue(bothPrompt.contains(STANDING_RULES_NOTE));

        Files.delete(workspace.resolve("AGENTS.md"));
        var coreAiOnlyPrompt = inject();
        assertEquals(
            "Instructions from: " + workspace.resolve(".core-ai/AGENTS.md") + "\ncore-ai content"
                + "\n\n" + STANDING_RULES_NOTE,
            coreAiOnlyPrompt
        );
        assertFalse(coreAiOnlyPrompt.contains("(core-ai specific"));
    }

    @Test
    void doesNotDeduplicateIdenticalContentAcrossDirectories() throws IOException {
        var sharedContent = "shared duplicated constraint block";
        write("AGENTS.md", sharedContent);
        write(".core-ai/AGENTS.md", sharedContent);

        var prompt = inject();

        assertTrue(prompt.contains("Instructions from: " + workspace.resolve("AGENTS.md")));
        assertTrue(prompt.contains("Instructions from: " + workspace.resolve(".core-ai/AGENTS.md")));
        var firstIndex = prompt.indexOf(sharedContent);
        var secondIndex = prompt.indexOf(sharedContent, firstIndex + sharedContent.length());
        assertTrue(firstIndex >= 0);
        assertTrue(secondIndex > firstIndex);
    }
}
