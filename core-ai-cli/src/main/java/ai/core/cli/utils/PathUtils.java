package ai.core.cli.utils;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Utility class for managing core-ai paths and directories.
 */
public final class PathUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(PathUtils.class);

    private static final Path HOME_DIR = Path.of(System.getProperty("user.home"));
    private static final Path CORE_AI_DIR = HOME_DIR.resolve(".core-ai");

    public static final Path DEFAULT_CONFIG = CORE_AI_DIR.resolve("agent.properties");
    public static final Path LLM_PROVIDERS = CORE_AI_DIR.resolve("llm-providers.json");
    public static final Path CHATGPT_PLAN = CORE_AI_DIR.resolve("chatgpt-plan.json");
    public static final Path SESSIONS_BASE_DIR = CORE_AI_DIR.resolve("sessions");
    public static final Path PLUGINS_DIR = CORE_AI_DIR.resolve("plugins");
    public static final Path LIB_DIR = CORE_AI_DIR.resolve("lib");

    /**
     * Get sessions directory for a given workspace.
     * If the workspace path has no meaningful file name (e.g. root "/"), "root" is used as fallback.
     */
    public static String sessionsDir(Path workspace) {
        var name = workspace.getFileName();
        var dirName = (name != null && !name.toString().isEmpty()) ? name.toString() : "root";
        return SESSIONS_BASE_DIR.resolve(dirName).toString();
    }

    /**
     * Directory name for a workspace: the basename for the first claimant, then a stable hash of
     * the workspace identity, then a numeric suffix for further collisions.
     */
    public static String sessionDirName(String basename, String identity, int collision) {
        var base = basename == null || basename.isBlank() ? "root" : basename;
        if (collision <= 0) return base;
        var hash = sha256Hex(identity == null || identity.isBlank() ? base : identity).substring(0, 8);
        return collision == 1 ? base + "-" + hash : base + "-" + hash + "-" + collision;
    }

    private static String sha256Hex(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            var builder = new StringBuilder(digest.length * 2);
            for (var b : digest) {
                builder.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * Get the JAR path where this application is running from.
     * Used to extract bundled resources like skills.
     */
    public static Path getJarPath() {
        String jarPath = System.getProperty("core.ai.jar.path");
        if (jarPath != null && !jarPath.isBlank()) {
            return Path.of(jarPath);
        }

        try {
            var protectionDomain = PathUtils.class.getProtectionDomain();
            var codeSource = protectionDomain.getCodeSource();
            if (codeSource != null) {
                var url = codeSource.getLocation();
                if (url != null && "file".equals(url.getProtocol())) {
                    return Path.of(url.toURI());
                }
            }
        } catch (Exception e) {
            LOGGER.debug("Failed to get JAR path from classloader: {}", e.getMessage());
        }

        Path homeJar = LIB_DIR.resolve("core-ai-cli.jar");
        if (Files.exists(homeJar)) {
            return homeJar;
        }

        LOGGER.warn("Could not determine JAR path, skills initialization may fail");
        return Path.of("core-ai-cli.jar");
    }

    private PathUtils() { }
}
