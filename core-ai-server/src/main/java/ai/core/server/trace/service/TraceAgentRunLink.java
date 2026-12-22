package ai.core.server.trace.service;

import ai.core.server.trace.domain.Trace;

/**
 * Resolves the server-side agent run behind a trace: the run root span carries {@code core_ai.run_id}
 * (kept in trace metadata as {@code agent_run_id}) and {@code session.id = run:<runId>}.
 *
 * @author stephen
 */
public final class TraceAgentRunLink {
    private static final String RUN_SESSION_PREFIX = "run:";

    public static String runIdOf(Trace trace) {
        if (trace == null) return null;
        var runId = trace.metadata != null ? trace.metadata.get(OTLPTraceMetadata.AGENT_RUN_ID) : null;
        if (runId != null && !runId.isBlank()) return runId;
        var sessionId = trace.sessionId;
        if (sessionId != null && sessionId.startsWith(RUN_SESSION_PREFIX) && sessionId.length() > RUN_SESSION_PREFIX.length()) {
            return sessionId.substring(RUN_SESSION_PREFIX.length());
        }
        return null;
    }

    private TraceAgentRunLink() {
    }
}
