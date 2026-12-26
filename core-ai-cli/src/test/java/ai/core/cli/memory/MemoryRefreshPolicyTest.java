package ai.core.cli.memory;

import ai.core.agent.Agent;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies prompt-cache-safe memory refresh behavior across dirty marking, TTL expiry,
 * cold/resumed sessions, fingerprint guarding, and compression boundaries.
 *
 * @author stephen
 */
@SuppressFBWarnings("ES_COMPARING_STRINGS_WITH_EQ")
class MemoryRefreshPolicyTest {

    @TempDir
    Path tempDir;

    @Test
    void markAllAgentsDirtyMarksActiveAgentWithoutMutatingSystemMessage() throws IOException {
        var workspace = tempDir.resolve("ws-dirty");
        initWorkspaceMemory(workspace, "initial memory");
        var service = new MemoryTriggerService(workspace);
        var agent = agentWithSystemMemory("active", "initial memory");
        service.init(agent);
        service.awaitLockProcessing();
        service.onModelRequest(agent);

        writeUserMemory(workspace, "updated memory");
        String originalSystemText = agent.getMessages().getFirst().content.getFirst().text;
        String originalAppendix = agent.getSystemPromptAppendix();

        service.markAllAgentsDirty();

        assertSame(originalSystemText, agent.getMessages().getFirst().content.getFirst().text);
        assertSame(originalAppendix, agent.getSystemPromptAppendix());
        assertTrue(service.state(agent).memoryDirty.get());
    }

    @Test
    void refreshMemoryIfDueSkipsWithinTtlAndAppliesAfterTtl() throws IOException {
        var workspace = tempDir.resolve("ws-ttl");
        initWorkspaceMemory(workspace, "initial memory");
        var service = new MemoryTriggerService(workspace);
        var agent = agentWithSystemMemory("ttl-agent", "initial memory");
        service.init(agent);
        service.awaitLockProcessing();
        service.onModelRequest(agent);

        writeUserMemory(workspace, "fresh after ttl");
        service.markAllAgentsDirty();
        var state = service.state(agent);
        long lastReq = state.lastModelRequestEpochMs.get();
        String originalSystemText = agent.getMessages().getFirst().content.getFirst().text;
        String originalAppendix = agent.getSystemPromptAppendix();

        service.refreshMemoryIfDue(agent,
                Instant.ofEpochMilli(lastReq + MemoryRefreshPolicy.MEMORY_REFRESH_TTL_SECONDS * 1000L - 1));

        assertTrue(state.memoryDirty.get());
        assertSame(originalSystemText, agent.getMessages().getFirst().content.getFirst().text);
        assertSame(originalAppendix, agent.getSystemPromptAppendix());

        service.refreshMemoryIfDue(agent,
                Instant.ofEpochMilli(lastReq + MemoryRefreshPolicy.MEMORY_REFRESH_TTL_SECONDS * 1000L + 1));

        assertFalse(state.memoryDirty.get());
        assertTrue(agent.getMessages().getFirst().content.getFirst().text.contains("fresh after ttl"));
        assertTrue(agent.getSystemPromptAppendix().contains("fresh after ttl"));
    }

    @Test
    void refreshMemoryIfDueAppliesImmediatelyWhenModelNeverRequested() throws IOException {
        var workspace = tempDir.resolve("ws-resume");
        initWorkspaceMemory(workspace, "initial memory");
        var service = new MemoryTriggerService(workspace);
        var agent = agentWithSystemMemory("resumed", "initial memory");
        service.init(agent);
        service.awaitLockProcessing();

        writeUserMemory(workspace, "resumed memory update");
        service.state(agent).memoryDirty.set(true);

        service.refreshMemoryIfDue(agent, Instant.now());

        assertFalse(service.state(agent).memoryDirty.get());
        assertTrue(agent.getMessages().getFirst().content.getFirst().text.contains("resumed memory update"));
        assertTrue(agent.getSystemPromptAppendix().contains("resumed memory update"));
    }

    @Test
    void applyFreshMemoryRespectsContentFingerprint() throws IOException {
        var workspace = tempDir.resolve("ws-fingerprint");
        initWorkspaceMemory(workspace, "stable memory");
        var service = new MemoryTriggerService(workspace);
        var agent = agentWithSystemMemory("fp-agent", "stable memory");
        service.init(agent);
        service.awaitLockProcessing();
        var state = service.state(agent);

        String originalAppendix = agent.getSystemPromptAppendix();
        String originalSystemText = agent.getMessages().getFirst().content.getFirst().text;
        state.memoryDirty.set(true);

        boolean appliedUnchanged = service.applyFreshMemory(agent, state, "test-unchanged");

        assertFalse(appliedUnchanged);
        assertFalse(state.memoryDirty.get());
        assertSame(originalAppendix, agent.getSystemPromptAppendix());
        assertSame(originalSystemText, agent.getMessages().getFirst().content.getFirst().text);

        writeUserMemory(workspace, "changed memory");
        boolean appliedChanged = service.applyFreshMemory(agent, state, "test-changed");

        assertTrue(appliedChanged);
        assertNotEquals(originalAppendix, agent.getSystemPromptAppendix());
        assertTrue(agent.getSystemPromptAppendix().contains("changed memory"));
        assertTrue(agent.getMessages().getFirst().content.getFirst().text.contains("changed memory"));
    }

