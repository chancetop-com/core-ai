package ai.core.server.session.fork;

import ai.core.agent.ExecutionContext;
import ai.core.server.domain.ChatSession;
import ai.core.server.memory.AgentMemoryService;
import ai.core.server.memory.ExtractMemoryNowTool;
import ai.core.server.session.SessionReadService;
import ai.core.server.session.SessionRegistry;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.service.TraceAccessControl;
import ai.core.server.trace.service.TraceVisibility;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Verifies internal-derived session scope guardrails across registry, session read, trace access,
 * and memory extraction tools.
 *
 * @author xander
 */
class SessionForkGuardrailsTest {
    @Test
    void blocksInternalDerivedSessionsAcrossRegistryReadTraceAndMemoryTools() {
        var sessionStore = new SessionForkTestDoubles.InMemorySessionStore();
        var internal = new ChatSession();
        internal.id = "s-hidden";
        internal.userId = "u1";
        internal.agentId = "agent-a";
        internal.source = "api";
        internal.internalAccessScope = ChatSession.SCOPE_INTERNAL_DERIVED;
        internal.createdAt = ZonedDateTime.now();
        sessionStore.insertIfAbsent(internal);

        var registry = new SessionRegistry();
        SessionForkTestDoubles.injectField(registry, "chatSessionStore", sessionStore);
        assertThrows(NotFoundException.class, () -> registry.requireUserVisible("s-hidden", "u1"));
        assertFalse(registry.softDelete("u1", "s-hidden"));

        var readService = new SessionReadService();
        SessionForkTestDoubles.injectField(readService, "sessionRegistry", registry);
        SessionForkTestDoubles.injectField(readService, "chatMessageStore", new SessionForkTestDoubles.InMemoryMessageStore());
        assertNull(readService.read("u1", "s-hidden", 5));

        var traceControl = new TraceAccessControl();
        SessionForkTestDoubles.injectField(traceControl, "chatSessionStore", sessionStore);
        var trace = new Trace();
        trace.sessionId = "s-hidden";
        trace.userId = "u1";
        assertTrue(traceControl.isInternalDerivedSession("s-hidden"));
        assertFalse(traceControl.canRead(trace, "u1", TraceVisibility.all()));

        var memoryService = mock(AgentMemoryService.class);
        var tool = new ExtractMemoryNowTool("agent-a", memoryService);
        var ctx = ExecutionContext.builder().sessionId("s-hidden").userId("u1")
                .customVariable(ChatSession.CTX_INTERNAL_DERIVED, Boolean.TRUE).build();
        var result = tool.execute("{\"focus\":\"secret internal note\"}", ctx);
        assertFalse(result.isCompleted());
        verifyNoInteractions(memoryService);
    }
}
