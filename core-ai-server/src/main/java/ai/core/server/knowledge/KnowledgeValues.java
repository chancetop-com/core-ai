package ai.core.server.knowledge;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;

/**
 * Canonical values and path rules shared by every knowledge write path.
 *
 * @author xander
 */
public final class KnowledgeValues {
    public static final String VISIBILITY_PRIVATE = "PRIVATE";
    public static final String VISIBILITY_PUBLIC = "PUBLIC";
    public static final String BASE_ACTIVE = "ACTIVE";
    public static final String BASE_ARCHIVED = "ARCHIVED";
    public static final String DOC_DRAFT = "DRAFT";
    public static final String DOC_PUBLISHED = "PUBLISHED";
    public static final String DOC_ARCHIVED = "ARCHIVED";
    public static final String MANAGED_NATIVE = "NATIVE";
    public static final String MANAGED_EXTERNAL = "EXTERNAL";
    public static final String PROPOSAL_CREATE = "CREATE";
    public static final String PROPOSAL_APPEND = "APPEND";
    public static final String PROPOSAL_REPLACE_SECTION = "REPLACE_SECTION";
    public static final String PROPOSAL_PENDING = "PENDING";
    public static final String PROPOSAL_APPROVED = "APPROVED";
    public static final String PROPOSAL_REJECTED = "REJECTED";
    public static final String SHRINKAGE_ERROR_CODE = "SHRINKAGE_CONFIRMATION_REQUIRED";
    public static final String DEFAULT_DOC_TYPE = "Note";
    public static final Set<String> DOC_TYPES = Set.of("Process", "Guide", "Rule", "Reference", "Decision", "Note");
    public static final int MAX_PATH_LENGTH = 512;
    public static final int MAX_DOCUMENT_BYTES = 512 * 1024;
    public static final int MAX_DOCUMENTS_PER_BASE = 3000;
    public static final long MAX_BYTES_PER_BASE = 100L * 1024 * 1024;
    public static final int MAX_BATCH_ITEMS = 200;
    public static final int DEFAULT_PINNED_BUDGET = 4000;
    public static final int MAX_PINNED_BUDGET = 20000;
    public static final int MAX_STALE_DAYS = 3650;
    private static final int MAX_AUTO_SUMMARY_CHARS = 120;

    public static String extractSummary(String requested, String content) {
        if (requested != null && !requested.isBlank()) return requested.trim();
        if (content == null || content.isBlank()) return null;
        boolean inFence = false;
        var paragraph = new StringBuilder();
        for (var line : content.split("\n", 80)) {
            var trimmed = line.trim();
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                inFence = !inFence;
                continue;
            }
            if (inFence) continue;
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("|") || "---".equals(trimmed)) {
                if (!paragraph.isEmpty()) break;
                continue;
            }
            var plain = stripInlineMarkdown(trimmed);
            if (plain.isEmpty()) continue;
            if (!paragraph.isEmpty()) paragraph.append(' ');
            paragraph.append(plain);
            if (paragraph.length() >= MAX_AUTO_SUMMARY_CHARS) break;
        }
        if (paragraph.isEmpty()) return null;
        var text = paragraph.toString().strip();
        return text.length() <= MAX_AUTO_SUMMARY_CHARS ? text : text.substring(0, MAX_AUTO_SUMMARY_CHARS - 1).stripTrailing() + "…";
    }

    private static String stripInlineMarkdown(String line) {
        return line.replaceAll("^[-*+]\\s+", "")
            .replaceAll("^>\\s*", "")
            .replaceAll("\\[([^\\]]+)\\]\\([^)]+\\)", "$1")
            .replace("`", "")
            .replace("**", "")
            .replace("__", "")
            .replaceAll("\\s+", " ")
            .trim();
    }

    public static String normalizePath(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("path is required");
        var path = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).replace('\\', '/');
        var segments = new ArrayList<String>();
        for (var segment : path.split("/")) {
            if (segment.isEmpty()) continue;
            if (".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("path must not contain relative segments: " + raw);
            }
            for (int i = 0; i < segment.length(); i++) {
                if (Character.isISOControl(segment.charAt(i))) {
                    throw new IllegalArgumentException("path must not contain control characters: " + raw);
                }
            }
            segments.add(segment);
        }
        if (segments.isEmpty()) throw new IllegalArgumentException("path is required");
        var normalized = "/" + String.join("/", segments);
        if (!normalized.toLowerCase(Locale.ROOT).endsWith(".md")) normalized = normalized + ".md";
        if (normalized.length() > MAX_PATH_LENGTH) {
            throw new IllegalArgumentException("path is longer than " + MAX_PATH_LENGTH + " characters");
        }
        return normalized;
    }

    public static String normalizePrefix(String raw) {
        if (raw == null || raw.isBlank()) return null;
        var prefix = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).replace('\\', '/');
        if (prefix.contains("..")) throw new IllegalArgumentException("prefix must not contain relative segments: " + raw);
        if (!prefix.startsWith("/")) prefix = "/" + prefix;
        return prefix;
    }

    public static String docType(String raw) {
        if (raw == null || raw.isBlank()) return DEFAULT_DOC_TYPE;
        for (var type : DOC_TYPES) {
            if (type.equalsIgnoreCase(raw.trim())) return type;
        }
        throw new IllegalArgumentException("unsupported doc_type: " + raw);
    }

    public static String visibility(String raw) {
        if (raw == null || raw.isBlank()) return VISIBILITY_PRIVATE;
        var value = raw.trim().toUpperCase(Locale.ROOT);
        if (VISIBILITY_PRIVATE.equals(value) || VISIBILITY_PUBLIC.equals(value)) return value;
        throw new IllegalArgumentException("unsupported visibility: " + raw);
    }

    public static String editableStatus(String raw) {
        if (raw == null || raw.isBlank()) return DOC_PUBLISHED;
        var value = raw.trim().toUpperCase(Locale.ROOT);
        if (DOC_DRAFT.equals(value) || DOC_PUBLISHED.equals(value)) return value;
        throw new IllegalArgumentException("unsupported document status: " + raw);
    }

    public static String patchMode(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("patch_mode is required");
        var value = raw.trim().toUpperCase(Locale.ROOT);
        if (PROPOSAL_CREATE.equals(value) || PROPOSAL_APPEND.equals(value) || PROPOSAL_REPLACE_SECTION.equals(value)) {
            return value;
        }
        throw new IllegalArgumentException("unsupported patch_mode (use CREATE, APPEND or REPLACE_SECTION): " + raw);
    }

    public static String proposalStatus(String raw) {
        if (raw == null || raw.isBlank()) return null;
        var value = raw.trim().toUpperCase(Locale.ROOT);
        if (PROPOSAL_PENDING.equals(value) || PROPOSAL_APPROVED.equals(value) || PROPOSAL_REJECTED.equals(value)) {
            return value;
        }
        throw new IllegalArgumentException("unsupported proposal status: " + raw);
    }

    public static String titleFromPath(String path) {
        var name = path.substring(path.lastIndexOf('/') + 1);
        return name.toLowerCase(Locale.ROOT).endsWith(".md") ? name.substring(0, name.length() - 3) : name;
    }

    private KnowledgeValues() {
    }
}
