package ai.core.cli.antigravity;

import ai.core.llm.domain.FunctionCall;
import ai.core.tool.tools.EditFileTool;
import ai.core.tool.tools.GlobFileTool;
import ai.core.tool.tools.GrepFileTool;
import ai.core.tool.tools.ReadFileTool;
import ai.core.tool.tools.ShellCommandTool;
import ai.core.tool.tools.WebFetchTool;
import ai.core.tool.tools.WebSearchTool;
import ai.core.tool.tools.WriteFileTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Presents agy's tool calls as the core-ai tools that do the same, so clients show their diffs and the user's saved
 * permission rules cover them. A tool without a counterpart keeps its own name and arguments.
 *
 * @author xander
 */
final class AgyTools {
    /** Holds what has no counterpart: whoever approves the call has to see all of it. */
    private static final String OTHER = "other";
    private static final Set<String> NOISE = Set.of("WaitMsBeforeAsync", "toolAction", "toolSummary", "Edits", "ReplacementChunks");

    /** The name of the counterpart, or null when the arguments are not the ones this version knows. */
    private static final Map<String, Function<AgyTools, String>> TOOLS = Map.ofEntries(
            Map.entry("run_command", AgyTools::command),
            Map.entry("read_file", AgyTools::read),
            Map.entry("view_file", AgyTools::read),
            Map.entry("write_file", AgyTools::write),
            Map.entry("write_to_file", AgyTools::write),
            Map.entry("edit_file", AgyTools::edit),
            Map.entry("replace_file_content", AgyTools::edit),
            Map.entry("multi_replace_file_content", AgyTools::edit),
            Map.entry("grep_search", tools -> tools.search(GrepFileTool.TOOL_NAME, "Query")),
            Map.entry("find_by_name", tools -> tools.search(GlobFileTool.TOOL_NAME, "Pattern")),
            Map.entry("search_web", tools -> tools.copy("query", "Query", "query") ? WebSearchTool.TOOL_NAME : null),
            Map.entry("read_url_content", tools -> tools.copy("url", "Url") ? WebFetchTool.TOOL_NAME : null));

    static FunctionCall toFunctionCall(JsonNode toolCall) {
        var input = toolCall.path("rawInput").isObject() ? toolCall.path("rawInput") : toolCall.path("args");
        var name = toolCall.path("name").asText("");
        var tools = new AgyTools(input);
        var mapping = TOOLS.get(name);
        var mapped = mapping == null ? null : mapping.apply(tools);
        var title = toolCall.path("title").asText(toolCall.path("kind").asText("tool"));
        var ownArguments = input.isObject() ? input : AcpConnection.object();
        return FunctionCall.of(toolCall.path("toolCallId").asText(), "function",
                mapped != null ? mapped : name.isBlank() ? title : name,
                (mapped != null ? tools.withOther() : ownArguments).toString());
    }

    static boolean isDaemon(JsonNode toolCall) {
        var input = toolCall.path("rawInput").isObject() ? toolCall.path("rawInput") : toolCall.path("args");
        return input.path("IsDaemon").asBoolean(false);
    }

    /** What a finished call returned, as text. */
    static String result(JsonNode update) {
        var output = update.path("rawOutput");
        if (output.isTextual()) return output.asText();
        if (output.path("output").isTextual()) return output.path("output").asText();
        var text = new StringBuilder();
        for (var part : update.path("content")) {
            var line = "diff".equals(part.path("type").asText())
                    ? "Changed " + part.path("path").asText()
                    : part.path("content").path("text").asText("");
            if (!line.isBlank()) text.append(text.isEmpty() ? "" : "\n").append(line);
        }
        return text.toString();
    }

    private final JsonNode input;
    private final ObjectNode arguments = AcpConnection.object();
    private final Set<String> used = new HashSet<>(NOISE);

    private AgyTools(JsonNode input) {
        this.input = input;
    }

    private String command() {
        if (!copy("command", "CommandLine")) return null;
        copy("workspace", "Cwd", "WorkingDirectory");
        var summary = input.path("toolSummary").asText("");
        if (!summary.isBlank()) arguments.put("description", summary);
        var daemon = input.path("IsDaemon");
        if (daemon.isBoolean()) {
            used.add("IsDaemon");
            if (daemon.asBoolean()) arguments.put("is_daemon", true);
        }
        return ShellCommandTool.TOOL_NAME;
    }

    private String read() {
        return copy("file_path", "Path", "AbsolutePath") ? ReadFileTool.TOOL_NAME : null;
    }

    private String write() {
        if (!copy("file_path", "Path", "AbsolutePath", "TargetFile")) return null;
        return copy("content", "Content", "CodeContent") ? WriteFileTool.TOOL_NAME : null;
    }

    private String search(String tool, String query) {
        if (!copy("pattern", query)) return null;
        copy("path", "SearchPath", "SearchDirectory", "Path");
        return tool;
    }

    private String edit() {
        if (!copy("file_path", "Path", "AbsolutePath", "TargetFile")) return null;
        var edits = input.path("Edits").isArray() ? input.path("Edits") : input.path("ReplacementChunks");
        if (edits.size() > 1) {
            var list = arguments.putArray("edits");
            for (var edit : edits) replacement(edit, list.addObject());
            return EditFileTool.TOOL_NAME;
        }
        replacement(edits.isEmpty() ? input : edits.get(0), arguments);
        if (!arguments.has("new_string")) return null;
        if (arguments.has("old_string")) return EditFileTool.TOOL_NAME;
        // a replacement for nothing in particular is the whole new file
        arguments.set("content", arguments.remove("new_string"));
        return WriteFileTool.TOOL_NAME;
    }

    private void replacement(JsonNode edit, ObjectNode target) {
        copy(edit, target, "old_string", "Target", "TargetContent");
        copy(edit, target, "new_string", "Replacement", "ReplacementContent");
    }

    private boolean copy(String name, String... sources) {
        return copy(input, arguments, name, sources);
    }

    private boolean copy(JsonNode from, ObjectNode target, String name, String... sources) {
        var found = List.of(sources).stream().filter(source -> from.path(source).isTextual()).findFirst();
        found.ifPresent(source -> {
            used.add(source);
            target.put(name, from.path(source).asText());
        });
        return found.isPresent();
    }

    private ObjectNode withOther() {
        var other = AcpConnection.object();
        for (var field : input.properties()) {
            if (!used.contains(field.getKey())) other.set(field.getKey(), field.getValue());
        }
        if (!other.isEmpty()) arguments.set(OTHER, other);
        return arguments;
    }
}
