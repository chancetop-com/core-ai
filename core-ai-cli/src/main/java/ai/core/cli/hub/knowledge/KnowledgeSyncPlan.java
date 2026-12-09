package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Pure planning for {@code knowledge sync}: walks a local folder of Markdown files, maps them onto canonical knowledge
 * paths under a prefix, splits them into request-sized batches and works out which remote EXTERNAL mirrors to archive.
 *
 * @author xander
 */
public final class KnowledgeSyncPlan {
    static final int MAX_FILE_BYTES = 512 * 1024;
    static final int MAX_BATCH_ITEMS = 200;
    static final long MAX_BATCH_BYTES = 4L * 1024 * 1024;
    static final String MANAGED_EXTERNAL = "EXTERNAL";
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of("node_modules", "build", "target", "dist", "out");

    public static String normalizePrefix(String raw) {
        var value = raw == null || raw.isBlank() ? "/" : Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).replace('\\', '/');
        if (value.contains("..")) throw new IllegalArgumentException("--prefix must not contain '..': " + raw);
        var prefix = new StringBuilder(value.length() + 2);
        if (!value.startsWith("/")) prefix.append('/');
        prefix.append(value);
        if (!value.endsWith("/")) prefix.append('/');
        return prefix.toString().replaceAll("/{2,}", "/");
    }

    public static Plan scan(Path root, String prefix, String sourceUrlBase) throws IOException {
        if (!Files.isDirectory(root)) throw new IllegalArgumentException("not a directory: " + root);
        List<Path> candidates;
        try (Stream<Path> walk = Files.walk(root)) {
            candidates = walk.filter(file -> Files.isRegularFile(file) && included(root.relativize(file))).toList();
        }
        var files = new ArrayList<SyncFile>();
        var skipped = new ArrayList<Skipped>();
        for (var file : candidates) {
            var entry = read(root, file, prefix, sourceUrlBase);
            if (entry.file() != null) files.add(entry.file());
            else skipped.add(entry.skipped());
        }
        files.sort(Comparator.comparing(SyncFile::path));
        skipped.sort(Comparator.comparing(Skipped::relativePath));
        return new Plan(files, skipped);
    }

    public static List<List<SyncFile>> batches(List<SyncFile> files) {
        var batches = new ArrayList<List<SyncFile>>();
        var current = new ArrayList<SyncFile>();
        long bytes = 0;
        for (var file : files) {
            if (!current.isEmpty() && (current.size() >= MAX_BATCH_ITEMS || bytes + file.bytes() > MAX_BATCH_BYTES)) {
                batches.add(current);
                current = new ArrayList<>();
                bytes = 0;
            }
            current.add(file);
            bytes += file.bytes();
        }
        if (!current.isEmpty()) batches.add(current);
        return batches;
    }

    public static List<KnowledgeDocumentSummaryView> toArchive(Collection<KnowledgeDocumentSummaryView> remote, Set<String> localPaths, String prefix) {
        var result = new ArrayList<KnowledgeDocumentSummaryView>();
        for (var doc : remote) {
            if (MANAGED_EXTERNAL.equals(doc.managedBy) && doc.path != null && doc.path.startsWith(prefix) && !localPaths.contains(doc.path)) {
                result.add(doc);
            }
        }
        result.sort(Comparator.comparing(doc -> doc.path));
        return result;
    }

    static String knowledgePath(String prefix, String relativePath) {
        var relative = Normalizer.normalize(relativePath.replace('\\', '/'), Normalizer.Form.NFC);
        var lower = relative.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".markdown")) relative = relative.substring(0, relative.length() - ".markdown".length()) + ".md";
        return prefix + relative;
    }

    static String sourceUrl(String base, String relativePath) {
        if (base == null || base.isBlank()) return null;
        var url = new StringBuilder(base.trim());
        if (url.charAt(url.length() - 1) != '/') url.append('/');
        var segments = relativePath.replace('\\', '/').split("/");
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) url.append('/');
            url.append(URLEncoder.encode(segments[i], StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return url.toString();
    }

    private static boolean included(Path relative) {
        int count = relative.getNameCount();
        for (int i = 0; i < count; i++) {
            var segment = relative.getName(i).toString();
            if (segment.startsWith(".")) return false;
            if (i < count - 1 && SKIPPED_DIRECTORIES.contains(segment)) return false;
        }
        return count > 0 && isMarkdown(relative.getName(count - 1).toString());
    }

    private static boolean isMarkdown(String name) {
        var lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md") || lower.endsWith(".markdown");
    }

    private static Entry read(Path root, Path file, String prefix, String sourceUrlBase) throws IOException {
        var relative = root.relativize(file).toString().replace('\\', '/');
        if (Files.size(file) > MAX_FILE_BYTES) return new Entry(null, new Skipped(relative, "larger than " + MAX_FILE_BYTES + " bytes"));
        var bytes = Files.readAllBytes(file);
        try {
            var content = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
            return new Entry(new SyncFile(knowledgePath(prefix, relative), relative, content, bytes.length, sourceUrl(sourceUrlBase, relative)), null);
        } catch (CharacterCodingException e) {
            return new Entry(null, new Skipped(relative, "not valid UTF-8"));
        }
    }

    private KnowledgeSyncPlan() {
    }

    private record Entry(SyncFile file, Skipped skipped) {
    }

    public record SyncFile(String path, String relativePath, String content, long bytes, String sourceUrl) {
    }

    public record Skipped(String relativePath, String reason) {
    }

    public record Plan(List<SyncFile> files, List<Skipped> skipped) {
    }
}
