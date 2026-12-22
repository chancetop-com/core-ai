package ai.core.server.gateway;

import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.ResponseFormat;
import ai.core.llm.domain.RoleType;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * Applies a model's response-format capability to a request. JSON-mode-only models (declared in
 * the model config, or learned from a runtime rejection) get json_object plus the schema in the
 * system prompt instead of upstream json_schema validation.
 *
 * @author stephen
 */
final class GatewayResponseFormat {
    static CompletionRequest forAttempt(CompletionRequest source) {
        if (!isJsonSchema(source)) return source;
        var messages = new ArrayList<>(source.messages);
        for (int i = 0; i < messages.size(); i++) {
            var msg = messages.get(i);
            if (msg.role == RoleType.SYSTEM) {
                messages.set(i, Message.of(new Message.MessageRecord(msg.role, msg.content, msg.reasoningContent, msg.name, msg.toolCallId, msg.toolCalls)));
            }
        }
        return source.withMessages(messages);
    }

    static void apply(CompletionRequest request, GatewayModelConfig modelConfig) {
        if (!isJsonSchema(request)) return;
        var jsonModeOnly = modelConfig != null
                && (GatewayModelService.RESPONSE_FORMAT_JSON_OBJECT.equals(modelConfig.responseFormat)
                || ResponseFormatRuntimeOverrides.isJsonModeOnly(modelConfig.modelId));
        if (!jsonModeOnly) return;
        downgrade(request);
    }

    static boolean isJsonSchema(CompletionRequest request) {
        return request.responseFormat != null
                && GatewayModelService.RESPONSE_FORMAT_JSON_SCHEMA.equals(request.responseFormat.type);
    }

    static boolean canDowngrade(CompletionRequest request, RuntimeException error) {
        return isJsonSchema(request) && JsonSchemaRejection.matches(error);
    }

    static void downgrade(CompletionRequest request) {
        var schema = request.responseFormat.jsonSchema;
        var schemaJson = schema == null || schema.schema == null ? null : JsonUtil.toJson(schema.schema);
        request.responseFormat = ResponseFormat.jsonObject();
        if (schemaJson == null) return;
        appendSystemInstruction(request, "Return a JSON object that conforms to the following JSON schema:\n" + schemaJson);
    }

    private static void appendSystemInstruction(CompletionRequest request, String instruction) {
        var systemMessage = request.messages.stream()
                .filter(message -> message.role == RoleType.SYSTEM)
                .findFirst();
        if (systemMessage.isPresent()) {
            var message = systemMessage.get();
            // message content is immutable (List.of), replace it with a mutable copy before appending
            message.content = new ArrayList<>(message.content == null ? List.of() : message.content);
            message.content.add(Content.of(instruction));
            return;
        }
        request.messages = new ArrayList<>(request.messages);
        request.messages.addFirst(Message.of(RoleType.SYSTEM, instruction));
    }

    private GatewayResponseFormat() {
    }
}
