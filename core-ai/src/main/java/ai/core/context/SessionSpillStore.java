package ai.core.context;

import ai.core.sandbox.Sandbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

/**
 * @author stephen
 */
final class SessionSpillStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionSpillStore.class);
    private static final String TEMP_DIR_NAME = "core-ai";
    private static final String ROOT_OVERRIDE_PROPERTY = "core.ai.spill.dir";
    private static final String SANDBOX_DIR = "/tmp/" + TEMP_DIR_NAME;
    private static final Duration RETENTION = Duration.ofDays(7);
    private static final String OWNER_DIR_PERMISSIONS = "rwx------";
    private static final String OWNER_FILE_PERMISSIONS = "rw-------";

    static String store(String fileNamePrefix, String content, String sessionId, Sandbox sandbox) {
        String fileName = sanitizeFileName(fileNamePrefix) + "_" + Instant.now().toEpochMilli() + "_"
            + randomSuffix() + ".txt";
        if (sandbox != null) {
            return uploadToSandbox(sandbox, content, fileName, sessionId);
        }
        return writeToFile(content, fileName, sessionId);
    }

    static void deleteLocal(String storedPath) {
        if (storedPath == null || storedPath.startsWith(SANDBOX_DIR)) {
            return;
        }
        try {
            Files.deleteIfExists(Path.of(storedPath));
        } catch (IOException e) {
            LOGGER.debug("Failed to delete spilled file {}", storedPath, e);
        }
    }

    private static String uploadToSandbox(Sandbox sandbox, String content, String fileName, String sessionId) {
        String path = SANDBOX_DIR + "/" + safeSessionName(sessionId) + "/" + fileName;
        try {
            sandbox.uploadFile(path, content.getBytes(StandardCharsets.UTF_8));
            return path;
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to upload spilled content to the sandbox, continuing without a stored file", e);
            return null;
        }
    }

    private static String writeToFile(String content, String fileName, String sessionId) {
        Path root = root();
        Path sessionDir = root.resolve(safeSessionName(sessionId));
        try {
            Files.createDirectories(sessionDir);
            restrictPermissions(root, OWNER_DIR_PERMISSIONS);
            restrictPermissions(sessionDir, OWNER_DIR_PERMISSIONS);
            Path filePath = sessionDir.resolve(fileName);
            Files.write(filePath, content.getBytes(StandardCharsets.UTF_8));
            restrictPermissions(filePath, OWNER_FILE_PERMISSIONS);
            purgeExpired();
            return filePath.toString();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Failed to write spilled content to a local file, continuing without a stored file", e);
            return null;
        }
    }

    private static Path root() {
        String override = System.getProperty(ROOT_OVERRIDE_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return Path.of(System.getProperty("java.io.tmpdir"), TEMP_DIR_NAME);
    }

    private static void restrictPermissions(Path path, String permissions) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        } catch (UnsupportedOperationException | IOException e) {
            LOGGER.debug("POSIX permissions are not applied to {}", path, e);
        }
    }

    private static void purgeExpired() {
        Path root = root();
        if (!Files.isDirectory(root)) {
            return;
        }
        Instant cutoff = Instant.now().minus(RETENTION);
        try (Stream<Path> sessions = Files.list(root)) {
            sessions.filter(Files::isDirectory).forEach(dir -> purgeSessionDir(dir, cutoff));
        } catch (IOException e) {
            LOGGER.debug("Failed to sweep spilled files under {}", root, e);
        }
    }

    private static void purgeSessionDir(Path dir, Instant cutoff) {
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(path -> isExpired(path, cutoff)).forEach(SessionSpillStore::deleteQuietly);
        } catch (IOException e) {
            LOGGER.debug("Failed to sweep spilled files in {}", dir, e);
            return;
        }
        deleteIfEmpty(dir);
    }

    private static void deleteIfEmpty(Path dir) {
        try {
            Files.delete(dir);
        } catch (DirectoryNotEmptyException e) {
            LOGGER.debug("Spilled files are still in use under {}", dir);
        } catch (IOException e) {
            LOGGER.debug("Failed to delete {}", dir, e);
        }
    }

    private static boolean isExpired(Path path, Instant cutoff) {
        try {
            return Files.getLastModifiedTime(path).toInstant().isBefore(cutoff);
        } catch (IOException e) {
            LOGGER.debug("Failed to read the timestamp of {}", path, e);
            return false;
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.debug("Failed to delete {}", path, e);
        }
    }

    private static String randomSuffix() {
        return String.format("%08x", ThreadLocalRandom.current().nextInt());
    }

    private static String sanitizeFileName(String name) {
        String sanitized = name.replaceAll("[^a-zA-Z0-9_-]", "_");
        return sanitized.isEmpty() ? "spill" : sanitized.toLowerCase(Locale.ROOT);
    }

    private static String safeSessionName(String sessionId) {
        return sanitizeFileName(sessionId != null ? sessionId : "default");
    }

    private SessionSpillStore() {
    }
}
