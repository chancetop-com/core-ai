package ai.core.session.checkpoint;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.AssistantMessage;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.tool.tools.EditFileTool;
import ai.core.tool.tools.WriteFileTool;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link FileCheckpointLifecycle} integration including subagent inheritance,
 * fail-open safety, and end-to-end multi-turn {@link Agent} execution with rewind.
 *
 * @author Stephen
 */
class FileCheckpointLifecycleTest {
    private static Choice toolCallChoice(FunctionCall... calls) {
        var msg = new AssistantMessage();
        msg.content = "";
        msg.toolCalls = List.of(calls);
        return Choice.of(FinishReason.TOOL_CALLS, msg.toMessage());
    }

    private static Choice textChoice(String text) {
        var msg = new AssistantMessage();
        msg.content = text;
        return Choice.of(FinishReason.STOP, msg.toMessage());
    }

    @Test
    void inheritsInSubagentAndFailsOpenOnMalformedArguments(@TempDir Path tempDir) throws Exception {
        var workspace = tempDir.resolve("ws");
        var storage = tempDir.resolve("storage");
        Files.createDirectories(workspace);
        var file = workspace.resolve("sub.txt");
        Files.writeString(file, "before-subagent", StandardCharsets.UTF_8);

        var checkpointer = new WorkspaceFileCheckpointer(storage, "sess-sub", workspace);
        var lifecycle = new FileCheckpointLifecycle(checkpointer);
        assertTrue(lifecycle.inheritInSubagent());

        lifecycle.beginTurn("turn-main");
        var subContext = ExecutionContext.builder()
                .sessionId("subagent:worker-1")
                .customVariables(Map.of("workspace", workspace.toString()))
                .build();

        lifecycle.beforeAgentRun(null, subContext);
        assertEquals("turn-main", lifecycle.activeTurnId());

        lifecycle.beforeTool(FunctionCall.of("c1", "function", "edit_file", "{not-valid-json"), subContext);
        lifecycle.beforeTool(FunctionCall.of("c2", "function", "hash_edit_file",
                JsonUtil.toJson(Map.of("edits", List.of(Map.of("path", "sub.txt"))))), subContext);
        Files.writeString(file, "after-subagent", StandardCharsets.UTF_8);

        var report = checkpointer.rewindTurn("turn-main");
        assertEquals(1, report.restoredFiles().size());
        assertEquals("before-subagent", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void endToEndAgentWritesAndEditsAcrossTwoTurnsAndRewindsCleanly(@TempDir Path tempDir) throws Exception {
        var workspace = tempDir.resolve("ws");
        var storage = tempDir.resolve("storage");
        Files.createDirectories(workspace);

        var existingFile = workspace.resolve("notes.txt");
        var turn2Created = workspace.resolve("created-in-turn2.txt");
        Files.writeString(existingFile, "line-0\n", StandardCharsets.UTF_8);

        var checkpointer = new WorkspaceFileCheckpointer(storage, "sess-e2e", workspace);
        var lifecycle = new FileCheckpointLifecycle(checkpointer);

        var turn1EditArgs = JsonUtil.toJson(Map.of(
                "file_path", existingFile.toString(),
                "old_string", "line-0",
                "new_string", "line-1"
        ));
        var turn2EditArgs = JsonUtil.toJson(Map.of(
                "file_path", existingFile.toString(),
                "old_string", "line-1",
                "new_string", "line-2"
        ));
        var turn2WriteArgs = JsonUtil.toJson(Map.of(
                "file_path", turn2Created.toString(),
                "content", "created-content"
        ));

        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("call-1", "function", EditFileTool.TOOL_NAME, turn1EditArgs)),
                textChoice("turn 1 done"),
                toolCallChoice(
                        FunctionCall.of("call-2", "function", EditFileTool.TOOL_NAME, turn2EditArgs),
                        FunctionCall.of("call-3", "function", WriteFileTool.TOOL_NAME, turn2WriteArgs)
                ),
                textChoice("turn 2 done")
        ));

        var context = ExecutionContext.builder()
                .sessionId("sess-e2e")
                .customVariables(Map.of("workspace", workspace.toString()))
                .build();
        var agent = Agent.builder()
                .name("checkpoint-test-agent")
                .llmProvider(provider)
                .toolCalls(List.of(WriteFileTool.builder().build(), EditFileTool.builder().build()))
                .executionContext(context)
                .build();
        agent.addLifecycle(lifecycle);
        agent.setAuthenticated(true);

        lifecycle.beginTurn("turn-1");
        assertEquals("turn 1 done", agent.run("update notes for turn 1", context));
        assertEquals("line-1\n", Files.readString(existingFile, StandardCharsets.UTF_8));

        lifecycle.beginTurn("turn-2");
        assertEquals("turn 2 done", agent.run("edit notes and create new file", context));
        assertEquals("line-2\n", Files.readString(existingFile, StandardCharsets.UTF_8));
        assertEquals("created-content", Files.readString(turn2Created, StandardCharsets.UTF_8));

        var turn2Report = checkpointer.rewindTurn("turn-2");
        assertEquals(1, turn2Report.restoredFiles().size());
        assertEquals(1, turn2Report.deletedFiles().size());
        assertEquals("line-1\n", Files.readString(existingFile, StandardCharsets.UTF_8));
        assertFalse(Files.exists(turn2Created));

        var turn1Report = checkpointer.rewindTurn("turn-1");
        assertEquals(1, turn1Report.restoredFiles().size());
        assertEquals("line-0\n", Files.readString(existingFile, StandardCharsets.UTF_8));
    }

    private static final class ScriptedLLMProvider extends LLMProvider {
        private final Queue<Choice> responses;

        ScriptedLLMProvider(List<Choice> responses) {
            super(new LLMProviderConfig("test-model", 0.0, null));
            this.responses = new ArrayDeque<>(responses);
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            var choice = responses.poll();
            if (choice == null) choice = textChoice("done");
            return CompletionResponse.of(List.of(choice), new Usage(10, 5, 15));
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return doCompletion(request);
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "scripted";
        }
    }
}
