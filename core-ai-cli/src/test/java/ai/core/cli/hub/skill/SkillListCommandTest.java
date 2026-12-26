package ai.core.cli.hub.skill;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class SkillListCommandTest {
    private static final String UNREACHABLE_SERVER = "http://127.0.0.1:1";

    @TempDir
    Path workspace;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private String userDir;
    private PrintStream stdout;

    @BeforeEach
    void enterWorkspace() {
        userDir = System.getProperty("user.dir");
        stdout = System.out;
        System.setProperty("user.dir", workspace.toString());
        System.setOut(new PrintStream(output, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void leaveWorkspace() {
        System.setProperty("user.dir", userDir);
        System.setOut(stdout);
    }

    @Test
    void listHubSkillWhenServerIsUnreachable() throws IOException {
        var skillDir = Files.createDirectories(workspace.resolve(".core-ai/skills/demo"));
        Files.writeString(skillDir.resolve("SKILL.md"), "---\nname: demo\ndescription: demo skill\n---\n\nbody\n");
        var digest = new LocalSkillScanner().scan(SkillLocations.workspaceSkillsDir()).getFirst().digest();
        SkillHubMarker.write(skillDir, new SkillHubMarker.Marker("team/demo", "skill-1", digest, UNREACHABLE_SERVER, null, null));

        int exitCode = new CommandLine(new SkillListCommand())
                .execute("--workspace", "--server", UNREACHABLE_SERVER, "--api-key", "test-key");

        assertEquals(0, exitCode);
        var text = output.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("team/demo"), text);
        assertTrue(text.contains("unmodified"), text);
    }
}
