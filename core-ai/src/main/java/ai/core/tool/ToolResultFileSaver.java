package ai.core.tool;

import ai.core.llm.domain.FunctionCall;
import ai.core.sandbox.Sandbox;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Saves oversized or {@code save_to_file}-requested tool results to the sandbox or local workspace.
 *
 * @author stephen
 */
final class ToolResultFileSaver {
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolResultFileSaver.class);

    /**
     * Removes {@code save_to_file} from the arguments and returns the file to write. The approval step does not look at
     * it, so a tool that does not declare it must not reach the local disk.
     */
    static String takeSaveToFile(ToolCall tool, FunctionCall functionCall, Map<String, Object> args, Sandbox sandbox) {
        var requested = extractSaveToFile(args);
        if (requested == null) return null;
        functionCall.function.arguments = JsonUtil.toJson(args);
        return sandbox != null || isDeclaredBy(tool) ? requested : null;
    }

    static boolean isDeclaredBy(ToolCall tool) {
        return "mcp".equals(tool.sourceType) || "api".equals(tool.sourceType) || "self-harness".equals(tool.sourceType);
    }

    static String extractSaveToFile(Map<String, Object> args) {
        var value = args.remove(ToolCall.SAVE_TO_FILE_PARAM);
        if (value == null) return null;
        var saveToFile = value.toString();
        if (saveToFile.isBlank() || "auto".equals(saveToFile)) {
            return "/workspace/tool_result_" + timestamp() + ".json";
        }
        if (!saveToFile.startsWith("/")) {
            return "/workspace/" + saveToFile;
        }
        return saveToFile;
    }

    static ToolCallResult saveResultToFile(String filePath, ToolCallResult result, Sandbox sandbox, String toolName) {
        var content = result.getResult();
        if (content == null) return result;
        if (content.length() > ToolCall.MAX_SAVE_TO_FILE_SIZE) {
            double mb = content.length() / (1024.0 * 1024.0);
            return result.withResult(String.format(
                    "save_to_file failed: result size (%.1f MB) exceeds limit (10 MB). Use pagination or filtering to reduce result size.", mb));
        }
        try {
            var pretty = prettyContent(content);
            writeFile(sandbox, filePath, pretty.getBytes(StandardCharsets.UTF_8));
            var schemaJson = ToolResultFormatter.buildSchemaJson(content);
            if (schemaJson != null) {
                var schemaPath = filePath.replaceAll("\\.json$", "") + ".schema.json";
                writeFile(sandbox, schemaPath, schemaJson.getBytes(StandardCharsets.UTF_8));
            }
            return result.withResult(ToolResultFormatter.buildSaveResultMessage(content, filePath));
        } catch (Exception e) {
            LOGGER.warn("save_to_file failed for tool {}, falling back to inline result", toolName, e);
            return result;
        }
    }

    private static void writeFile(Sandbox sandbox, String path, byte[] bytes) throws Exception {
        if (sandbox != null) {
            sandbox.uploadFile(path, bytes);
            return;
        }
        var localPath = path.startsWith("/workspace/") ? path.substring("/workspace/".length()) : path;
        Files.write(Path.of(localPath), bytes);
    }

    private static String timestamp() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
    }

    private static String prettyContent(String content) {
        try {
            var parsed = JsonUtil.OBJECT_MAPPER.readValue(content, Object.class);
            return JsonUtil.OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(parsed);
        } catch (JsonProcessingException ignored) {
            return content;
        }
    }

    private ToolResultFileSaver() {
    }
}
