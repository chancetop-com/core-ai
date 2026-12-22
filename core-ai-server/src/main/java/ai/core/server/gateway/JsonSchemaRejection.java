package ai.core.server.gateway;

import ai.core.llm.ResponseFormatRejection;

/**
 * Recognizes an upstream rejection of the json_schema response format itself (models that only
 * accept json_object). An invalid schema must keep surfacing as an error: only messages that
 * reject the response_format type are matched, never schema validation failures.
 *
 * @author stephen
 */
final class JsonSchemaRejection {
    static boolean matches(Throwable error) {
        return ResponseFormatRejection.matches(error);
    }

    private JsonSchemaRejection() {
    }
}
