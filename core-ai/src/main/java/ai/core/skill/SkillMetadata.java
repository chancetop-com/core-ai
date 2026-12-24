package ai.core.skill;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * @author xander
 */
public final class SkillMetadata {
    private static final Pattern SKILL_NAME_PATTERN = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");
    private static final int MAX_SKILL_NAME_LENGTH = 64;

    public static boolean isValidName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_SKILL_NAME_LENGTH) return false;
        return SKILL_NAME_PATTERN.matcher(name).matches();
    }

    public static Builder builder(String name, String description, String path) {
        return new Builder(name, description, path);
    }

    private final String skillId;
    private final String digest;
    private final String tier;
    private final String namespace;
    private final String name;
    private final String description;
    private final String path;
    private final String skillDir;
    private final String content;
    private final String license;
    private final String compatibility;
    private final Map<String, String> metadata;
    private final List<String> allowedTools;
    private final List<String> uiEvents;
    private final List<String> resources;

    private SkillMetadata(Builder builder) {
        this.skillId = builder.skillId;
        this.digest = builder.digest;
        this.tier = builder.tier;
        this.namespace = builder.namespace;
        this.name = builder.name;
        this.description = builder.description;
        this.path = builder.path;
        this.skillDir = builder.skillDir;
        this.content = builder.content;
        this.license = builder.license;
        this.compatibility = builder.compatibility;
        this.metadata = Collections.unmodifiableMap(new LinkedHashMap<>(builder.metadata));
        this.allowedTools = List.copyOf(builder.allowedTools);
        this.uiEvents = List.copyOf(builder.uiEvents);
        this.resources = List.copyOf(builder.resources);
    }

    public String getSkillId() {
        return skillId;
    }

    public String getDigest() {
        return digest;
    }

    public String getTier() {
        return tier;
    }

    public String getNamespace() {
        return namespace;
    }

    public String getName() {
        return name;
    }

    public String getQualifiedName() {
        if (namespace == null || namespace.isEmpty()) return name;
        return namespace + "/" + name;
    }

    public String getDescription() {
        return description;
    }

    public String getPath() {
        return path;
    }

    public String getSkillDir() {
        return skillDir;
    }

    public String getContent() {
        return content;
    }

    public List<String> getResources() {
        return resources;
    }

    public String getLicense() {
        return license;
    }

    public String getCompatibility() {
        return compatibility;
    }

    public Map<String, String> getMetadata() {
        return metadata;
    }

    public List<String> getAllowedTools() {
        return allowedTools;
    }

    public List<String> getUiEvents() {
        return uiEvents;
    }

    public static final class Builder {
        private final String name;
        private final String description;
        private final String path;
        private String skillId;
        private String digest;
        private String tier;
        private String namespace;
        private String skillDir;
        private String content;
        private String license;
        private String compatibility;
        private Map<String, String> metadata = Collections.emptyMap();
        private List<String> allowedTools = Collections.emptyList();
        private List<String> uiEvents = Collections.emptyList();
        private List<String> resources = Collections.emptyList();

        private Builder(String name, String description, String path) {
            this.name = name;
            this.description = description;
            this.path = path;
        }

        public Builder skillId(String skillId) {
            this.skillId = skillId;
            return this;
        }

        public Builder digest(String digest) {
            this.digest = digest;
            return this;
        }

        public Builder tier(String tier) {
            this.tier = tier;
            return this;
        }

        public Builder namespace(String namespace) {
            this.namespace = namespace;
            return this;
        }

        public Builder skillDir(String skillDir) {
            this.skillDir = skillDir;
            return this;
        }

        public Builder content(String content) {
            this.content = content;
            return this;
        }

        public Builder resources(List<String> resources) {
            this.resources = resources != null ? resources : Collections.emptyList();
            return this;
        }

        public Builder license(String license) {
            this.license = license;
            return this;
        }

        public Builder compatibility(String compatibility) {
            this.compatibility = compatibility;
            return this;
        }

        public Builder metadata(Map<String, String> metadata) {
            this.metadata = metadata != null ? metadata : Collections.emptyMap();
            return this;
        }

        public Builder allowedTools(List<String> allowedTools) {
            this.allowedTools = allowedTools != null ? allowedTools : Collections.emptyList();
            return this;
        }

        public Builder uiEvents(List<String> uiEvents) {
            this.uiEvents = uiEvents != null ? uiEvents : Collections.emptyList();
            return this;
        }

        public SkillMetadata build() {
            return new SkillMetadata(this);
        }
    }
}
