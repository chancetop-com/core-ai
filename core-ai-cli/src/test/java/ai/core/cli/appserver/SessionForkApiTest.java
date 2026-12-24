package ai.core.cli.appserver;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.FileSessionPersistence;
import ai.core.session.transcript.LlmContextLogStore;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests local app-server {@code session/fork} RPC behavior including workspace trust enforcement,
 * title resolution, turn cutoffs, and prompt dispatch via {@link SessionRunApi}.
 *
 * @author xander
 */
class SessionForkApiTest {
    @SuppressFBWarnings("RFI_SET_ACCESSIBLE")
    private static void setField(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @TempDir
    Path sessionsDir;

    private EngineBootstrap bootstrap;
    private EngineSessionRegistry registry;
    private SessionRunApi runApi;
    private SessionForkApi api;

    @BeforeEach
    void setUp() throws Exception {
        bootstrap = mock(EngineBootstrap.class);
        registry = mock(EngineSessionRegistry.class);
        runApi = mock(SessionRunApi.class);
        setField(EngineBootstrap.class, bootstrap, "sessionsDir", sessionsDir);
        setField(EngineBootstrap.class, bootstrap, "sessionPersistence", new FileSessionPersistence(sessionsDir.toString()));
        setField(EngineSessionRegistry.class, registry, "intake", new EngineQuiesce());
        api = new SessionForkApi(bootstrap, registry, runApi);
    }

    @Test
    void forksPersistedSessionWithoutPromptAndSetsTitle() {
        seedLocalSession("cli-src-1");
        when(registry.sessionTitle("cli-src-1")).thenReturn("Refactor Plan");

        var params = Params.object()
                .put("sessionId", "cli-src-1")
                .put("upToTurnSeq", 1L);
        var result = api.fork(params);

        var childId = result.path("sessionId").asText();
        assertNotEquals("cli-src-1", childId);
        assertEquals("Fork of Refactor Plan", result.path("title").asText());
        assertEquals("cli-src-1", result.path("forkedFromSessionId").asText());
        assertEquals(1L, result.path("forkedTurnSeq").asLong());
        assertEquals(2, result.path("messageCount").asInt());
        assertFalse(result.path("promptDispatched").asBoolean());
        verify(bootstrap, never()).requireTrusted(anyString());
        verify(registry).setTitle(childId, "Fork of Refactor Plan");
        verify(runApi, never()).send(any());
    }

    @Test
    void enforcesWorkspaceTrustAndRoutesInitialPromptThroughRunApi() {
        seedLocalSession("cli-src-2");
        doThrow(RpcException.business("WORKSPACE_UNTRUSTED", "untrusted"))
                .when(bootstrap).requireTrusted(anyString());

        var untrustedParams = Params.object()
                .put("sessionId", "cli-src-2")
                .put("prompt", "Continue analysis");
        assertThrows(RpcException.class, () -> api.fork(untrustedParams));
        verify(runApi, never()).send(any());

        var trustedBootstrap = mock(EngineBootstrap.class);
        try {
            setField(EngineBootstrap.class, trustedBootstrap, "sessionsDir", sessionsDir);
            setField(EngineBootstrap.class, trustedBootstrap, "sessionPersistence",
                    new FileSessionPersistence(sessionsDir.toString()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        var trustedApi = new SessionForkApi(trustedBootstrap, registry, runApi);
        var sendResp = Params.object().put("requestId", "req-99");
        when(runApi.send(any())).thenReturn(sendResp);

        var trustedParams = Params.object()
                .put("sessionId", "cli-src-2")
                .put("title", "Custom Fork")
                .put("prompt", "Summarize turn 1");
        var result = trustedApi.fork(trustedParams);

        assertTrue(result.path("promptDispatched").asBoolean());
        assertEquals("req-99", result.path("initialCommandId").asText());
        assertEquals("Custom Fork", result.path("title").asText());
        verify(trustedBootstrap).requireTrusted(anyString());
        verify(registry).setTitle(eq(result.path("sessionId").asText()), eq("Custom Fork"));
        verify(runApi).send(any());
    }

    @Test
    void rejectsUnknownSourceSession() {
        var params = Params.object().put("sessionId", "cli-missing-999");
        var err = assertThrows(RpcException.class, () -> api.fork(params));
        assertTrue(err.getMessage().contains("session not found"));
    }

    private void seedLocalSession(String sessionId) {
        try (var store = LlmContextLogStore.open(sessionsDir, sessionId)) {
            var u1 = store.appendMessage("t1", Message.of(RoleType.USER, "hello"), false);
            var a1 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, "hi"), false);
            store.appendTurnCommit("t1", u1.seq(), a1.seq(), 2L, false);

            var u2 = store.appendMessage("t2", Message.of(RoleType.USER, "next"), false);
            var a2 = store.appendMessage("t2", Message.of(RoleType.ASSISTANT, "done"), false);
            store.appendTurnCommit("t2", u2.seq(), a2.seq(), 4L, false);
        }
    }
}
