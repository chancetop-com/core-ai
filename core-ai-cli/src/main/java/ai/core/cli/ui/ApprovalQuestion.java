package ai.core.cli.ui;

import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.tool.tools.EditFileTool;
import ai.core.tool.tools.ShellCommandTool;
import ai.core.tool.tools.WriteFileTool;

import java.io.PrintWriter;
import java.util.List;
import java.util.Set;

/**
 * One tool approval as the terminal asks it. {@code asker} names the subagent that wants to run the tool and is null
 * for the session's own agent, whose call is already on screen right above the question. A subagent's call is not, so
 * the headline spells it out, a shell command in full. Control and formatting characters are made visible wherever the
 * command is shown, otherwise it could hide itself.
 *
 * @author xander
 */
public record ApprovalQuestion(String toolName, String arguments, String suggestedPattern, String asker) {
    private static final Set<String> FILE_WRITERS = Set.of(EditFileTool.TOOL_NAME, WriteFileTool.TOOL_NAME);
    private static final int MAX_PATTERN_LENGTH = 60;
    private static final int MAX_CALL_LENGTH = 300;

    public static ApprovalQuestion of(ToolApprovalRequestEvent event) {
        var named = event.taskName != null && !event.taskName.isBlank();
        return new ApprovalQuestion(event.toolName, event.arguments, event.suggestedPattern, named ? event.taskName : event.taskId);
    }

    static String truncatePattern(String pattern, int limit) {
        if (pattern == null || pattern.length() <= limit) return pattern;
        int paren = pattern.indexOf('(');
        if (paren < 0) return pattern;
        String tool = pattern.substring(0, paren + 1);
        String arg = pattern.substring(paren + 1, pattern.length() - 1);
        int maxArg = limit - tool.length() - 4;
        if (maxArg <= 0) return pattern;
        return tool + arg.substring(0, Math.min(arg.length(), maxArg)) + "..." + ")";
    }

    private static String visible(String text) {
        return printable(text).replace("\n", "\n    ");
    }

    private static String printable(String text) {
        return text == null ? null : text.replaceAll("[\\p{Cc}\\p{Cf}&&[^\n\t]]", "\uFFFD");
    }

    public String permissionText() {
        var tool = asker == null ? "Allow tool: " : "Allow tool for subagent \"" + asker + "\": ";
        return tool + toolName + "? Arguments: " + arguments;
    }

    String headline() {
        int maxLength = ShellCommandTool.TOOL_NAME.equals(toolName) ? Integer.MAX_VALUE : MAX_CALL_LENGTH;
        var call = OutputPanel.formatToolCall(toolName, arguments, null, maxLength);
        return visible(asker == null ? "Approval needed: " + call : "Subagent \"" + asker + "\" asks to run: " + call);
    }

    List<String> options() {
        if (FILE_WRITERS.contains(toolName)) {
            return List.of("Yes", "Yes, allow all edits during this session", "No");
        }
        var pattern = truncatePattern(printable(suggestedPattern), MAX_PATTERN_LENGTH);
        return List.of("Yes", "Yes, and don't ask again for: " + pattern, "No", "No, and always deny: " + pattern);
    }

    ApprovalDecision decision(int choice) {
        if (choice == TerminalPicker.CANCELLED) return null;
        if (choice == 0) return ApprovalDecision.APPROVE;
        if (choice == 1) return FILE_WRITERS.contains(toolName) ? ApprovalDecision.APPROVE_SESSION : ApprovalDecision.APPROVE_ALWAYS;
        return choice == 3 ? ApprovalDecision.DENY_ALWAYS : ApprovalDecision.DENY;
    }

    void printHeadline(PrintWriter writer) {
        writer.println("\n  " + AnsiTheme.WARNING + "⚠ " + AnsiTheme.RESET + headline());
        writer.flush();
    }

    void printAnswer(PrintWriter writer, int choice) {
        var answer = choice == TerminalPicker.CANCELLED ? "Cancelled" : choice < 0 ? "No" : options().get(choice);
        writer.println("\r\u001B[2K  " + AnsiTheme.MUTED + "\u23BF  " + answer + AnsiTheme.RESET);
        writer.flush();
    }

    ApprovalDecision denyUnanswered(PrintWriter writer) {
        writer.println("  " + AnsiTheme.WARNING + "Denied " + toolName + ": this run is not in a terminal, so nobody can answer. "
                + "Allow the tool in .core-ai/tool-permissions.json or use --dangerously-skip-permissions." + AnsiTheme.RESET);
        writer.flush();
        return ApprovalDecision.DENY;
    }
}
