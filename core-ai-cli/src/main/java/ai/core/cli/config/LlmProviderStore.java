package ai.core.cli.config;

import ai.core.cli.agent.AgentSessionRunnerHelper;
import ai.core.cli.utils.PathUtils;
import ai.core.llm.LLMProviderType;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.utils.AtomicFiles;
import ai.core.utils.JsonUtil;
import core.framework.api.json.Property;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * User-level store for direct OpenAI-compatible providers ({@code ~/.core-ai/llm-providers.json}).
 * Credentials live here instead of {@code agent.properties}: signing in to a core-ai-server or switching
 * environments never touches this file, and the desktop's Settings surface can edit it without a running
 * workspace/engine.
 *
 * @author stephen
 */
public final class LlmProviderStore {
    public static final int VERSION = 2;
    public static final String V1_BACKUP_NAME = "llm-providers.v1.bak";
    private static final Logger LOGGER = LoggerFactory.getLogger(LlmProviderStore.class);
    private static final Path DEFAULT_AGENT_PROPERTIES = Path.of(System.getProperty("user.home"), ".core-ai", "agent.properties");

    public static LlmProviderStore load() {
        return load(PathUtils.LLM_PROVIDERS, DEFAULT_AGENT_PROPERTIES);
    }

    public static LlmProviderStore load(Path file) {
        return load(file, DEFAULT_AGENT_PROPERTIES);
    }

    public static LlmProviderStore load(Path file, Path agentPropertiesFile) {
        return new LlmProviderStore(file, agentPropertiesFile, read(file, agentPropertiesFile));
    }

    public static FileModel read(Path file) {
        return read(file, DEFAULT_AGENT_PROPERTIES);
    }

    public static FileModel read(Path file, Path agentPropertiesFile) {
        try {
            return parse(file, agentPropertiesFile);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("failed to read llm provider store {}, ignoring it: {}", file, e.getMessage());
            return blank();
        }
    }

    private static FileModel parse(Path file, Path agentPropertiesFile) throws IOException {
        if (!Files.exists(file)) return blank();
        var rawBytes = Files.readAllBytes(file);
        var parsed = JsonUtil.fromJson(FileModel.class, new String(rawBytes, StandardCharsets.UTF_8));
        if (parsed == null) return blank();
        // Jackson keeps the field initializer (VERSION) when the file has no "version";
        // restore null here so normalize() treats a version-less file as v1.
        parsed.version = readVersionQuietly(rawBytes);
        normalize(parsed, agentPropertiesFile);
        return parsed;
    }

    public static boolean isReservedId(String id) {
        return LlmProviderValidator.isReservedId(id);
    }

    public static boolean isValidSlug(String id) {
        return LlmProviderValidator.isValidSlug(id);
    }

    private static FileModel blank() {
        var model = new FileModel();
        model.profiles = new ArrayList<>();
        return model;
    }

    private static void normalize(FileModel model, Path agentPropertiesFile) {
        boolean isV1 = model.version == null || model.version < VERSION;
        if (model.version == null) model.version = 1;
        model.defaultConnection = blankToNull(model.defaultConnection);
        model.serverModel = blankToNull(model.serverModel);
        if (model.thinkingLevels == null) model.thinkingLevels = new LinkedHashMap<>();
        if (model.profiles == null) model.profiles = new ArrayList<>();
        model.profiles.removeIf(profile -> profile == null || isBlank(profile.id) && isBlank(profile.type));
        var seenIds = new LinkedHashSet<String>();
        var normalized = new ArrayList<LlmProviderProfile>();
        for (var profile : model.profiles) {
            normalizeProfile(profile, isV1, agentPropertiesFile);
            if (seenIds.add(profile.id)) {
                normalized.add(profile);
            }
        }
        model.profiles = normalized;
    }

    private static void normalizeProfile(LlmProviderProfile profile, boolean isV1, Path agentPropertiesFile) {
        profile.id = isBlank(profile.id)
                ? profile.type.trim().toLowerCase(Locale.ROOT)
                : profile.id.trim().toLowerCase(Locale.ROOT);
        profile.protocol = isBlank(profile.protocol)
                ? LlmProviderProfile.PROTOCOL_OPENAI_COMPATIBLE
                : profile.protocol.trim();
        profile.preset = isV1 ? null : blankToNull(profile.preset);
        if (profile.models == null) profile.models = new ArrayList<>();
        if (profile.reasoningLevels == null) profile.reasoningLevels = new ArrayList<>();
        if (profile.modelReasoningLevels == null) profile.modelReasoningLevels = new LinkedHashMap<>();
        if (profile.reasoningEffortMap == null) profile.reasoningEffortMap = new LinkedHashMap<>();
        if (profile.legacyAliases == null) profile.legacyAliases = new ArrayList<>();
        profile.defaultModel = blankToNull(profile.defaultModel);
        profile.reasoningEffort = LlmProviderValidator.normalizeEffortValue(profile.reasoningEffort);
        if (isV1 && profile.reasoningEffort == null && !isBlank(profile.type)) {
            profile.reasoningEffort = migrateLegacyReasoningEffort(profile, agentPropertiesFile);
        }
    }

