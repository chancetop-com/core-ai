package ai.core.server.evaluation.store;

/**
 * Audit trail persistence for evaluation lifecycle actions.
 *
 * @author stephen
 */
public interface EvalAuditStore {
    void record(String evaluationId, String runId, String actorId, String eventType, String detail);
}
