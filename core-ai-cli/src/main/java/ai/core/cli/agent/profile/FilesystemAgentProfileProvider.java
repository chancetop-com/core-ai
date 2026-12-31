package ai.core.cli.agent.profile;

import ai.core.agent.profile.AgentProfile;
import ai.core.agent.profile.AgentProfileKind;
import ai.core.agent.profile.AgentProfileProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Scans a directory for agent definition markdown files (*.md)
 * and parses them into AgentProfile objects.
 *
 * @author lim chen
 */
public class FilesystemAgentProfileProvider implements AgentProfileProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(FilesystemAgentProfileProvider.class);
    private static final Pattern FRONTMATTER_PATTERN = Pattern.compile("^---\\s*\\r?\\n(.*?)\\r?\\n---\\s*\\r?\\n", Pattern.DOTALL);

    private static List<String> toolNames(Object value) {
        if (value instanceof List<?> tools) {
            List<String> toolList = new ArrayList<>();
            for (Object t : tools) {
                if (t instanceof String s && !s.isBlank()) toolList.add(s.trim());
            }
            return toolList;
        }
        if (value instanceof String text) {
            List<String> toolList = new ArrayList<>();
            for (String token : text.split(",")) {
                if (!token.isBlank()) toolList.add(token.trim());
            }
            return toolList;
        }
        return null;
    }

    private final Path agentsDir;
    private final int priority;

    public FilesystemAgentProfileProvider(Path agentsDir, int priority) {
        this.agentsDir = agentsDir;
        this.priority = priority;
    }

    @Override
    public List<AgentProfile> provide() {
        if (!Files.isDirectory(agentsDir)) {
            return List.of();
        }
        List<AgentProfile> profiles = new ArrayList<>();
        try (var stream = Files.newDirectoryStream(agentsDir, "*.md")) {
            for (Path file : stream) {
                parseAndAdd(profiles, file);
            }
        } catch (IOException e) {
            LOGGER.warn("failed to scan agents directory: {}", agentsDir, e);
        }
        return profiles;
    }

    private void parseAndAdd(List<AgentProfile> profiles, Path file) {
        try {
            AgentProfile profile = parseFile(file);
            if (profile != null) {
                profiles.add(profile);
            }
        } catch (Exception e) {
            LOGGER.warn("failed to load agent profile from {}", file, e);
        }
    }

    @Override
    public int priority() {
        return priority;
    }

    private AgentProfile parseFile(Path file) {
        String content;
        try {
            content = Files.readString(file);
        } catch (IOException e) {
            LOGGER.warn("failed to read agent file: {}", file, e);
            return null;
        }

        String fileName = deriveName(file);
        var matcher = FRONTMATTER_PATTERN.matcher(content);
        if (matcher.find()) {
            return parseWithFrontmatter(fileName, matcher.group(1), content.substring(matcher.end()).trim(), file);
        }
        return parseWithoutFrontmatter(fileName, content, file);
    }

    private AgentProfile parseWithFrontmatter(String fileName, String yamlStr, String body, Path file) {
        try {
            LoaderOptions options = new LoaderOptions();
            options.setCodePointLimit(1024 * 1024);
            Yaml yaml = new Yaml(new SafeConstructor(options));
            Map<String, Object> data = yaml.load(yamlStr);
            if (data == null) {
                LOGGER.warn("empty YAML frontmatter in {}", file);
                return null;
            }

            String name = (String) data.getOrDefault("name", fileName);
            if (name == null || name.isBlank()) {
                name = fileName;
            }

            String description = (String) data.get("description");
            if (description == null || description.isBlank()) {
                LOGGER.warn("missing description in {}", file);
                return null;
            }

            AgentProfile profile = buildBaseProfile(name, description, body, file);

            applyOptionalFields(data, profile);
            return profile;
        } catch (Exception e) {
            LOGGER.warn("failed to parse YAML frontmatter in {}", file, e);
            return null;
        }
    }

    private AgentProfile buildBaseProfile(String name, String description, String body, Path file) {
        return new AgentProfile()
                .name(name)
                .description(description)
                .systemPrompt(body.isEmpty() ? "" : body)
                .path(file.toString())
                .source("filesystem")
                .priority(priority);
    }

    private void applyOptionalFields(Map<String, Object> data, AgentProfile profile) {
        var model = (String) data.get("model");
        if (model != null) {
            profile.model(model);
        }
        var temperature = (Number) data.get("temperature");
        if (temperature != null) {
            profile.temperature(temperature.doubleValue());
        }
        var maxTurnNumber = data.get("maxTurnNumber");
        if (maxTurnNumber instanceof Number number) {
            profile.maxTurnNumber(number.intValue());
        }
        var turnTimeoutSeconds = data.get("turnTimeoutSeconds");
        if (turnTimeoutSeconds instanceof Number number) {
            profile.turnTimeoutSeconds(number.intValue());
        }
        var kind = data.get("kind");
        if (kind instanceof String text) {
            profile.kind(AgentProfileKind.from(text));
        }
        var tools = toolNames(data.get("tools"));
        if (tools != null) {
            profile.tools(tools);
        }
        var disallowedTools = toolNames(data.get("disallowedTools"));
        if (disallowedTools != null) {
            profile.disallowedTools(disallowedTools);
        }
    }

    private AgentProfile parseWithoutFrontmatter(String name, String content, Path file) {
        if (content.isBlank()) {
            LOGGER.warn("empty agent file: {}", file);
            return null;
        }
        // When no YAML frontmatter, use the filename as description and entire content as system prompt
        return new AgentProfile()
                .name(name)
                .description("Custom agent: " + name)
                .systemPrompt(content.trim())
                .path(file.toString())
                .source("filesystem")
                .priority(priority);
    }

    String deriveName(Path file) {
        Path fileNamePath = file.getFileName();
        if (fileNamePath == null) return file.toString();
        String fileName = fileNamePath.toString();
        int dotIndex = fileName.lastIndexOf('.');
        return dotIndex > 0 ? fileName.substring(0, dotIndex) : fileName;
    }
}
