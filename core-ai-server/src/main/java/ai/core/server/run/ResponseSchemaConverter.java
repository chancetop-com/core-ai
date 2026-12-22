package ai.core.server.run;

import ai.core.agent.guard.JsonSchemaResponseFormatConverter;
import ai.core.llm.domain.ResponseFormat;

/**
 * @author stephen
 */
public class ResponseSchemaConverter {
    public static boolean isObjectSchema(String schema) {
        return JsonSchemaResponseFormatConverter.isObjectSchema(schema);
    }

    public static ResponseFormat fromJsonSchema(String schema) {
        return fromJsonSchema(schema, false);
    }

    public static ResponseFormat fromJsonSchema(String schema, boolean strict) {
        return JsonSchemaResponseFormatConverter.fromJsonSchema(schema, strict);
    }

    public static ResponseFormat fromJsonSchema(Object schema) {
        return fromJsonSchema(schema, false);
    }

    public static ResponseFormat fromJsonSchema(Object schema, boolean strict) {
        return JsonSchemaResponseFormatConverter.fromJsonSchema(schema, strict);
    }
}