    private static String migrateLegacyReasoningEffort(LlmProviderProfile profile, Path agentPropertiesFile) {
        // Pre-v2 every direct provider inherited the gateway-wide llm.request.extra_body unless its own
        // <type>.request.extra_body overrode it, so fall back to the shared value when migrating.
        var rawWire = AgentSessionRunnerHelper.loadRawReasoningEffortFromExtraBody(
                agentPropertiesFile, profile.type.trim().toLowerCase(Locale.ROOT), true);
        if (rawWire == null) return null;
        var internal = profile.internalLevel(rawWire);
        if (internal == null || "off".equalsIgnoreCase(internal)) return null;
        if (!profile.reasoningLevels.isEmpty()) {
            var direct = LlmProviderValidator.findMatchingLevel(profile.reasoningLevels, internal);
            if (direct != null) return direct;
            var parsed = ReasoningEffort.fromString(rawWire);
            return parsed == null
                    ? null
                    : LlmProviderValidator.findMatchingLevel(profile.reasoningLevels, parsed.name());
        }
        var parsed = ReasoningEffort.fromString(internal);
        return parsed == null ? null : parsed.name().toLowerCase(Locale.ROOT);
    }

    private static void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows / file systems without POSIX permissions: rely on the user profile ACL.
        }
    }

    private static String blankToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static Integer readVersionQuietly(byte[] rawBytes) {
        try {
            var node = JsonUtil.OBJECT_MAPPER.readTree(new String(rawBytes, StandardCharsets.UTF_8));
            if (node != null && node.has("version") && node.get("version").isInt()) {
                return node.get("version").asInt();
            }
            return null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private final Path file;
    private final Path agentPropertiesFile;
    private FileModel model;

    private LlmProviderStore(Path file, Path agentPropertiesFile, FileModel model) {
        this.file = file;
        this.agentPropertiesFile = agentPropertiesFile;
        this.model = model;
    }

    public Path file() {
        return file;
    }

    public int version() {
        return model.version == null ? 1 : model.version;
    }

    public List<LlmProviderProfile> profiles() {
        return List.copyOf(model.profiles);
    }

    public String defaultConnection() {
        return model.defaultConnection;
    }

    public String serverModel() {
        return model.serverModel;
    }

    public Optional<LlmProviderProfile> profile(LLMProviderType type) {
        if (type == null) return Optional.empty();
        var byId = profile(type.getName());
        if (byId.isPresent()) return byId;
        return model.profiles.stream()
                .filter(profile -> profile.type != null && type.getName().equalsIgnoreCase(profile.type))
                .findFirst();
    }

    public Optional<LlmProviderProfile> profile(String id) {
        if (isBlank(id)) return Optional.empty();
        var target = id.trim();
        return model.profiles.stream()
                .filter(profile -> profile.id != null && profile.id.equalsIgnoreCase(target))
                .findFirst();
    }

    public Optional<LlmProviderProfile> profileByAlias(String alias) {
        if (isBlank(alias)) return Optional.empty();
        var target = alias.trim();
        return model.profiles.stream()
                .filter(profile -> profile.hasLegacyAlias(target))
                .findFirst();
    }

    public Optional<LlmProviderProfile> resolveProfile(String idOrAlias) {
        var exact = profile(idOrAlias);
        if (exact.isPresent()) return exact;
        return profileByAlias(idOrAlias);
    }

    public void addProfile(LlmProviderProfile profile) {
        var fresh = readToChange();
        LlmProviderValidator.validate(profile, fresh.profiles, true);
        stripConflictingAliasOnOtherProfiles(fresh.profiles, profile.id);
        fresh.profiles.add(profile);
        write(fresh);
        this.model = fresh;
    }

    public void saveProfile(LlmProviderProfile profile) {
        var fresh = readToChange();
        LlmProviderValidator.validate(profile, fresh.profiles, false);
        stripConflictingAliasOnOtherProfiles(fresh.profiles, profile.id);
        var existing = fresh.profiles.stream()
                .filter(item -> item.id.equalsIgnoreCase(profile.id))
                .findFirst();
        if (existing.isPresent()) {
            fresh.profiles.set(fresh.profiles.indexOf(existing.get()), profile);
        } else {
            fresh.profiles.add(profile);
        }
        write(fresh);
        this.model = fresh;
    }

    public void removeProfile(String id) {
        if (isBlank(id)) return;
        var target = id.trim();
        var fresh = readToChange();
        fresh.profiles.removeIf(profile -> profile.id.equalsIgnoreCase(target));
        if (fresh.defaultConnection != null && fresh.defaultConnection.equalsIgnoreCase(target)) {
            fresh.defaultConnection = null;
        }
        write(fresh);
        this.model = fresh;
    }

    public void setDefaultConnection(String connection) {
        var fresh = readToChange();
        fresh.defaultConnection = blankToNull(connection);
        write(fresh);
        this.model = fresh;
    }

    public void setServerModel(String serverModel) {
        var fresh = readToChange();
        fresh.serverModel = blankToNull(serverModel);
        write(fresh);
        this.model = fresh;
    }

    public void setDefaultModel(LLMProviderType type, String model) {
        if (type == null) return;
        setDefaultModel(type.getName(), model);
    }

    public void setDefaultModel(String connectionId, String model) {
        if (isBlank(connectionId)) return;
        var fresh = readToChange();
        for (var profile : fresh.profiles) {
            if (profile.id.equalsIgnoreCase(connectionId.trim())) {
                profile.defaultModel = blankToNull(model);
                break;
            }
        }
        write(fresh);
        this.model = fresh;
    }

    public void setReasoningEffort(String connectionId, String effort) {
        updateReasoningEffort(connectionId, effort);
    }

    public String updateReasoningEffort(String connectionId, String effort) {
        if (isBlank(connectionId)) {
            throw new IllegalArgumentException("connectionId is required");
        }
        var fresh = readToChange();
        var target = fresh.profiles.stream()
                .filter(profile -> profile.id.equalsIgnoreCase(connectionId.trim()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("provider is not configured: " + connectionId));
        var normalized = LlmProviderValidator.validateEffortValue(target, effort);
        target.reasoningEffort = normalized;
        write(fresh);
        this.model = fresh;
        return normalized;
    }

    /** The thinking level picked for each model of a connection; a model without one is not in it. */
    public Map<String, String> thinkingLevels(String connectionId) {
        var levels = isBlank(connectionId) ? null : model.thinkingLevels.get(connectionId.trim().toLowerCase(Locale.ROOT));
        return levels == null ? Map.of() : Map.copyOf(levels);
    }

    public void setThinkingLevel(String connectionId, String modelName, String level) {
        var fresh = readToChange();
        fresh.thinkingLevels.computeIfAbsent(connectionId.trim().toLowerCase(Locale.ROOT), id -> new LinkedHashMap<>())
                .put(modelName, level);
        write(fresh);
        this.model = fresh;
    }

    /** Takes over what another process, e.g. the engine of another project, has saved since. */
    public void reload() {
        try {
            this.model = parse(file, agentPropertiesFile);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("failed to read llm provider store {} again, going on with what is known: {}", file, e.getMessage());
        }
    }

    /** A file that cannot be read may still hold API keys, so it must not be written over. */
    private FileModel readToChange() {
        try {
            return parse(file, agentPropertiesFile);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("cannot read " + file + ", so nothing was changed: " + e.getMessage(), e);
        }
    }

    private void stripConflictingAliasOnOtherProfiles(List<LlmProviderProfile> existingProfiles, String newId) {
        for (var other : existingProfiles) {
            if (other.id != null && !other.id.equalsIgnoreCase(newId) && other.legacyAliases != null) {
                other.legacyAliases.removeIf(alias -> alias != null && alias.equalsIgnoreCase(newId));
            }
        }
    }

    private void backupV1IfNeeded() throws IOException {
        if (!Files.exists(file)) return;
        var backup = file.resolveSibling(V1_BACKUP_NAME);
        if (Files.exists(backup)) return;
        var rawBytes = Files.readAllBytes(file);
        var existingVersion = readVersionQuietly(rawBytes);
        if (existingVersion != null && existingVersion >= VERSION) return;
        AtomicFiles.write(backup, rawBytes);
        restrictPermissions(backup);
    }

    private void write(FileModel fresh) {
        fresh.version = VERSION;
        try {
            var parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            backupV1IfNeeded();
            AtomicFiles.writeString(file, JsonUtil.toJson(fresh));
            restrictPermissions(file);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("failed to write " + file + ": " + e.getMessage(), e);
        }
    }

    /** Defensive copy for callers that need to build a profile from a map, e.g. tests. */
    public Optional<Map<String, String>> reasoningEffortMap(String id) {
        return resolveProfile(id).map(profile -> profile.reasoningEffortMap);
    }

    public static final class FileModel {
        public Integer version = VERSION;
        @Property(name = "default")
        public String defaultConnection;
        public String serverModel;
        public Map<String, Map<String, String>> thinkingLevels = new LinkedHashMap<>();
        public List<LlmProviderProfile> profiles = new ArrayList<>();
    }
}
