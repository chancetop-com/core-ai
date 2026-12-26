package ai.core.skill;


import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * @author stephen
 */
public class FilesystemSkillProvider implements SkillProvider {
    private final String name;
    private final String path;
    private final int priority;
    private final int maxFileSize;

    private List<SkillMetadata> cached;

    public FilesystemSkillProvider(String name, String path, int priority, int maxFileSize) {
        this.name = name;
        this.path = path;
        this.priority = priority;
        this.maxFileSize = maxFileSize;
    }

    public FilesystemSkillProvider(String name, String path, int priority) {
        this(name, path, priority, 10 * 1024 * 1024);
    }

    @Override
    public List<SkillMetadata> listSkills() {
        if (cached == null) {
            var loader = new SkillLoader(maxFileSize);
            cached = loader.loadFromSource(path);
        }
        return cached;
    }

    @Override
    public String readContent(SkillMetadata skill) {
        if (skill.getPath() == null) {
            throw new SkillLoadException("skill has no filesystem path: " + skill.getName());
        }
        try {
            byte[] bytes = Files.readAllBytes(Path.of(skill.getPath()));
            if (bytes.length > maxFileSize) {
                throw new SkillLoadException("skill file exceeds max size (" + maxFileSize + "): " + skill.getPath());
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new SkillLoadException("failed to read skill file: " + skill.getPath(), e);
        }
    }

    @Override
    public String readResource(SkillMetadata skill, String resourcePath) {
        if (skill.getSkillDir() == null) {
            throw new SkillLoadException("skill has no directory: " + skill.getName());
        }
        var direct = Path.of(skill.getSkillDir(), resourcePath);
        var root = realRoot();
        if (root != null) {
            var content = readWithinRoot(direct, root);
            if (content == null) content = readFromSharedRoot(root, skill.getSkillDir(), resourcePath);
            if (content != null) return content;
        }
        throw new SkillLoadException("failed to read resource: " + direct);
    }

    // SkillLoader reports skill directories below the real root, so every comparison uses the real root as well
    private Path realRoot() {
        if (path == null) return null;
        try {
            return Path.of(path).toRealPath();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The resource path comes from the model, so check where the file really is: neither {@code ..} segments
     * nor symlinks may lead outside the provider root.
     */
    private String readWithinRoot(Path file, Path root) {
        if (!Files.isRegularFile(file)) return null;
        try {
            var real = file.toRealPath();
            return real.startsWith(root) ? Files.readString(real, StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            throw new SkillLoadException("failed to read resource: " + file, e);
        }
    }

    /**
     * A skill inside a multi-skill tree may reference a file by its shared-root path (for example
     * {@code ads/references/x.md} from a skill below a {@code skills/} root). Look for that path on each
     * ancestor of the skill directory, bounded by the provider root so a skill cannot read outside the
     * tree it was discovered in.
     */
    private String readFromSharedRoot(Path root, String skillDir, String resourcePath) {
        var dir = Path.of(skillDir).toAbsolutePath().normalize();
        if (!dir.startsWith(root)) return null;
        for (var ancestor = dir.getParent(); ancestor != null && ancestor.startsWith(root); ancestor = ancestor.getParent()) {
            var candidate = ancestor.resolve(resourcePath).normalize();
            if (!candidate.startsWith(root)) continue;
            var content = readWithinRoot(candidate, root);
            if (content != null) return content;
        }
        return null;
    }

    @Override
    public int priority() {
        return priority;
    }

    public String getName() {
        return name;
    }

    public String getPath() {
        return path;
    }
}
