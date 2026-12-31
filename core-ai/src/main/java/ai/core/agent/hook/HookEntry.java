package ai.core.agent.hook;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Declarative hook command entry with optional plugin scope, target matcher, and timeout override.
 *
 * @author Stephen
 */
public record HookEntry(String plugin, String command, String matcher, Integer timeoutSeconds) {
    private static final String REGEX_META_WITHOUT_PIPE = "^$.*+?()[]{}\\";

    public static HookEntry of(String command, String matcher) {
        return new HookEntry(null, command, matcher, null);
    }

    public static HookEntry of(String command, String matcher, Integer timeoutSeconds) {
        return new HookEntry(null, command, matcher, timeoutSeconds);
    }

    public static HookEntry ofPlugin(String plugin, String command, String matcher) {
        return new HookEntry(plugin, command, matcher, null);
    }

    public static HookEntry ofPlugin(String plugin, String command, String matcher, Integer timeoutSeconds) {
        return new HookEntry(plugin, command, matcher, timeoutSeconds);
    }

    private static boolean hasRegexMetacharacters(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (REGEX_META_WITHOUT_PIPE.indexOf(value.charAt(i)) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAlternation(String pattern, String target) {
        for (String part : pattern.split("\\|")) {
            if (!part.isEmpty() && target.contains(part)) {
                return true;
            }
        }
        return false;
    }

    public String dedupeKey() {
        return plugin != null ? plugin + ":" + command : command;
    }

    public boolean matches(String target) {
        if (matcher == null || matcher.isEmpty() || "*".equals(matcher)) {
            return true;
        }
        if (target == null) {
            return false;
        }
        if (hasRegexMetacharacters(matcher)) {
            try {
                return Pattern.compile(matcher).matcher(target).find();
            } catch (PatternSyntaxException ignored) {
                return target.contains(matcher);
            }
        }
        if (matcher.indexOf('|') >= 0) {
            return matchesAlternation(matcher, target);
        }
        return target.contains(matcher);
    }
}
