package ai.core.session.permission;

import ai.core.agent.ExecutionContext;
import ai.core.tool.tools.AskUserTool;
import ai.core.tool.tools.AsyncTaskOutputTool;
import ai.core.tool.tools.EditFileTool;
import ai.core.tool.tools.GlobFileTool;
import ai.core.tool.tools.GrepFileTool;
import ai.core.tool.tools.HashEditFileTool;
import ai.core.tool.tools.HashReadFileTool;
import ai.core.tool.tools.MemoryRecallTool;
import ai.core.tool.tools.PresentChoicesTool;
import ai.core.tool.tools.ReadFileTool;
import ai.core.tool.tools.ReadSkillResourceTool;
import ai.core.tool.tools.SearchSkillsTool;
import ai.core.tool.tools.ShellCommandTool;
import ai.core.tool.tools.SkillTool;
import ai.core.tool.tools.ToolActivationTool;
import ai.core.tool.tools.WebFetchTool;
import ai.core.tool.tools.WebSearchTool;
import ai.core.tool.tools.WriteFileTool;
import ai.core.tool.tools.WriteTodoTaskTool;
import ai.core.tool.tools.WriteTodosTool;
import ai.core.utils.ReadOnlyCommandChecker;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Policy classifier for read-only modes ({@link PermissionMode#PLAN}, {@link PermissionMode#READ_ONLY})
 * and workspace edit auto-approval ({@link PermissionMode#ACCEPT_EDITS}).
 *
 * @author Stephen
 */
public final class PermissionModePolicy {
    private static final String POWERSHELL_TOOL_NAME = "run_powershell_command";
    private static final String BUILTIN_SOURCE_TYPE = "builtin";
    private static final Set<String> READ_ONLY_HTTP_METHODS = Set.of("GET", "HEAD");
    private static final Set<String> FILE_EDIT_TOOLS = Set.of(
            WriteFileTool.TOOL_NAME,
            EditFileTool.TOOL_NAME,
            HashEditFileTool.TOOL_NAME
    );
    private static final Set<String> READ_ONLY_TOOLS = Set.of(
            ReadFileTool.TOOL_NAME,
            HashReadFileTool.TOOL_NAME,
            GlobFileTool.TOOL_NAME,
            GrepFileTool.TOOL_NAME,
            "list_files",
            WebSearchTool.TOOL_NAME,
            WriteTodosTool.WT_TOOL_NAME,
            WriteTodoTaskTool.TOOL_NAME_CREATE,
            WriteTodoTaskTool.TOOL_NAME_UPDATE,
            WriteTodoTaskTool.TOOL_NAME_LIST,
            WriteTodoTaskTool.TOOL_NAME_GET,
            AskUserTool.TOOL_NAME,
            PresentChoicesTool.TOOL_NAME,
            ToolActivationTool.TOOL_NAME,
            "skill",
            SkillTool.TOOL_NAME,
            SearchSkillsTool.TOOL_NAME,
            ReadSkillResourceTool.TOOL_NAME,
            "memory_recall",
            MemoryRecallTool.TOOL_NAME,
            AsyncTaskOutputTool.TOOL_NAME,
            "wait"
    );

    public static boolean isAllowedInReadOnlyMode(String toolName, Map<String, Object> arguments) {
        return isAllowedInReadOnlyMode(toolName, arguments, null);
    }

    public static boolean isAllowedInReadOnlyMode(String toolName, Map<String, Object> arguments, ExecutionContext context) {
        if (toolName == null || toolName.isBlank()) return false;
        if (FILE_EDIT_TOOLS.contains(toolName)) return false;
        if (isNonBuiltinRegisteredTool(toolName, context)) return false;
        if (READ_ONLY_TOOLS.contains(toolName)) return true;

        var safeArgs = arguments == null ? Map.<String, Object>of() : arguments;
        if (WebFetchTool.TOOL_NAME.equals(toolName)) {
            return READ_ONLY_HTTP_METHODS.contains(WebFetchTool.requestMethod(safeArgs));
        }
        if (ShellCommandTool.TOOL_NAME.equals(toolName) || POWERSHELL_TOOL_NAME.equals(toolName)) {
            return isReadOnlyShellCall(toolName, safeArgs);
        }
        return false;
    }

    public static boolean isFileEditTool(String toolName) {
        return toolName != null && FILE_EDIT_TOOLS.contains(toolName);
    }

    public static boolean isWorkspaceEditAllowed(String toolName, Map<String, Object> arguments, ExecutionContext context) {
        if (!isFileEditTool(toolName)) return false;
        if (isNonBuiltinRegisteredTool(toolName, context)) return false;
        var workspaceRoot = resolveWorkspaceRoot(context);
        if (workspaceRoot == null) return true;
        var targets = extractTargetPaths(toolName, arguments);
        if (targets.isEmpty()) return true;
        for (var target : targets) {
            if (!isPathInsideWorkspace(target, workspaceRoot)) return false;
        }
        return true;
    }

    public static String blockedMessage(PermissionMode mode, String toolName) {
        if (mode == PermissionMode.PLAN) {
            return "[PLAN_MODE] Tool '" + toolName
                    + "' cannot modify files or execute mutating commands while in PLAN mode."
                    + " Continue gathering read-only context and present your plan for approval first.";
        }
        return "[READ_ONLY_MODE] Tool '" + toolName + "' is blocked while in READ_ONLY mode.";
    }

    private static boolean isReadOnlyShellCall(String toolName, Map<String, Object> arguments) {
        if (PermissionRule.isReadOnly(toolName, arguments)) return true;
        var command = arguments.get("command");
        return command instanceof String cmd && !cmd.isBlank() && ReadOnlyCommandChecker.isReadOnly(cmd);
    }

    private static boolean isNonBuiltinRegisteredTool(String toolName, ExecutionContext context) {
        if (context == null || context.getToolRegistry() == null) return false;
        for (var tool : context.getToolRegistry().latestToolCalls()) {
            if (toolName.equalsIgnoreCase(tool.getName())) {
                return !BUILTIN_SOURCE_TYPE.equalsIgnoreCase(tool.getSourceType());
            }
        }
        return false;
    }

    private static Path resolveWorkspaceRoot(ExecutionContext context) {
        if (context == null) return null;
        var workspace = context.getCustomVariable("workspace");
        if (workspace instanceof Path path) {
            return path.toAbsolutePath().normalize();
        }
        if (workspace instanceof String text && !text.isBlank()) {
            try {
                return Path.of(text).toAbsolutePath().normalize();
            } catch (InvalidPathException e) {
                return null;
            }
        }
        return null;
    }

    private static List<String> extractTargetPaths(String toolName, Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) return List.of();
        var targets = new ArrayList<String>();
        addIfNonBlank(targets, arguments.get("file_path"));
        if (HashEditFileTool.TOOL_NAME.equals(toolName)) {
            addHashEditPaths(targets, arguments.get("edits"));
        }
        return targets;
    }

    private static void addHashEditPaths(List<String> targets, Object rawEdits) {
        if (!(rawEdits instanceof List<?> list)) return;
        for (var item : list) {
            if (item instanceof Map<?, ?> edit) {
                addIfNonBlank(targets, edit.get("path"));
                addIfNonBlank(targets, edit.get("move"));
            }
        }
    }

    private static void addIfNonBlank(List<String> targets, Object value) {
        if (value instanceof String s && !s.isBlank()) {
            targets.add(s);
        }
    }

    private static boolean isPathInsideWorkspace(String rawPath, Path workspaceRoot) {
        try {
            var candidate = Path.of(rawPath);
            var resolved = candidate.isAbsolute()
                    ? candidate.toAbsolutePath().normalize()
                    : workspaceRoot.resolve(candidate).normalize();
            return resolved.startsWith(workspaceRoot);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    private PermissionModePolicy() {
    }
}
