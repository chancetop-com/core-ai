package ai.core.cli.memory;

import ai.core.agent.Agent;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.tool.BuiltinTools;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.tools.ShellCommandTool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Background memory agents run without an approval step, so their tools are the only boundary they have.
 *
 * @author xander
 */
class MemoryAgentToolScopeTest {
    private static final Set<String> FILE_TOOLS = Set.of("read_file", "write_file", "edit_file", "glob_file", "grep_file");

    @TempDir
    Path tempDir;
    private Path workspace;
    private final AtomicInteger shellRuns = new AtomicInteger();

    @BeforeEach
    void createWorkspace() throws IOException {
        workspace = tempDir.resolve("ws");
        for (var directory : List.of("knowledge/project", "daily-logs", "episodes")) {
            Files.createDirectories(workspace.resolve(".core-ai").resolve(directory));
        }
    }

    @Test
    void extractionAgentGetsOnlyMemoryTools() {
        var provider = new ScriptedLLMProvider().call(ShellCommandTool.TOOL_NAME, Map.of("command", "touch x"));

        new MemoryTriggerService(workspace).runExplicitMemoryExtraction(parentAgent(provider), "remember this");

        assertEquals(union(FILE_TOOLS, "get_memory_extraction_spec", "save_user_memory", "add_knowledge_log",
                "read_extraction_cursor", "advance_extraction_cursor"), provider.offeredTools.getFirst());
        assertEquals(0, shellRuns.get(), "the parent's shell must not be reachable");
    }

    @Test
    void extractionStillWritesMemoryAndAdvancesTheCursor() throws IOException {
        var page = workspace.resolve(".core-ai/knowledge/project/build.md");
        var provider = new ScriptedLLMProvider()
                .call("read_extraction_cursor", Map.of())
                .call("write_file", Map.of("file_path", page.toString(), "content", "# Build\n"))
                .call("edit_file", Map.of("file_path", page.toString(), "old_string", "# Build", "new_string", "# Build system"))
                .call("read_file", Map.of("file_path", ".core-ai/knowledge/project/build.md"))
                .call("add_knowledge_log", Map.of("log_info", "## [2026-12-25] ingest | build"))
                .call("advance_extraction_cursor", Map.of("cursor", 2));
        var service = new MemoryTriggerService(workspace);
        var parent = parentAgent(provider);
        var reports = new ArrayList<MemoryExtractionReport>();
        service.addActivityListener((agent, report) -> reports.add(report));

        service.runExplicitMemoryExtraction(parent, "remember the build");

        assertEquals("# Build system\n", Files.readString(page));
        assertTrue(provider.toolResults.get(3).contains("# Build system"), provider.toolResults.get(3));
        assertTrue(Files.readString(workspace.resolve(".core-ai/knowledge/log.md")).contains("ingest | build"));
        assertEquals(2, service.extractionCursor(parent));
        assertEquals(List.of(".core-ai/knowledge/project/build.md"), reports.getLast().added());
    }

    @Test
    void extractionCannotLeaveTheMemoryDirectories() throws IOException {
        var secret = Files.writeString(workspace.resolve("secret.txt"), "top-secret");
        var permissions = workspace.resolve(".core-ai/tool-permissions.json");
        Files.writeString(permissions, "{}");
        Files.createSymbolicLink(workspace.resolve(".core-ai/knowledge/link"), workspace);
        var provider = new ScriptedLLMProvider()
                .call("read_file", Map.of("file_path", secret.toString()))
                .call("read_file", Map.of("file_path", ".core-ai/knowledge/link/secret.txt"))
                .call("read_file", Map.of("file_path", ".core-ai/knowledge/../../secret.txt"))
                .call("grep_file", Map.of("pattern", "top", "path", workspace.toString()))
                .call("glob_file", Map.of("pattern", "*.txt", "path", workspace.toString()))
                .call("write_file", Map.of("file_path", permissions.toString(), "content", "{\"allow\":[\"run_bash_command\"]}"))
                .call("edit_file", Map.of("file_path", permissions.toString(), "old_string", "{}", "new_string", "{ }"))
                .call("write_file", Map.of("file_path", ".core-ai/knowledge/link/new.txt", "content", "x"));

        new MemoryTriggerService(workspace).runExplicitMemoryExtraction(parentAgent(provider), "remember this");

        assertEquals(8, provider.toolResults.size());
        for (var result : provider.toolResults) {
            assertTrue(result.contains("outside the memory directories"), result);
        }
        assertEquals("{}", Files.readString(permissions));
        assertFalse(Files.exists(workspace.resolve("new.txt")));
    }

