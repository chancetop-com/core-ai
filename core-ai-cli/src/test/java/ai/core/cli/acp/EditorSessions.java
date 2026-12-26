package ai.core.cli.acp;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.context.CompressionConfig;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.session.FileSessionPersistence;
import ai.core.session.InMemoryToolPermissionStore;
import ai.core.session.TurnPersistence;
import ai.core.session.transcript.CommittedContextLog;
import ai.core.session.transcript.LlmContextLogRecorder;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptMetadata;
import ai.core.session.transcript.TranscriptProjection;
import ai.core.session.transcript.TranscriptReader;
import ai.core.session.transcript.TranscriptRecord;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.session.transcript.TranscriptStore;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.mockito.Mockito;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Editor sessions with a scripted model, run by the same classes as in the real editor process. Their files
 * are read the way the desktop and the terminal do.
 *
 * @author xander
 */
final class EditorSessions {
    private static final Logger LOGGER = LoggerFactory.getLogger(EditorSessions.class);

    static Supplier<CompletionResponse> text(String text) {
        return () -> CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, text))), new Usage(10, 5, 15));
    }

    static Supplier<CompletionResponse> call(String id) {
        return () -> CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "looking", null, null,
                List.of(FunctionCall.of(id, "function", "look", "{}"))))), new Usage(10, 5, 15));
    }

    static Supplier<CompletionResponse> failure(String message) {
        return () -> {
            throw new IllegalStateException(message);
        };
    }

    /** The questions of a chat; null stands for a turn that has none. */
    static List<String> questions(List<TranscriptRecord> records) {
        return ofKind(records, TranscriptKinds.TURN_START).stream()
                .map(record -> String.valueOf(record.objects("inputs").getFirst().get("text"))).toList();
    }

    static List<String> answers(List<TranscriptRecord> records) {
        return ofKind(records, TranscriptKinds.ASSISTANT_TEXT).stream().map(record -> record.text("text")).toList();
    }

    static List<TranscriptRecord> ofKind(List<TranscriptRecord> records, String kind) {
        return records.stream().filter(record -> kind.equals(record.kind)).toList();
    }

    /** What the user asked as the model still knows it, without the notes that a stop leaves. */
    static List<String> asked(Agent agent) {
        return agent.getMessages().stream().filter(message -> message.role == RoleType.USER).map(Message::getTextContent)
                .filter(Objects::nonNull).filter(text -> !text.startsWith("<system-reminder>")).toList();
    }

    final SyncPromptContext editor = Mockito.mock(SyncPromptContext.class);
    private final Path dir;
    private final ScriptedProvider provider = new ScriptedProvider();
    private final AcpPromptHandler handler;

    EditorSessions(Path dir) {
        this.dir = dir;
        this.handler = new AcpPromptHandler(new AcpSlashCommandHandler(dir), new LLMProviders());
    }

    AcpSession create(String id) {
        return session(id, false, true);
    }

    AcpSession load(String id) {
        return session(id, true, true);
    }

    /** A session that asks the user before it runs a tool. */
    AcpSession createAsking(String id) {
        return session(id, false, false);
    }

    @SafeVarargs
    final AcpSchema.PromptResponse prompt(AcpSession session, String prompt, Supplier<CompletionResponse>... answers) {
        provider.next.clear();
        for (var answer : answers) provider.next.add(answer);
        return handler.handle(session, prompt, editor);
    }

    @SafeVarargs
    final String command(AcpSession session, String command, Supplier<CompletionResponse>... answers) {
        var reply = new ArrayList<String>();
        var listening = Mockito.mock(SyncPromptContext.class);
        Mockito.doAnswer(call -> reply.add(((AcpSchema.TextContent) ((AcpSchema.AgentMessageChunk) call.getArgument(1)).content()).text()))
                .when(listening).sendUpdate(Mockito.any(), Mockito.any());
        for (var answer : answers) provider.next.add(answer);
        handler.handle(session, command, listening);
        return String.join("", reply);
    }

    /**
     * What an editor left behind before it wrote a transcript: every question has an answer, except for those that
     * begin with "stopped" or "failed". Their messages stay in the snapshot, but the context log leaves them out.
     */
    void olderEditorChat(String id, String... questions) {
        var persistence = new FileSessionPersistence(dir.toString());
        var agent = agent(id, persistence);
        AcpSessionLoader.restore(agent, persistence, id);
        var log = LlmContextLogRecorder.attachToAgent(dir, id, agent, null, agent.hasUserMessage());
        for (var question : questions) {
            log.onStatusChange(StatusChangeEvent.of(id, SessionStatus.RUNNING));
            provider.next.clear();
            provider.next.add(() -> {
                if (question.startsWith("stopped")) agent.cancel();
                if (question.startsWith("stopped") || question.startsWith("failed")) throw new IllegalStateException("no answer");
                return text("answer to " + question).get();
            });
            agent.resetCancellation();
            try {
                log.onTurnComplete(TurnCompleteEvent.of(id, agent.run(question)));
            } catch (RuntimeException e) {
                log.onTurnComplete(TurnCompleteEvent.cancelled(id, ""));
            }
            TurnPersistence.save(agent, id, LOGGER, "test");
        }
        log.close();
    }

    /** What a desktop of before did with such a chat when it only showed it: it noted how many messages to show by position. */
    void olderDesktopLook(String id) {
        var persistence = new FileSessionPersistence(dir.toString());
        var agent = agent(id, persistence);
        AcpSessionLoader.restore(agent, persistence, id);
        try (var store = TranscriptStore.open(dir, id)) {
            var start = new TranscriptRecord();
            start.seq = 1;
            start.kind = TranscriptKinds.SESSION_START;
            start.put("projection_through", (long) agent.getMessages().size());
            start.put("projection_fingerprint", TranscriptProjection.fingerprint(agent.getMessages()));
            store.append(start);
            var recorder = new TranscriptRecorder(store, new TranscriptMetadata("ws", "test", "desktop", () -> "m", null), () -> agent.getMessages().size(), null);
            LlmContextLogRecorder.attachToAgent(dir, id, agent, recorder, true).close();
        }
    }

    List<TranscriptRecord> shown(String id) {
        var persistence = new FileSessionPersistence(dir.toString());
        var agent = agent(id, persistence);
        AcpSessionLoader.restore(agent, persistence, id);
        try (var store = TranscriptStore.open(dir, id)) {
            var recorder = new TranscriptRecorder(store, new TranscriptMetadata("ws", "test", "desktop", () -> "m", null), () -> agent.getMessages().size(), null);
            recorder.sessionStart(agent.getMessages(), CommittedContextLog.read(dir, id));
            return new ArrayList<>(new TranscriptReader(store).visibleRecords());
        }
    }

    private AcpSession session(String id, boolean load, boolean autoApprove) {
        var persistence = new FileSessionPersistence(dir.toString());
        var agent = agent(id, persistence);
        AcpSessionLoader.restore(agent, persistence, id);
        var recorder = new AcpSessionRecorder(dir, id, dir, agent);
        if (load) recorder.openExisting();
        return AcpSession.of(agent, persistence, null, recorder, autoApprove, new InMemoryToolPermissionStore());
    }

    private Agent agent(String id, FileSessionPersistence persistence) {
        var agent = Agent.builder().name("test").llmProvider(provider).persistenceProvider(persistence).systemPrompt("system")
                .toolCalls(List.of(new LookTool())).maxTurn(5).compression(new CompressionConfig(Boolean.TRUE, 0.8, 1, 30, 1000, null)).build();
        agent.setExecutionContext(ExecutionContext.builder().sessionId(id).build());
        return agent;
    }

    private static final class LookTool extends ToolCall {
        LookTool() {
            setName("look");
            setDescription("looks something up");
            setParameters(List.of());
            setNeedAuth(Boolean.FALSE);
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed("something");
        }

        @Override
        public String getSourceType() {
            return "mcp";
        }
    }

    private static final class ScriptedProvider extends LLMProvider {
        private final Deque<Supplier<CompletionResponse>> next = new ArrayDeque<>();

        ScriptedProvider() {
            super(new LLMProviderConfig("mock-model", 0.7, "mock-embedding-model"));
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            return next.remove().get();
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            var response = doCompletion(request);
            var text = response.choices.getFirst().message.content;
            if (text != null) callback.onChunk(text);
            callback.onComplete();
            return response;
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "scripted";
        }
    }
}
