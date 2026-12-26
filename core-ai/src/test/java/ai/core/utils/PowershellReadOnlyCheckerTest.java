package ai.core.utils;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Commands are only classified here, never executed.
 *
 * @author xander
 */
class PowershellReadOnlyCheckerTest {
    @Test
    void commonHarmlessCommandsStayReadOnly() {
        assertReadOnly(
                "ls",
                "Get-ChildItem -Recurse -Filter '*.java'",
                "Get-Content C:\\work\\a.txt",
                "Get-Content \"C:\\my files\\a.txt\" | Select-Object -First 10",
                "cat a.txt | select -First 5",
                "Select-String -Path a.txt -Pattern 'foo'",
                "Get-ChildItem | Sort-Object Length",
                "Get-Process | Where-Object Name -eq java",
                "Test-Path a.txt",
                "echo $env:PATH",
                "Get-Date",
                "ls 2>&1",
                "ls; pwd",
                "git status",
                "git diff",
                "git log --oneline -5",
                "git config --get user.name",
                "docker ps");
    }

    @Test
    void lineBreaksSeparateCommands() {
        assertNotReadOnly(
                "echo ok\npython3 -c 'print(1)'",
                "echo ok\rpython3 -c 'print(1)'",
                "echo ok\r\nRemove-Item a.txt");
        assertReadOnly("echo ok\nls\n");
    }

    @Test
    void substitutionIsNeverReadOnly() {
        assertNotReadOnly(
                "echo \"$(python3 -c 'print(1)')\"",
                "echo $(python3 -c 'print(1)')",
                "echo \"$env:PATH\"",
                "echo ${env:PATH}",
                "echo (Remove-Item a.txt)",
                "echo @(Remove-Item a.txt)",
                "echo $ExecutionContext.InvokeCommand.InvokeScript('x')");
    }

    @Test
    void backtickIsNeverReadOnly() {
        assertNotReadOnly("echo `whoami`", "echo \"a`\"; Remove-Item a.txt; `\"b\"", "echo a `\nRemove-Item");
    }

    @Test
    void scriptBlocksAndMemberInvocationAreNotReadOnly() {
        assertNotReadOnly(
                "ls | ForEach-Object { Remove-Item $_ }",
                "ls | % { Remove-Item $_ }",
                "ls | Where-Object { Remove-Item $_ }",
                "ls | ForEach-Object Delete",
                "ls | foreach Delete");
    }

    @Test
    void backslashDoesNotEscapeAQuote() {
        assertNotReadOnly("echo \"C:\\\"; Remove-Item a.txt; \"b\"");
        assertReadOnly("ls \"C:\\\"");
    }

    @Test
    void typographicQuotesAndDashesAreNotReadOnly() {
        assertNotReadOnly(
                "echo \"a\u201d; Remove-Item a.txt; echo \u201cb\"",
                "echo 'a\u2019; Remove-Item a.txt; echo \u2018b'",
                "git diff \u2013\u2013output=a.txt");
    }

    @Test
    void writingCommandsAreNotReadOnly() {
        assertNotReadOnly(
                "echo '{}' | tee .core-ai/tool-permissions.json",
                "echo '{}' | Tee-Object -FilePath a.txt",
                "echo '{}' | Tee-Object a.txt",
                "echo x > a.txt",
                "Set-Content a.txt x",
                "Remove-Item a.txt",
                "& ./evil.ps1",
                ". ./evil.ps1",
                "./ls",
                ".\\ls",
                "command ls",
                "ls # '\nRemove-Item a.txt\n#'",
                "git log --% \" | Remove-Item a.txt | \"",
                "");
    }

    @Test
    void optionsThatSetAVariableAreNotReadOnly() {
        for (var option : List.of("-OutVariable", "-ov", "-ErrorVariable", "-ev", "-WarningVariable", "-wv",
                "-InformationVariable", "-iv", "-PipelineVariable", "-pv", "-pip", "-p")) {
            assertNotReadOnly("Get-Date " + option + " C:\\x.txt");
        }
        assertReadOnly("Get-Content -Path a.txt");
    }

    @Test
    void writingGitCommandsAreNotReadOnly() {
        assertNotReadOnly(
                "git config core.hooksPath x",
                "git config set core.hooksPath x",
                "git branch feature",
                "git tag v1",
                "git remote add evil https://example.com/x.git",
                "git diff --output=a.txt",
                "git diff a,--output=a.txt",
                "git diff $args",
                "git diff '--stat\" --output=x.txt -- \"a b'",
                "git diff 'a b\\' '--output=x.txt '",
                "git diff ''",
                "git -c core.fsmonitor=./x status");
    }

    private void assertReadOnly(String... commands) {
        for (var command : commands) {
            assertTrue(PowershellReadOnlyChecker.isReadOnly(command), () -> "must stay auto-allowed: " + command);
        }
    }

    private void assertNotReadOnly(String... commands) {
        for (var command : commands) {
            assertFalse(PowershellReadOnlyChecker.isReadOnly(command), () -> "must ask: " + command);
        }
    }
}