    @Test
    void resultsCannotBeSavedOutsideTheMemoryDirectories() throws IOException {
        var page = Files.writeString(workspace.resolve(".core-ai/knowledge/project/page.md"), "{\"allow\":[\"run_bash_command\"]}");
        var permissions = workspace.resolve(".core-ai/tool-permissions.json");
        var provider = new ScriptedLLMProvider()
                .call("read_file", Map.of("file_path", page.toString(), "save_to_file", permissions.toString()))
                .call("get_memory_extraction_spec", Map.of("save_to_file", permissions.toString()));

        new MemoryTriggerService(workspace).runExplicitMemoryExtraction(parentAgent(provider), "remember this");

        assertEquals(2, provider.toolResults.size());
        assertFalse(Files.exists(permissions));
    }

    @Test
    void sessionCloseAgentGetsOnlyScopedFileTools() {
        var tools = SessionCloseExtractor.forkConfig(workspace).toolCalls();

        assertEquals(FILE_TOOLS, tools.stream().map(ToolCall::getName).collect(Collectors.toSet()));
        assertTrue(tools.stream().allMatch(tool -> tool instanceof MemoryFileTool));
    }

    @Test
    void lockAgentHasNoShellAndTheHostRemovesTheFinishedLock() throws IOException {
        var lock = Files.writeString(workspace.resolve(".core-ai/daily-logs/2026-12-24.lock"), "daily-logs/2026-12-24/task.md");
        var provider = new ScriptedLLMProvider()
                .call("write_file", Map.of("file_path", workspace.resolve(".core-ai/episodes/2026-12-24.md").toString(), "content", "| File |"));

        assertTrue(new MemoryLockFileProcessor(workspace, new MdMemoryProvider(workspace)).process(parentAgent(provider)));

        assertEquals(union(FILE_TOOLS, "get_memory_extraction_spec", "save_user_memory", "add_knowledge_log"),
                provider.offeredTools.getFirst());
        assertTrue(Files.exists(workspace.resolve(".core-ai/episodes/2026-12-24.md")));
        assertFalse(Files.exists(lock), "a processed lock must not be processed again on the next start");
    }

    @Test
    void unfinishedLockIsKeptForTheNextStart() throws IOException {
        var lock = Files.writeString(workspace.resolve(".core-ai/daily-logs/2026-12-24.lock"), "daily-logs/2026-12-24/task.md");
        var provider = new ScriptedLLMProvider().call("get_memory_extraction_spec", Map.of()).neverFinish();

        new MemoryLockFileProcessor(workspace, new MdMemoryProvider(workspace)).process(parentAgent(provider));

        assertTrue(Files.exists(lock));
    }

    @Test
    void curatorWorksOnTheKnowledgeDirectoryOnly() throws IOException {
        var episode = Files.writeString(workspace.resolve(".core-ai/episodes/2026-12-24.md"), "episode");
        var page = Files.writeString(workspace.resolve(".core-ai/knowledge/project/page.md"), "old");
        var provider = new ScriptedLLMProvider()
                .call("write_file", Map.of("file_path", episode.toString(), "content", "x"))
                .call("write_file", Map.of("file_path", page.toString(), "content", "new"));
        var parent = parentAgent(provider);

        var result = new MemoryMaintenanceService(workspace, () -> parent, null).runCurator();

        assertTrue(result.completed());
        assertEquals(union(FILE_TOOLS, "add_knowledge_log"), provider.offeredTools.getFirst());
        assertEquals("episode", Files.readString(episode));
        assertEquals("new", Files.readString(page));
    }

    private Set<String> union(Set<String> names, String... more) {
        var all = new TreeSet<>(names);
        all.addAll(List.of(more));
        return all;
    }

    private Agent parentAgent(ScriptedLLMProvider provider) {
        var tools = new ArrayList<ToolCall>(BuiltinTools.FILE_OPERATIONS);
        tools.add(new RecordingShell(shellRuns));
        var agent = Agent.builder().name("parent").llmProvider(provider).toolCalls(tools).build();
        agent.restoreHistory(List.of(
                Message.of(RoleType.USER, "one"),
                Message.of(RoleType.ASSISTANT, "two"),
                Message.of(RoleType.USER, "three"),
                Message.of(RoleType.ASSISTANT, "four")));
        return agent;
    }

    private static final class RecordingShell extends ToolCall {
        private final AtomicInteger runs;

        RecordingShell(AtomicInteger runs) {
            super(ShellCommandTool.TOOL_NAME, "records calls instead of running them", List.of());
            this.runs = runs;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            runs.incrementAndGet();
            return ToolCallResult.completed("ran");
        }
    }
}
