package ai.core.server.skill;

import ai.core.server.skill.SkillRuntimeRequirements.Requirement;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillRuntimeRequirementsTest {
    @Test
    void bashAliasExpandsToShellAndPythonAndSuggestsCodeExecution() {
        var analysis = SkillRuntimeRequirements.analyze(List.of("bash"));

        assertEquals(List.of("run_bash_command", "run_python_script"),
                analysis.requirements().stream().map(Requirement::tool).toList());
        assertEquals(List.of("builtin:builtin-code-execution"), analysis.suggestedRefs());
        var shell = analysis.requirements().getFirst();
        assertTrue(shell.satisfiedBy().contains("builtin:builtin-bash"));
        assertTrue(shell.satisfiedBy().contains("builtin:builtin-code-execution"));
        assertTrue(shell.satisfiedBy().contains("builtin:builtin-all"));
    }

    @Test
    void singleShellDeclarationSuggestsTheNarrowBashGroup() {
        var analysis = SkillRuntimeRequirements.analyze(List.of("tool:run-bash-command"));

        assertEquals(List.of("run_bash_command"), analysis.requirements().stream().map(Requirement::tool).toList());
        assertEquals(List.of("builtin:builtin-bash"), analysis.suggestedRefs());
    }

    @Test
    void filesGroupSuggestsTheFilesBuiltinAndListsEveryFileTool() {
        var analysis = SkillRuntimeRequirements.analyze(List.of("tool:files"));

        assertEquals(List.of("edit_file", "glob_file", "grep_file", "read_file", "write_file"),
                analysis.requirements().stream().map(Requirement::tool).toList());
        assertEquals(List.of("builtin:builtin-files"), analysis.suggestedRefs());
    }

    @Test
    void readAliasSuggestsTheReadOnlyFileGroup() {
        var analysis = SkillRuntimeRequirements.analyze(List.of("read"));

        assertEquals(List.of("read_file"), analysis.requirements().stream().map(Requirement::tool).toList());
        assertEquals(List.of("builtin:builtin-file-read-only"), analysis.suggestedRefs());
    }

    @Test
    void grantOnlyAndNonRuntimeDeclarationsNeedNoModelBinding() {
        var analysis = SkillRuntimeRequirements.analyze(List.of(
                "tool:web-fetch", "tool:web_search", "mcp:analytics/run_query", "api-tool:crm/leads/list", "ShellCommandTool"));

        assertTrue(analysis.requirements().isEmpty());
        assertTrue(analysis.suggestedRefs().isEmpty());
    }

    @Test
    void nullOrEmptyDeclarationsProduceNoRequirements() {
        assertTrue(SkillRuntimeRequirements.analyze(null).requirements().isEmpty());
        assertTrue(SkillRuntimeRequirements.analyze(List.of()).suggestedRefs().isEmpty());
    }
}