    @Test
    void compressionBoundaryRefreshesOnlyOnCompletedAndHonorsFingerprint() throws IOException {
        var workspace = tempDir.resolve("ws-compression");
        initWorkspaceMemory(workspace, "baseline memory");
        var service = new MemoryTriggerService(workspace);
        var textDuringSummarization = new AtomicReference<String>();
        var appendixDuringSummarization = new AtomicReference<String>();
        var inspectOnSummary = new AtomicBoolean(false);
        var agentRef = new AtomicReference<Agent>();

        var provider = new SummaryStubLLMProvider(() -> {
            // background extraction shares this provider and may call it after COMPLETED refreshed the memory
            if (inspectOnSummary.get() && !service.isExtractionRunningOnCurrentThread()) {
                var a = agentRef.get();
                textDuringSummarization.set(a.getMessages().getFirst().content.getFirst().text);
                appendixDuringSummarization.set(a.getSystemPromptAppendix());
            }
        });
        var agent = Agent.builder()
                .name("compress-agent")
                .llmProvider(provider)
                .compression(true)
                .build();
        agentRef.set(agent);
        seedMessagesForCompression(agent, "baseline memory");
        service.init(agent);
        service.awaitLockProcessing();

        String originalSystemText = agent.getMessages().getFirst().content.getFirst().text;
        String originalAppendix = agent.getSystemPromptAppendix();

        var unchangedCompressed = agent.getCompression().forceCompress(agent.getMessages());
        assertTrue(unchangedCompressed.size() < agent.getMessages().size());
        assertSame(originalSystemText, agent.getMessages().getFirst().content.getFirst().text,
                "COMPLETED must not rewrite messages[0] when memory fingerprint is unchanged");
        assertSame(originalAppendix, agent.getSystemPromptAppendix(),
                "COMPLETED must not rewrite systemPromptAppendix when memory fingerprint is unchanged");

        writeUserMemory(workspace, "post-compression memory");
        inspectOnSummary.set(true);

        var updatedCompressed = agent.getCompression().forceCompress(agent.getMessages());
        assertTrue(updatedCompressed.size() < agent.getMessages().size());
        assertSame(originalSystemText, textDuringSummarization.get(),
                "STARTED must not rewrite messages[0]");
        assertSame(originalAppendix, appendixDuringSummarization.get(),
                "STARTED must not rewrite systemPromptAppendix");
        assertTrue(agent.getMessages().getFirst().content.getFirst().text.contains("post-compression memory"));
        assertTrue(agent.getSystemPromptAppendix().contains("post-compression memory"));
    }

    @Test
    void resumedSessionRefreshesStaleSystemMessageOnTheFirstTurn() throws IOException {
        var workspace = tempDir.resolve("ws-resume-stale");
        initWorkspaceMemory(workspace, "memory written while the session was closed");
        var service = new MemoryTriggerService(workspace);
        var agent = agentWithSystemMemory("resumed-stale", "memory persisted with the session");
        service.init(agent);
        service.awaitLockProcessing();

        service.reconcileLoadedMemory(agent);
        service.refreshMemoryIfDue(agent);

        assertTrue(agent.getMessages().getFirst().content.getFirst().text
                .contains("memory written while the session was closed"));
    }

    @Test
    void resumedSessionKeepsTheSystemMessageWhenItAlreadyMatchesDisk() throws IOException {
        var workspace = tempDir.resolve("ws-resume-fresh");
        initWorkspaceMemory(workspace, "memory persisted with the session");
        var persisted = new MdMemoryProvider(workspace).load();
        var service = new MemoryTriggerService(workspace);
        var agent = agentWithSystemMemory("resumed-fresh", persisted);
        service.init(agent);
        service.awaitLockProcessing();
        String originalSystemText = agent.getMessages().getFirst().content.getFirst().text;

        service.reconcileLoadedMemory(agent);
        service.refreshMemoryIfDue(agent);

        assertSame(originalSystemText, agent.getMessages().getFirst().content.getFirst().text);
    }

    private void initWorkspaceMemory(Path workspace, String content) throws IOException {
        writeUserMemory(workspace, content);
        MemoryIndexMaintainer.reconcile(workspace);
    }

    private void writeUserMemory(Path workspace, String content) throws IOException {
        var page = workspace.resolve(".core-ai/knowledge/user/prefs.md");
        var parent = page.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(page, "# Prefs\n" + content + "\n");
    }

    private Agent agentWithSystemMemory(String name, String memoryText) {
        var agent = Agent.builder().name(name).llmProvider(new SummaryStubLLMProvider(null)).build();
        String block = "prefix\n<memories>\n" + memoryText + "\n</memories>\nsuffix";
        agent.setSystemPromptAppendix(block);
        agent.getMessages().add(Message.of(RoleType.SYSTEM, block));
        return agent;
    }

    private void seedMessagesForCompression(Agent agent, String memoryText) {
        String block = "prefix\n<memories>\n" + memoryText + "\n</memories>\nsuffix";
        agent.setSystemPromptAppendix(block);
        agent.getMessages().add(Message.of(RoleType.SYSTEM, block));
        for (int i = 1; i <= 10; i++) {
            agent.getMessages().add(Message.of(RoleType.USER, "user message " + i));
            agent.getMessages().add(Message.of(RoleType.ASSISTANT, "assistant reply " + i));
        }
    }

    private static final class SummaryStubLLMProvider extends LLMProvider {
        private final Runnable beforeReply;

        private SummaryStubLLMProvider(Runnable beforeReply) {
            super(new LLMProviderConfig("stub", 0.0, "stub-embedding"));
            this.beforeReply = beforeReply;
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            if (beforeReply != null) beforeReply.run();
            var message = Message.of(RoleType.ASSISTANT, "Summary of earlier turns.");
            var choice = Choice.of(FinishReason.STOP, message);
            return CompletionResponse.of(List.of(choice), new Usage(10, 5, 15));
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return doCompletion(request);
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            return null;
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            return null;
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            return null;
        }

        @Override
        public String name() {
            return "stub";
        }
    }
}
