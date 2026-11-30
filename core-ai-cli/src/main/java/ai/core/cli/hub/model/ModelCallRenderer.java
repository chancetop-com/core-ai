package ai.core.cli.hub.model;

import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;

/**
 * Prints a {@link ModelCallResult}: the answer text (or the parsed structured output, pretty-printed)
 * on stdout with usage metadata on stderr in human mode, or the single-line JSON envelope in
 * {@code --json} mode. Structured output that is not valid JSON exits with {@link HubExitCodes#TOOL_ERROR}.
 *
 * @author stephen
 */
class ModelCallRenderer {
    int render(ModelCallResult result, boolean json, boolean quiet) {
        if (json) {
            HubRenderer.printJson(result.toJson());
            return result.failed() ? HubExitCodes.TOOL_ERROR : HubExitCodes.SUCCESS;
        }
        ConsoleWriter.println(stdout(result));
        if (!quiet) ConsoleWriter.printError(metadata(result));
        if (result.failed()) {
            ConsoleWriter.printError("error: " + result.outputError());
            return HubExitCodes.TOOL_ERROR;
        }
        return HubExitCodes.SUCCESS;
    }

    private String stdout(ModelCallResult result) {
        if (result.output() == null) return result.content() == null ? "" : result.content();
        try {
            return JsonUtil.OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(result.output());
        } catch (JsonProcessingException e) {
            return result.content();
        }
    }

    private String metadata(ModelCallResult result) {
        var builder = new StringBuilder(128).append("model=").append(result.model());
        if (result.finishReason() != null) builder.append(" finish_reason=").append(result.finishReason());
        if (result.inputTokens() != null) builder.append(" input_tokens=").append(result.inputTokens());
        if (result.outputTokens() != null) builder.append(" output_tokens=").append(result.outputTokens());
        return builder.toString();
    }
}
