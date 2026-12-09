package ai.core.server.knowledge;

import java.util.Locale;

/**
 * Effective role of a caller inside one knowledge space; higher ordinals include lower ones.
 *
 * @author xander
 */
public enum KnowledgeRole {
    VIEWER,
    EDITOR,
    ADMIN,
    OWNER;

    public static KnowledgeRole parseMemberRole(String value) {
        if (value == null) throw new IllegalArgumentException("role is required");
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "VIEWER" -> VIEWER;
            case "EDITOR" -> EDITOR;
            case "ADMIN" -> ADMIN;
            default -> throw new IllegalArgumentException("unsupported member role: " + value);
        };
    }

    public boolean atLeast(KnowledgeRole required) {
        return ordinal() >= required.ordinal();
    }
}
