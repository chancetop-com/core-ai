package ai.core.session.permission;

import java.util.Locale;

/**
 * Unified permission mode governing tool execution and approval behavior across sessions and subagents.
 *
 * @author Stephen
 */
public enum PermissionMode {
    DEFAULT,
    PLAN,
    READ_ONLY,
    ACCEPT_EDITS,
    BYPASS;

    public static PermissionMode parse(String value) {
        if (value == null || value.isBlank()) return DEFAULT;
        var normalized = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        return switch (normalized) {
            case "default" -> DEFAULT;
            case "plan" -> PLAN;
            case "read-only", "readonly" -> READ_ONLY;
            case "accept-edits", "acceptedits", "workspace-auto" -> ACCEPT_EDITS;
            case "bypass", "auto", "bypass-permissions" -> BYPASS;
            default -> throw new IllegalArgumentException("Unknown permission mode: " + value);
        };
    }

    public boolean isReadOnly() {
        return this == PLAN || this == READ_ONLY;
    }
}
