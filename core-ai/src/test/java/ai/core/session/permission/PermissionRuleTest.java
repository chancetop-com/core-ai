package ai.core.session.permission;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PermissionRuleTest {

    @Test
    void buildPatternWithFilePath() {
        var pattern = PermissionRule.buildPattern("read_file", Map.of("file_path", "/home/user/a.txt"));
        assertEquals("read_file(/home/user/a.txt)", pattern);
    }

    @Test
    void buildPatternWithPath() {
        var pattern = PermissionRule.buildPattern("glob_file", Map.of("path", "/src"));
        assertEquals("glob_file(/src)", pattern);
    }

    @Test
    void buildPatternWithCommand() {
        var pattern = PermissionRule.buildPattern("run_bash_command", Map.of("command", "echo hello"));
        assertEquals("run_bash_command(echo hello)", pattern);
    }

    @Test
    void buildPatternWithAnyArg() {
        var pattern = PermissionRule.buildPattern("grep_file", Map.of("pattern", "*.java"));
        assertEquals("grep_file(*.java)", pattern);
    }

    @Test
    void buildPatternWithSessionId() {
        var pattern = PermissionRule.buildPattern("send_session_message",
                Map.of("session_id", "cli-20261030-164801", "message", "continue"));
        assertEquals("send_session_message(cli-20261030-164801)", pattern);
    }

    @Test
    void buildPatternWithNullArgs() {
        var pattern = PermissionRule.buildPattern("shell_command", null);
        assertEquals("shell_command", pattern);
    }

    @Test
    void matchesExactToolOnly() {
        assertTrue(PermissionRule.matches("read_file", "read_file", Map.of()));
        assertFalse(PermissionRule.matches("read_file", "write_file", Map.of()));
    }

    @Test
    void matchesExactToolAndArg() {
        assertTrue(PermissionRule.matches(
                "read_file(/home/user/a.txt)", "read_file",
                Map.of("file_path", "/home/user/a.txt")));

        assertFalse(PermissionRule.matches(
                "read_file(/home/user/a.txt)", "read_file",
                Map.of("file_path", "/etc/passwd")));
    }

    @Test
    void matchesWildcardArg() {
        assertTrue(PermissionRule.matches(
                "read_file(/home/user/*)", "read_file",
                Map.of("file_path", "/home/user/a.txt")));

        assertFalse(PermissionRule.matches(
                "read_file(/home/user/*)", "read_file",
                Map.of("file_path", "/etc/passwd")));
    }

    @Test
    void matchesDoubleStarWildcard() {
        assertTrue(PermissionRule.matches(
                "read_file(/home/user/**)", "read_file",
                Map.of("file_path", "/home/user/deep/nested/file.txt")));

        assertFalse(PermissionRule.matches(
                "read_file(/home/user/**)", "read_file",
                Map.of("file_path", "/etc/passwd")));
    }

    @Test
    void matchesCommandWildcard() {
        assertTrue(PermissionRule.matches(
                "run_bash_command(echo *)", "run_bash_command",
                Map.of("command", "echo hello world")));

        assertFalse(PermissionRule.matches(
                "run_bash_command(echo *)", "run_bash_command",
                Map.of("command", "rm -rf /")));
    }

    @Test
    void matchesToolOnlyPatternMatchesAnyArgs() {
        assertTrue(PermissionRule.matches("shell_command", "shell_command", Map.of("command", "ls")));
        assertTrue(PermissionRule.matches("shell_command", "shell_command", Map.of()));
    }

    @Test
    void wrongToolNeverMatches() {
        assertFalse(PermissionRule.matches("read_file(/a.txt)", "write_file", Map.of("file_path", "/a.txt")));
    }

    @Test
    void extractPrimaryArgPrefersFilePathOverContent() {
        var result = PermissionRule.extractPrimaryArg(Map.of(
                "content", "very long file content...",
                "file_path", "/home/user/a.java"));
        assertTrue(result.isPresent());
        assertEquals("/home/user/a.java", result.get());
    }

    @Test
    void extractPrimaryArgFallsBackToSorted() {
        var result = PermissionRule.extractPrimaryArg(Map.of("pattern", "*.java"));
        assertTrue(result.isPresent());
        assertEquals("*.java", result.get());
    }

    @Test
    void extractPrimaryArgEmpty() {
        assertFalse(PermissionRule.extractPrimaryArg(Map.of()).isPresent());
        assertFalse(PermissionRule.extractPrimaryArg(null).isPresent());
    }

    @Test
    void matchesWindowsBackslashPath() {
        assertTrue(PermissionRule.matches(
                "read_file(C:/Users/project/**)", "read_file",
                Map.of("file_path", "C:\\Users\\project\\src\\Main.java")));
    }

    @Test
    void matchesWindowsPatternWithBackslash() {
        assertTrue(PermissionRule.matches(
                "read_file(C:\\Users\\project\\**)", "read_file",
                Map.of("file_path", "C:\\Users\\project\\src\\Main.java")));
    }

    @Test
    void matchesMixedSeparators() {
        assertTrue(PermissionRule.matches(
                "read_file(C:\\Users\\project/**)", "read_file",
                Map.of("file_path", "C:/Users/project/src/Main.java")));
    }

    @Test
    void matchesWindowsExactPath() {
        assertTrue(PermissionRule.matches(
                "read_file(C:\\Users\\project\\a.txt)", "read_file",
                Map.of("file_path", "C:/Users/project/a.txt")));
    }

    @Test
    void globMatchHandlesDoubleStarAloneWithoutCrashing() {
        assertTrue(PermissionRule.globMatch("**", ""));
        assertTrue(PermissionRule.globMatch("**", "file.txt"));
        assertTrue(PermissionRule.globMatch("**", "src/main/java/Main.java"));
        assertTrue(PermissionRule.matches("read_file(**)", "read_file", Map.of("file_path", "a/b/c.txt")));
    }

    @Test
    void globMatchPrefixStarDoesNotStripPrecedingChar() {
        assertTrue(PermissionRule.globMatch("foo*", "foobar"));
        assertTrue(PermissionRule.globMatch("foo*", "foo"));
        assertFalse(PermissionRule.globMatch("foo*", "fbar"));
        assertFalse(PermissionRule.globMatch("foo*", "fo"));
    }

    @Test
    void globMatchDirectorySingleAndDoubleStar() {
        assertTrue(PermissionRule.globMatch("src/**", "src"));
        assertTrue(PermissionRule.globMatch("src/**", "src/a.java"));
        assertTrue(PermissionRule.globMatch("src/**", "src/a/b/c.java"));
        assertFalse(PermissionRule.globMatch("src/**", "src2/a.java"));

        assertTrue(PermissionRule.globMatch("src/*", "src/a.java"));
        assertFalse(PermissionRule.globMatch("src/*", "src/a/b.java"));
        assertFalse(PermissionRule.globMatch("src/*", "other/a.java"));
    }

    @Test
    void globMatchCommandSpacesAndQuestionMark() {
        assertTrue(PermissionRule.globMatch("git *", "git status"));
        assertTrue(PermissionRule.globMatch("git *", "git log -n 5"));
        assertTrue(PermissionRule.matches(
                "run_bash_command(git *)", "run_bash_command",
                Map.of("command", "git diff src/Main.java")));
        assertTrue(PermissionRule.matches(
                "run_bash_command(git *)", "run_bash_command",
                Map.of("command", "git checkout feature/foo")));
        assertFalse(PermissionRule.globMatch("git *", "gitstatus"));
        assertFalse(PermissionRule.globMatch("git *", "git status\nrm -rf /"));

        assertTrue(PermissionRule.globMatch("a?c", "abc"));
        assertTrue(PermissionRule.globMatch("a?c", "a1c"));
        assertFalse(PermissionRule.globMatch("a?c", "ac"));
        assertFalse(PermissionRule.globMatch("a?c", "abbc"));
        assertFalse(PermissionRule.globMatch("a?c", "a/c"));
    }

    @Test
    void globMatchEscapesRegexMetacharactersAndNormalizesBackslashes() {
        assertTrue(PermissionRule.globMatch("file.txt", "file.txt"));
        assertFalse(PermissionRule.globMatch("file.txt", "filextxt"));
        assertTrue(PermissionRule.globMatch("dir\\sub\\*", "dir/sub/file.txt"));
        assertFalse(PermissionRule.globMatch("dir\\sub\\*", "dir/sub/nested/file.txt"));
        assertTrue(PermissionRule.globMatch("dir\\**", "dir\\a\\b\\c"));
    }
}
