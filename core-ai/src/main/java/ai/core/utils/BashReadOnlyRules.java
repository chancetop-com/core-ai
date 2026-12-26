package ai.core.utils;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Decides per Unix command whether its arguments keep it read-only. Commands in {@link #ANY_ARGUMENTS} have no
 * option that writes or runs another program; the others are checked option by option.
 *
 * @author xander
 */
final class BashReadOnlyRules {
    private static final Set<String> ANY_ARGUMENTS = Set.of(
            "ls", "cat", "head", "tail", "wc", "stat", "nl", "od", "hexdump",
            "pwd", "whoami", "id", "echo", "uname", "printenv",
            "cut", "tr", "column", "tac", "rev", "comm", "diff",
            "grep", "egrep", "fgrep", "which", "type",
            "basename", "dirname", "df", "du", "free", "ps"
    );
    private static final List<String> FIND_ACTIONS = List.of("-delete", "-exec", "-ok", "-fprint", "-fls");
    private static final Set<String> RIPGREP_PROGRAM_OPTIONS = Set.of("--pre", "--hostname-bin");
    private static final Set<String> HOSTNAME_OPTIONS = Set.of(
            "-f", "-s", "-d", "-i", "-I", "-A", "--fqdn", "--long", "--short", "--domain", "--ip-address", "--all-ip-addresses");
    private static final Set<String> UNIQ_VALUE_OPTIONS = Set.of("-f", "-s", "-w");
    private static final Set<String> DATE_VALUE_OPTIONS = Set.of("-d", "-r", "-v", "--date", "--reference");
    private static final Pattern DATE_ARGUMENT = Pattern.compile(
            "\\+.*|-u|-R|-I.*|-[drv].+|--utc|--universal|--rfc-email|--rfc-3339=.*|--iso-8601(=.*)?|--date=.*|--reference=.*", Pattern.DOTALL);
    private static final Pattern PAGER_ARGUMENT = Pattern.compile("[^+-].*|-[NSRFXnreE]+", Pattern.DOTALL);

    private static final Set<String> SED_OPTIONS = Set.of(
            "-n", "-E", "-r", "-u", "-s", "-z", "-nE", "-En", "-nr", "-rn", "--quiet", "--silent", "--regexp-extended");
    private static final int MAX_SED_SCRIPT_LENGTH = 500;
    private static final Pattern SED_EXPRESSION_OPTION = Pattern.compile("-[nEr]*e");
    private static final String SED_ADDRESS = "(?:\\d+(?:~\\d+)?|\\$|/" + sedRegex('/') + "/)";
    private static final String SED_SUBSTITUTE = "(?:" + sedSubstitute('/') + "|" + sedSubstitute('|') + "|" + sedSubstitute('#')
            + "|" + sedSubstitute(',') + ")";
    private static final String SED_COMMAND = "(?:" + SED_ADDRESS + "(?:,\\+?" + SED_ADDRESS + ")?\\s*!?\\s*)?(?:[pPdDqQ=]|" + SED_SUBSTITUTE + ")";
    private static final Pattern SED_PRINTING_SCRIPT = Pattern.compile("\\s*" + SED_COMMAND + "(?:\\s*;\\s*" + SED_COMMAND + ")*\\s*;?\\s*");

    private static final Map<String, Predicate<List<String>>> CHECKED_ARGUMENTS = Map.ofEntries(
            Map.entry("sort", args -> !hasShortOption(args, "oT")
                    && !hasLongOption(args, "--output", "--compress-program", "--temporary-directory")),
            Map.entry("uniq", BashReadOnlyRules::isUniqReadOnly),
            Map.entry("date", BashReadOnlyRules::isDateReadOnly),
            Map.entry("hostname", HOSTNAME_OPTIONS::containsAll),
            Map.entry("file", args -> !hasShortOption(args, "C") && !hasLongOption(args, "--compile")),
            Map.entry("tree", args -> !hasShortOption(args, "oR") && !hasLongOption(args, "--output")),
            Map.entry("less", BashReadOnlyRules::isPagerReadOnly),
            Map.entry("more", BashReadOnlyRules::isPagerReadOnly),
            Map.entry("find", args -> args.stream().noneMatch(arg -> FIND_ACTIONS.stream().anyMatch(arg::startsWith))),
            Map.entry("fd", args -> !hasShortOption(args, "xX") && !hasLongOption(args, "--exec")),
            Map.entry("rg", args -> args.stream().map(NativeCommandRules::optionName).noneMatch(RIPGREP_PROGRAM_OPTIONS::contains)),
            Map.entry("sed", BashReadOnlyRules::isSedReadOnly),
            Map.entry("git", NativeCommandRules::isGitReadOnly),
            Map.entry("docker", NativeCommandRules::isDockerReadOnly)
    );

    static boolean isReadOnly(String command, List<String> args) {
        if (ANY_ARGUMENTS.contains(command)) return true;
        var rule = CHECKED_ARGUMENTS.get(command);
        return rule != null && rule.test(args);
    }

    private static String sedRegex(char delimiter) {
        return "(?:[^" + delimiter + "\\\\\\[\\n]|\\\\[^\\n]|\\[\\^?(?:\\[:[a-z]+:]|[^]\\[" + delimiter + "\\\\\\n])+])+";
    }

    private static String sedSubstitute(char delimiter) {
        var end = "\\" + delimiter;
        return "s" + end + sedRegex(delimiter) + end + "(?:[^" + delimiter + "\\\\\\n]|\\\\[^\\n])*" + end + "[gpiI0-9]*";
    }

    private static boolean hasShortOption(List<String> args, String letters) {
        return args.stream()
                .filter(arg -> arg.startsWith("-") && !arg.startsWith("--"))
                .anyMatch(arg -> arg.chars().anyMatch(letter -> letters.indexOf(letter) >= 0));
    }

    private static boolean hasLongOption(List<String> args, String... options) {
        for (var option : options) {
            if (args.stream().anyMatch(arg -> NativeCommandRules.isLongOption(arg, option))) return true;
        }
        return false;
    }

    private static boolean isPagerReadOnly(List<String> args) {
        return args.stream().allMatch(arg -> PAGER_ARGUMENT.matcher(arg).matches());
    }

    /**
     * The argument after the input file is the output file, on macOS even when it looks like an option.
     */
    private static boolean isUniqReadOnly(List<String> args) {
        var iterator = args.iterator();
        while (iterator.hasNext()) {
            var arg = iterator.next();
            if ("--".equals(arg)) return false;
            if (UNIQ_VALUE_OPTIONS.contains(arg)) {
                if (iterator.hasNext()) iterator.next();
            } else if ("-".equals(arg) || !arg.startsWith("-")) {
                return !iterator.hasNext();
            }
        }
        return true;
    }

    /**
     * {@code -j} makes BSD date parse a time without setting the clock; GNU date rejects it.
     */
    private static boolean isDateReadOnly(List<String> args) {
        if (!args.isEmpty() && args.getFirst().startsWith("-j")) return true;
        var iterator = args.iterator();
        while (iterator.hasNext()) {
            var arg = iterator.next();
            if (DATE_VALUE_OPTIONS.contains(arg)) {
                if (iterator.hasNext()) iterator.next();
            } else if (!DATE_ARGUMENT.matcher(arg).matches()) {
                return false;
            }
        }
        return true;
    }

    /**
     * sed scripts can write files and run commands, so only printing, deleting and plain substitution pass.
     */
    private static boolean isSedReadOnly(List<String> args) {
        boolean scriptSeen = false;
        var iterator = args.iterator();
        while (iterator.hasNext()) {
            var arg = iterator.next();
            if (SED_EXPRESSION_OPTION.matcher(arg).matches()) {
                if (!iterator.hasNext() || !isPrintingScript(iterator.next())) return false;
                scriptSeen = true;
            } else if (arg.startsWith("-")) {
                if (!SED_OPTIONS.contains(arg)) return false;
            } else if (!scriptSeen) {
                if (!isPrintingScript(arg)) return false;
                scriptSeen = true;
            }
        }
        return scriptSeen;
    }

    private static boolean isPrintingScript(String script) {
        return script.length() <= MAX_SED_SCRIPT_LENGTH && SED_PRINTING_SCRIPT.matcher(script).matches();
    }

    private BashReadOnlyRules() {
    }
}
