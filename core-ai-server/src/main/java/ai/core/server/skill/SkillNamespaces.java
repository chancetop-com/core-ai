package ai.core.server.skill;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Naming rules for shared skill namespaces. Target namespaces are restricted to a lowercase slug so
 * qualified names stay safe to split, route and map onto local directories.
 *
 * @author core-ai
 */
public final class SkillNamespaces {
    public static final String BUILTIN = "builtin";
    public static final String SYSTEM_ACTOR = "system";
    public static final Set<String> RESERVED = Set.of("builtin", "system", "admin", "marketplace", "hub", "api", "default");
    public static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,62}[a-z0-9]$");

    public static boolean isValidName(String name) {
        if (name == null) return false;
        return !name.contains("..") && NAME_PATTERN.matcher(name).matches() && !RESERVED.contains(name);
    }

    private SkillNamespaces() {
    }
}
