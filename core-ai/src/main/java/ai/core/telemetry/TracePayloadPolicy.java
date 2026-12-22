package ai.core.telemetry;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;

/**
 * @author Lim Chen
 */
public final class TracePayloadPolicy {
    private static final ContextKey<Boolean> METADATA_ONLY = ContextKey.named("core-ai.run.metadata-only");

    public static Scope metadataOnly() {
        return Context.current().with(METADATA_ONLY, Boolean.TRUE).makeCurrent();
    }

    static boolean includePayloads() {
        return !Boolean.TRUE.equals(Context.current().get(METADATA_ONLY));
    }

    static void recordFailure(Span span, Exception error) {
        if (includePayloads()) {
            span.setStatus(StatusCode.ERROR, error.getMessage());
            span.recordException(error);
        } else {
            span.setStatus(StatusCode.ERROR, error.getClass().getSimpleName());
        }
    }

    private TracePayloadPolicy() {
    }
}
