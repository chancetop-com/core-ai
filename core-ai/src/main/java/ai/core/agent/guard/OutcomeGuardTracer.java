package ai.core.agent.guard;

import ai.core.telemetry.Tracer;
import ai.core.telemetry.TracerRegistry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;

/**
 * @author Lim Chen
 */
final class OutcomeGuardTracer {
    static Span start(Tracer override) {
        var tracer = override == null ? TracerRegistry.getAgentTracer() : override;
        return tracer == null ? Span.getInvalid() : tracer.startSpan("agent.outcome_rubric_guard");
    }

    static void finish(Span span, OutcomeRubricGuardConfig config, OutcomeGuardResult result, boolean fallback, long durationMs) {
        span.setAttribute("guard.status", result.status().name());
        span.setAttribute("guard.iteration", result.iterationsUsed());
        span.setAttribute("guard.grader_mode", config.graderMode().name());
        span.setAttribute("guard.schema_valid", Boolean.TRUE.equals(result.schemaValid()));
        span.setAttribute("guard.native_format_degraded", result.nativeResponseFormatDegraded());
        span.setAttribute("guard.evidence_truncated", result.evidenceTruncated());
        span.setAttribute("guard.probe_count", config.probes().size());
        span.setAttribute("guard.llm_fallback_triggered", fallback);
        span.setAttribute("guard.on_error_policy", config.onGraderError().name());
        span.setAttribute("guard.duration_ms", durationMs);
        if (result.status() == GuardStatus.GRADER_ERROR) span.setStatus(StatusCode.ERROR);
    }

    private OutcomeGuardTracer() {
    }
}
