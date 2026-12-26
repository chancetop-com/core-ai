package ai.core.utils;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Determines whether a PowerShell command is read-only / side-effect-free.
 * Whitelist-based: uncertain commands are treated as unsafe (returns false).
 */
public final class PowershellReadOnlyChecker {
    private static final Set<String> READONLY = Set.of(
            "get-childitem", "dir", "ls",
            "get-content", "cat", "type", "gc",
            "get-item", "gi",
            "get-location", "pwd", "gl",
            "get-date",
            "get-process", "ps", "gps",
            "get-service", "gsv",
            "get-command", "gcm",
            "get-member", "gm",
            "get-variable", "gv",
            "get-filehash",
            "select-string", "sls",
            "select-object", "select",
            "where-object", "where",
            "compare-object", "diff", "compare",
            "measure-object", "measure",
            "sort-object", "sort",
            "group-object", "group",
            "format-list", "fl",
            "format-table", "ft",
            "format-wide", "fw",
            "out-string",
            "convertto-json",
            "convertto-csv",
            "test-path",
            "test-connection",
            "write-output", "echo", "write",
            "write-host",
            "write-information",
            "write-verbose",
            "write-debug",
            "write-warning"
    );
    private static final Pattern SPLIT_BY_POWERSHELL = Pattern.compile("[$,\"]");
    private static final Set<String> HELP = Set.of("get-help", "man");
    private static final Pattern VARIABLE_OPTION = Pattern.compile(
            "-(outv|ov|errorv|ev|warningv|wv|informationv|iv|pi|pv|p$|p:).*", Pattern.DOTALL);
    private static final Pattern HELP_WINDOW_OPTION = Pattern.compile("-[os].*", Pattern.DOTALL);

    public static boolean isReadOnly(String command) {
        if (command == null || command.isBlank()) return false;
        var commands = PowershellCommandLexer.split(command).orElse(List.of());
        return !commands.isEmpty() && commands.stream().allMatch(PowershellReadOnlyChecker::isSingleReadOnly);
    }

    private static boolean isSingleReadOnly(List<String> words) {
        var command = words.getFirst().toLowerCase(Locale.ENGLISH);
        var args = words.subList(1, words.size());
        if (READONLY.contains(command)) return !hasOption(args, VARIABLE_OPTION);
        if (HELP.contains(command)) return !hasOption(args, VARIABLE_OPTION) && !hasOption(args, HELP_WINDOW_OPTION);
        if ("git".equals(command)) return areLiteral(args) && NativeCommandRules.isGitReadOnly(args);
        if ("docker".equals(command)) return areLiteral(args) && NativeCommandRules.isDockerReadOnly(args);
        return false;
    }

    private static boolean hasOption(List<String> args, Pattern option) {
        return args.stream().map(arg -> arg.toLowerCase(Locale.ENGLISH)).anyMatch(arg -> option.matcher(arg).matches());
    }

    /**
     * Before a native program sees the arguments PowerShell may drop an unset variable or an empty string and split a
     * comma list, and version 5.1 passes embedded quotes unescaped, which splits the argument again.
     */
    private static boolean areLiteral(List<String> args) {
        return args.stream().noneMatch(arg -> arg.isEmpty() || arg.endsWith("\\") || SPLIT_BY_POWERSHELL.matcher(arg).find());
    }

    private PowershellReadOnlyChecker() {
    }
}
