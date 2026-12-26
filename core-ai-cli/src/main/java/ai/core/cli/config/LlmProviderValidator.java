package ai.core.cli.config;

import ai.core.llm.domain.ReasoningEffort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validation and normalization helpers for {@link LlmProviderStore} v2 profiles.
 *
 * @author stephen
 */
final class LlmProviderValidator {
    private static final Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]*$");
    private static final int MAX_ID_LENGTH = 64;
    private static final Set<String> RESERVED_IDS = Set.of("server", "litellm", "llm", "llmprovider", "core-ai");

    private static final Set<String> PROTOCOLS = Set.of(LlmProviderProfile.PROTOCOL_OPENAI_COMPATIBLE,
            LlmProviderProfile.PROTOCOL_CHATGPT_PLAN, LlmProviderProfile.PROTOCOL_ANTIGRAVITY);

    static boolean isReservedId(String id) {
        if (id == null) return false;
        return RESERVED_IDS.contains(id.trim().toLowerCase(Locale.ROOT));
    }

    static boolean isValidSlug(String id) {
        if (id == null) return false;
        return !id.isEmpty() && id.length() <= MAX_ID_LENGTH && SLUG_PATTERN.matcher(id).matches();
    }

    static String normalizeEffortValue(String effort) {
        if (effort == null || effort.isBlank()) return null;
        var trimmed = effort.trim().toLowerCase(Locale.ROOT);
        return "off".equals(trimmed) ? null : trimmed;
    }

    static String validateEffortValue(LlmProviderProfile profile, String effort) {
        var normalized = normalizeEffortValue(effort);
        if (normalized == null) return null;
        if (profile.reasoningLevels != null && !profile.reasoningLevels.isEmpty()) {
            return matchAllowedLevel(profile.reasoningLevels, normalized);
        }
        var parsed = ReasoningEffort.fromString(normalized);
        if (parsed == null) {
            throw new IllegalArgumentException("invalid reasoningEffort: " + normalized);
        }
        return parsed.name().toLowerCase(Locale.ROOT);
    }

    static void validate(LlmProviderProfile profile, List<LlmProviderProfile> existingProfiles, boolean rejectDuplicate) {
        if (profile == null) {
            throw new IllegalArgumentException("provider profile is required");
        }
        profile.id = validateId(profile.id, existingProfiles, rejectDuplicate);
        profile.protocol = validateProtocol(profile.protocol);
        profile.baseUrl = validateBaseUrl(profile.baseUrl);
        profile.preset = blankToNull(profile.preset);
        profile.defaultModel = blankToNull(profile.defaultModel);
        profile.models = deduplicateStrings(profile.models, false);
        profile.reasoningLevels = deduplicateStrings(profile.reasoningLevels, true);
        if (profile.reasoningEffortMap == null) profile.reasoningEffortMap = new LinkedHashMap<>();
        profile.reasoningEffort = validateEffortValue(profile, profile.reasoningEffort);
        profile.legacyAliases = validateLegacyAliases(profile, existingProfiles);
    }

    static String findMatchingLevel(List<String> allowedLevels, String candidate) {
        for (var level : allowedLevels) {
            if (level != null && level.equalsIgnoreCase(candidate)) {
                return level.trim().toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static String matchAllowedLevel(List<String> allowedLevels, String normalized) {
        var matched = findMatchingLevel(allowedLevels, normalized);
        if (matched != null) return matched;
        throw new IllegalArgumentException("reasoningEffort " + normalized + " is not in reasoningLevels " + allowedLevels);
    }

    private static String validateId(String raw, List<LlmProviderProfile> existingProfiles, boolean rejectDuplicate) {
        if (isBlank(raw)) {
            throw new IllegalArgumentException("profile id is required");
        }
        var id = raw.trim();
        if (isReservedId(id)) {
            throw new IllegalArgumentException("profile id is reserved: " + id);
        }
        if (!isValidSlug(id)) {
            throw new IllegalArgumentException("invalid profile id slug: " + id);
        }
        if (rejectDuplicate && existingProfiles.stream().anyMatch(item -> item.id.equalsIgnoreCase(id))) {
            throw new IllegalArgumentException("duplicate profile id: " + id);
        }
        return id;
    }

    private static String validateProtocol(String raw) {
        if (isBlank(raw)) return LlmProviderProfile.PROTOCOL_OPENAI_COMPATIBLE;
        var protocol = raw.trim();
        if (!PROTOCOLS.contains(protocol)) {
            throw new IllegalArgumentException("unsupported protocol: " + protocol);
        }
        return protocol;
    }

    private static String validateBaseUrl(String raw) {
        if (isBlank(raw)) {
            throw new IllegalArgumentException("baseUrl is required");
        }
        var trimmed = raw.trim().replaceAll("/+$", "");
        var lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new IllegalArgumentException("baseUrl must start with http:// or https://");
        }
        if (lower.contains("/chat/completions")) {
            throw new IllegalArgumentException("baseUrl must be the API root, not the completions path");
        }
        return trimmed;
    }

    private static List<String> validateLegacyAliases(LlmProviderProfile profile,
                                                      List<LlmProviderProfile> existingProfiles) {
        var rawAliases = profile.legacyAliases == null ? List.<String>of() : profile.legacyAliases;
        var result = new LinkedHashSet<String>();
        for (var entry : rawAliases) {
            if (isBlank(entry)) continue;
            var alias = entry.trim();
            checkAlias(alias, profile.id, existingProfiles);
            result.add(alias);
        }
        return new ArrayList<>(result);
    }

    private static void checkAlias(String alias, String profileId, List<LlmProviderProfile> existingProfiles) {
        if (isReservedId(alias)) {
            throw new IllegalArgumentException("legacyAlias is reserved: " + alias);
        }
        if (!isValidSlug(alias)) {
            throw new IllegalArgumentException("invalid legacyAlias slug: " + alias);
        }
        if (alias.equalsIgnoreCase(profileId)) {
            throw new IllegalArgumentException("legacyAlias cannot match profile id: " + alias);
        }
        boolean conflicts = existingProfiles.stream()
                .anyMatch(existing -> existing.id != null
                        && !existing.id.equalsIgnoreCase(profileId)
                        && existing.id.equalsIgnoreCase(alias));
        if (conflicts) {
            throw new IllegalArgumentException("legacyAlias conflicts with existing profile id: " + alias);
        }
    }

    private static List<String> deduplicateStrings(List<String> values, boolean lowercase) {
        var set = new LinkedHashSet<String>();
        if (values != null) {
            for (var value : values) {
                if (isBlank(value)) continue;
                var trimmed = value.trim();
                set.add(lowercase ? trimmed.toLowerCase(Locale.ROOT) : trimmed);
            }
        }
        return new ArrayList<>(set);
    }

    private static String blankToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private LlmProviderValidator() {
    }
}
