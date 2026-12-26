package ai.core.utils;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Read-only rules for programs that take the same arguments from every shell. Options are whitelisted wherever a
 * subcommand can both read and write, so an unknown or abbreviated option is never read-only.
 *
 * @author xander
 */
final class NativeCommandRules {
    private static final Set<String> DOCKER_COMMANDS = Set.of("logs", "inspect", "ps", "images", "version", "info");

    private static final Set<String> GIT_GLOBAL_OPTIONS = Set.of(
            "--no-pager", "-P", "--no-optional-locks", "--no-replace-objects", "--literal-pathspecs");
    private static final Set<String> GIT_VERBOSE = Set.of("-v", "--verbose");
    private static final Set<String> GIT_BRANCH_FILTERS = Set.of(
            "--list", "--contains", "--no-contains", "--merged", "--no-merged", "--points-at");
    private static final Set<String> GIT_TAG_FILTERS = Set.of(
            "-l", "--list", "--contains", "--no-contains", "--merged", "--no-merged", "--points-at");
    private static final Set<String> GIT_LIST_FORMATS = Set.of(
            "-l", "-i", "--ignore-case", "--color", "--no-color", "--column", "--no-column",
            "--abbrev", "--no-abbrev", "--omit-empty");
    private static final Pattern GIT_LIST_VALUE_OPTION = Pattern.compile("--(sort|format)=.*", Pattern.DOTALL);
    private static final Pattern GIT_BRANCH_OPTION = Pattern.compile("-[arvi]+|--all|--remotes|--verbose|--show-current");
    private static final Pattern GIT_TAG_OPTION = Pattern.compile("-n\\d*");
    private static final Pattern GIT_REMOTE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final Set<String> GIT_CONFIG_READS = Set.of(
            "--get", "--get-all", "--get-regexp", "--get-urlmatch", "--get-color", "--get-colorbool", "--list", "-l");
    private static final Set<String> GIT_CONFIG_READ_COMMANDS = Set.of("get", "list");
    private static final Set<String> GIT_CONFIG_FILE_OPTIONS = Set.of("-f", "--file");
    private static final Set<String> GIT_CONFIG_OPTIONS = Set.of(
            "--global", "--system", "--local", "--worktree", "--show-origin", "--show-scope", "--show-names", "--name-only",
            "-z", "--null", "--includes", "--no-includes", "--bool", "--int", "--path", "--all", "--regexp");
    private static final Pattern GIT_CONFIG_VALUE_OPTION = Pattern.compile("--(type|default|value|url|file)=.*", Pattern.DOTALL);

    private static final Set<String> GIT_PLAIN_READS = Set.of(
            "status", "log", "diff", "show", "blame", "rev-parse", "ls-files", "describe", "for-each-ref");
    private static final Map<String, Predicate<List<String>>> GIT_CHECKED_COMMANDS = Map.of(
            "branch", args -> isGitListing(args, GIT_BRANCH_FILTERS, GIT_BRANCH_OPTION),
            "tag", args -> isGitListing(args, GIT_TAG_FILTERS, GIT_TAG_OPTION),
            "remote", NativeCommandRules::isGitRemoteReadOnly,
            "config", NativeCommandRules::isGitConfigReadOnly);

    static boolean isDockerReadOnly(List<String> args) {
        return !args.isEmpty() && DOCKER_COMMANDS.contains(args.getFirst());
    }

    static boolean isGitReadOnly(List<String> args) {
        var command = args.stream().dropWhile(GIT_GLOBAL_OPTIONS::contains).toList();
        if (command.isEmpty()) return false;
        var rest = command.subList(1, command.size());
        if (GIT_PLAIN_READS.contains(command.getFirst())) {
            return rest.stream().noneMatch(arg -> isLongOption(arg, "--output") || isLongOption(arg, "--ext-diff"));
        }
        var rule = GIT_CHECKED_COMMANDS.get(command.getFirst());
        return rule != null && rule.test(rest);
    }

    /**
     * Matches abbreviations too: GNU tools and git accept any unambiguous prefix of a long option.
     */
    static boolean isLongOption(String arg, String option) {
        var name = optionName(arg);
        return name.length() > 2 && name.startsWith("--") && (option.startsWith(name) || name.startsWith(option));
    }

    static String optionName(String arg) {
        int equals = arg.indexOf('=');
        return equals < 0 ? arg : arg.substring(0, equals);
    }

    /**
     * Without a list filter a name creates that branch or tag, so names are only accepted next to one. {@code -l} is
     * no filter for branches: old git versions create the branch with a reflog.
     */
    private static boolean isGitListing(List<String> args, Set<String> filters, Pattern extraOption) {
        boolean filtered = args.stream().anyMatch(arg -> filters.contains(optionName(arg)));
        return args.stream().allMatch(arg -> {
            if (!arg.startsWith("-")) return filtered;
            var name = optionName(arg);
            return filters.contains(name) || GIT_LIST_FORMATS.contains(name)
                    || GIT_LIST_VALUE_OPTION.matcher(arg).matches() || extraOption.matcher(arg).matches();
        });
    }

    private static boolean isGitRemoteReadOnly(List<String> args) {
        var rest = args.stream().dropWhile(GIT_VERBOSE::contains).toList();
        if (rest.isEmpty()) return true;
        var options = switch (rest.getFirst()) {
            case "get-url" -> Set.of("--push", "--all");
            case "show" -> Set.of("-n");
            default -> null;
        };
        if (options == null) return false;
        return rest.stream().skip(1).allMatch(arg -> options.contains(arg) || GIT_REMOTE_NAME.matcher(arg).matches());
    }

    /**
     * git stops looking for options at the first name, so whatever follows a name is a value to write.
     */
    private static boolean isGitConfigReadOnly(List<String> args) {
        boolean read = false;
        var iterator = args.iterator();
        while (iterator.hasNext()) {
            var arg = iterator.next();
            if (!arg.startsWith("-")) {
                return read || GIT_CONFIG_READ_COMMANDS.contains(arg) || !iterator.hasNext() && arg.indexOf('.') >= 0;
            }
            if (GIT_CONFIG_FILE_OPTIONS.contains(arg)) {
                if (!iterator.hasNext()) return false;
                iterator.next();
            } else if (GIT_CONFIG_READS.contains(arg)) {
                read = true;
            } else if (!GIT_CONFIG_OPTIONS.contains(arg) && !GIT_CONFIG_VALUE_OPTION.matcher(arg).matches()) {
                return false;
            }
        }
        return read;
    }

    private NativeCommandRules() {
    }
}
