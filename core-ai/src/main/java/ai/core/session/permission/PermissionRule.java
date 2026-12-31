package ai.core.session.permission;

import ai.core.tool.tools.ShellCommandTool;
import ai.core.tool.tools.WebFetchTool;
import ai.core.utils.ReadOnlyCommandChecker;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Rules have the form {@code tool} or {@code tool(argument)}. For {@code web_fetch} the argument is the method and the
 * address, as in {@code web_fetch(POST https://example.com/a)}; a rule with only the address applies to every method.
 */
public class PermissionRule {
    private static final List<String> PRIMARY_KEYS = List.of("file_path", "path", "script_path", "directory", "command", "session_id");

    public static String buildPattern(String toolName, Map<String, Object> arguments) {
        var candidates = ruleArguments(toolName, arguments);
        return candidates.isEmpty() ? toolName : toolName + "(" + candidates.getFirst() + ")";
    }

    /**
     * Checks if the tool call is a read-only operation based on programmatic command analysis.
     *
     * @param toolName  the name of the tool
     * @param arguments the tool arguments
     * @return true if the operation is read-only, false otherwise
     */
    public static boolean isReadOnly(String toolName, Map<String, Object> arguments) {
        if (!ShellCommandTool.TOOL_NAME.equals(toolName)) return false;
        var command = (String) arguments.get("command");
        if (command == null || command.isBlank()) return false;
        return ReadOnlyCommandChecker.isReadOnly(command);
    }

    private static List<String> ruleArguments(String toolName, Map<String, Object> arguments) {
        if (arguments != null && arguments.get("url") != null && WebFetchTool.TOOL_NAME.equals(toolName)) {
            var url = arguments.get("url").toString();
            return List.of(WebFetchTool.requestMethod(arguments) + " " + url, url);
        }
        return extractPrimaryArgSupport(arguments).map(List::of).orElse(List.of());
    }

    private static Optional<String> extractPrimaryArgSupport(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) return Optional.empty();
        var matched = PRIMARY_KEYS.stream()
                .map(arguments::get)
                .filter(Objects::nonNull)
                .map(Object::toString)
                .sorted(Comparator.comparingInt(String::length))
                .toList();
        if (!matched.isEmpty()) return Optional.of(matched.getFirst());
        return arguments.keySet().stream()
                .sorted()
                .map(arguments::get)
                .filter(Objects::nonNull)
                .map(Object::toString)
                .findFirst();
    }

    public static Optional<String> extractPrimaryArg(Map<String, Object> arguments) {
        return extractPrimaryArgSupport(arguments);
    }

    public static boolean matches(String pattern, String toolName, Map<String, Object> arguments) {
        int parenOpen = pattern.indexOf('(');
        if (parenOpen < 0) {
            return pattern.equals(toolName);
        }

        String patternTool = pattern.substring(0, parenOpen);
        if (!patternTool.equals(toolName)) return false;

        String argPattern = pattern.substring(parenOpen + 1, pattern.length() - 1);
        var candidates = ruleArguments(toolName, arguments);
        if (candidates.isEmpty()) return globMatch(argPattern, "");
        return candidates.stream().anyMatch(candidate -> globMatch(argPattern, candidate));
    }

    static boolean globMatch(String pattern, String text) {
        if (pattern == null || text == null) return false;
        String normalizedPattern = normalizePath(pattern);
        String normalizedText = normalizePath(text);
        if ("*".equals(normalizedPattern) || "**".equals(normalizedPattern)) return true;
        return Pattern.compile(globToRegex(normalizedPattern)).matcher(normalizedText).matches();
    }

    private static String globToRegex(String glob) {
        boolean pathPattern = glob.indexOf('/') >= 0;
        var regex = new StringBuilder(glob.length() * 2 + 2);
        regex.append('^');
        int i = 0;
        while (i < glob.length()) {
            if (i > 0 && glob.startsWith("/**", i) && i + 3 == glob.length()) {
                regex.append("(?:/.*)?");
                i += 3;
            } else if (glob.startsWith("/**/", i)) {
                regex.append("(?:/|/.*/)");
                i += 4;
            } else if (glob.startsWith("**/", i)) {
                regex.append("(?:.*/)?");
                i += 3;
            } else if (glob.startsWith("**", i)) {
                regex.append(".*");
                i += 2;
            } else {
                appendSingleToken(regex, glob.charAt(i), pathPattern);
                i++;
            }
        }
        regex.append('$');
        return regex.toString();
    }

    private static void appendSingleToken(StringBuilder regex, char ch, boolean pathPattern) {
        if (ch == '*') {
            regex.append(pathPattern ? "[^/\\r\\n]*" : "[^\\r\\n]*");
        } else if (ch == '?') {
            regex.append("[^/\\r\\n]");
        } else if ("\\.^$+()[]{}|".indexOf(ch) >= 0) {
            regex.append('\\').append(ch);
        } else {
            regex.append(ch);
        }
    }

    private static String normalizePath(String path) {
        return path.replace('\\', '/');
    }
}
