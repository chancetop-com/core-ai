package ai.core.utils;

import java.util.List;
import java.util.Set;

/**
 * Determines whether a bash command is read-only / side-effect-free.
 * Whitelist-based: uncertain commands are treated as unsafe (returns false).
 */
public final class BashReadOnlyChecker {
    private static final Set<String> WRAPPERS = Set.of("command", "builtin", "exec", "time");
    private static final List<String> SYSTEM_DIRECTORIES = List.of("/bin/", "/usr/bin/");

    public static boolean isReadOnly(String command) {
        if (command == null || command.isBlank()) return false;
        var commands = BashCommandLexer.split(command).orElse(List.of());
        return !commands.isEmpty() && commands.stream().allMatch(BashReadOnlyChecker::isSingleReadOnly);
    }

    private static boolean isSingleReadOnly(List<String> words) {
        var command = words.stream().dropWhile(WRAPPERS::contains).toList();
        if (command.isEmpty()) return false;
        return BashReadOnlyRules.isReadOnly(commandName(command.getFirst()), command.subList(1, command.size()));
    }

    /**
     * A path outside the system directories is kept as it is, so it never matches a known command name:
     * {@code ./ls} is whatever program the workspace put there.
     */
    private static String commandName(String word) {
        for (var directory : SYSTEM_DIRECTORIES) {
            if (word.startsWith(directory)) return word.substring(directory.length());
        }
        return word;
    }

    private BashReadOnlyChecker() {
    }
}
