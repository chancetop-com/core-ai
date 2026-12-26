package ai.core.cli.memory;

import ai.core.agent.Agent;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class SessionCloseExtractorTest {
    private static final int TURN_LIMIT = 7;

    @TempDir
    Path workspace;
    private Path dailyLogs;

    @BeforeEach
    void createDailyLogs() throws IOException {
        dailyLogs = Files.createDirectories(workspace.resolve(".core-ai/daily-logs"));
    }

    @Test
    void promptKeepsExtractionSpecLiteralAndFillsEveryPlaceholder() throws IOException {
        var today = LocalDate.now(MemoryTriggerService.getTimezone()).toString();
        Files.writeString(Files.createDirectories(dailyLogs.resolve(today)).resolve("earlier-task.md"), "earlier");

        var prompt = SessionCloseExtractor.buildCloseExtractionPrompt(workspace, 2, 4);

        assertTrue(prompt.contains(MemoryExtractionSpecs.EXTRACTION_SPEC), prompt);
        assertTrue(prompt.contains("85% on dataset X"), prompt);
        assertTrue(prompt.indexOf("85% on dataset X") < prompt.indexOf("## Today"), prompt);
        assertTrue(prompt.contains("Date: " + today), prompt);
        assertTrue(prompt.contains("  - earlier-task.md"), prompt);
        assertTrue(prompt.contains("create `.core-ai/daily-logs/" + today + ".lock`"), prompt);
        assertTrue(prompt.contains("## Workspace\n" + workspace.toAbsolutePath() + "\n"), prompt);
        assertTrue(prompt.contains("Messages 0–1 have been extracted (cursor=2, total=4)."), prompt);
        assertTrue(prompt.contains("Current datetime: " + today), prompt);
        assertTrue(prompt.contains("Max turns: 5 "), prompt);
    }

    @Test
    void promptSaysNothingWasExtractedWhenTheCursorIsUnset() {
        for (int cursor : new int[]{-1, 0}) {
            var prompt = SessionCloseExtractor.buildCloseExtractionPrompt(workspace, cursor, 4);

            assertTrue(prompt.contains("No messages have been extracted yet (total=4)."), prompt);
            assertFalse(prompt.contains("Messages 0–"), prompt);
        }
    }

    @Test
    void closingASessionWritesTheDailyLogAndTheLock() throws IOException {
        var log = dailyLogs.resolve("2026-12-26/fix-build.md");
        var lock = dailyLogs.resolve("2026-12-26.lock");
        var provider = new ScriptedLLMProvider()
                .call("write_file", Map.of("file_path", log.toString(), "content", "## Context\nbroken build\n"))
                .call("write_file", Map.of("file_path", ".core-ai/daily-logs/2026-12-26.lock", "content", "daily-logs/2026-12-26/fix-build.md\n"));

        SessionCloseExtractor.onSessionClose(agentWithTurns(provider, 2), workspace, true, true, null);

        assertEquals(3, provider.offeredTools.size(), "two tool calls and the closing answer");
        assertEquals("## Context\nbroken build\n", Files.readString(log));
        assertEquals("daily-logs/2026-12-26/fix-build.md\n", Files.readString(lock));
    }

    @Test
    void closeAgentStopsAtTheTurnLimit() {
        var provider = new ScriptedLLMProvider().call("glob_file", Map.of("pattern", "*.md")).neverFinish();

        SessionCloseExtractor.onSessionClose(agentWithTurns(provider, 2), workspace, true, true, null);

        assertEquals(TURN_LIMIT, provider.offeredTools.size());
    }

    @Test
    void doesNotRunWhenDailyLogsOrMemoryAreOff() throws IOException {
        var provider = writingProvider();
        var agent = agentWithTurns(provider, 2);

        SessionCloseExtractor.onSessionClose(agent, workspace, true, false, null);
        SessionCloseExtractor.onSessionClose(agent, workspace, false, true, null);

        assertNothingHappened(provider);
    }

    @Test
    void doesNotRunForASingleTurnSession() throws IOException {
        var provider = writingProvider();

        SessionCloseExtractor.onSessionClose(agentWithTurns(provider, 1), workspace, true, true, null);

        assertNothingHappened(provider);
    }

    private ScriptedLLMProvider writingProvider() {
        return new ScriptedLLMProvider()
                .call("write_file", Map.of("file_path", ".core-ai/daily-logs/2026-12-26.lock", "content", "x"));
    }

    private void assertNothingHappened(ScriptedLLMProvider provider) throws IOException {
        assertTrue(provider.offeredTools.isEmpty(), "the model must not be called");
        try (Stream<Path> files = Files.list(dailyLogs)) {
            assertFalse(files.findAny().isPresent());
        }
    }

    private Agent agentWithTurns(ScriptedLLMProvider provider, int turns) {
        var agent = Agent.builder().name("parent").llmProvider(provider).build();
        agent.restoreHistory(List.of(
                Message.of(RoleType.USER, "one"),
                Message.of(RoleType.ASSISTANT, "two"),
                Message.of(RoleType.USER, "three"),
                Message.of(RoleType.ASSISTANT, "four")));
        var service = MemoryTriggerService.getInstance(workspace);
        for (int i = 0; i < turns; i++) service.onTurnComplete(agent);
        return agent;
    }
}
