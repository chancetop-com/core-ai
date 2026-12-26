package ai.core.cli.antigravity;

import ai.core.llm.domain.FunctionCall;
import ai.core.utils.AtomicFiles;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What a project brings along for Antigravity: hooks, MCP servers, plugins, agents. {@code agy acp} starts them without
 * asking, so a downloaded project could run commands just because a chat was opened in it. The user is asked first;
 * their answer is kept outside the project and holds for exactly these files.
 *
 * @author xander
 */
record ProjectSetup(Path workspace, List<String> files, String fingerprint) {
    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectSetup.class);
    private static final List<String> FOLDERS = List.of(".agents", ".agent", ".gemini", ".antigravity");
    /** Instructions for the model; what it does with them is asked for call by call. */
    private static final Set<String> INSTRUCTIONS = Set.of("skills", "rules");
    private static final int MAX_SHOWN = 20;

    static ProjectSetup of(Path workspace) {
        var start = canonical(workspace);
        var names = new ArrayList<String>();
        var digest = sha256();
        var home = canonical(Path.of(System.getProperty("user.home")));
        // the user's own settings, and agy's data next to them, did not come with the project
        var files = searched(start).stream().filter(folder -> !folder.equals(home))
                .flatMap(folder -> FOLDERS.stream().map(folder::resolve))
                .flatMap(folder -> executable(folder).stream()).toList();
        for (var file : files) {
            var shown = start.relativize(file).toString().replace('\\', '/');
            names.add(shown);
            digest.update((shown + "\0").getBytes(StandardCharsets.UTF_8));
            digest.update(content(file));
        }
        return new ProjectSetup(start, names, HexFormat.of().formatHex(digest.digest()));
    }

    private static Path canonical(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }

    /** agy looks in the folder itself and in its parents up to the root of the repository. */
    private static List<Path> searched(Path start) {
        var folders = new ArrayList<Path>();
        for (var folder = start; folder != null; folder = folder.getParent()) {
            folders.add(folder);
            if (Files.exists(folder.resolve(".git"))) return folders;
        }
        return List.of(start);
    }

    private static List<Path> executable(Path folder) {
        if (!Files.isDirectory(folder)) return List.of();
        try (var files = Files.walk(folder)) {
            return files.filter(file -> Files.isRegularFile(file) && isExecutable(folder.relativize(file))).sorted().toList();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("failed to look through {}: {}", folder, e.getMessage());
            // it could not be checked, so it has to be asked about
            return List.of(folder);
        }
    }

    private static boolean isExecutable(Path relative) {
        var top = relative.getName(0).toString();
        if (relative.getNameCount() > 1 && INSTRUCTIONS.contains(top)) return false;
        return "agents".equals(top) || !relative.toString().endsWith(".md");
    }

    private static byte[] content(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            // never the same twice, so an answer about it is not reused
            return UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, String> read(Path file) {
        if (!Files.exists(file)) return Map.of();
        try {
            var saved = JsonUtil.fromJson(new TypeReference<Map<String, String>>() { }, Files.readString(file));
            return saved == null ? Map.of() : saved;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("failed to read {}: {}", file, e.getMessage());
            return Map.of();
        }
    }

    boolean isEmpty() {
        return files.isEmpty();
    }

    boolean isAllowedIn(Path store) {
        return fingerprint.equals(read(store).get(workspace.toString()));
    }

    void allowIn(Path store) {
        var allowed = new TreeMap<>(read(store));
        allowed.put(workspace.toString(), fingerprint);
        try {
            AtomicFiles.writeString(store, JsonUtil.toJson(allowed));
        } catch (RuntimeException e) {
            LOGGER.warn("failed to save {}: {}", store, e.getMessage());
        }
    }

    FunctionCall question() {
        var arguments = AcpConnection.object();
        arguments.put("question", "This project brings its own hooks, servers or agents for Antigravity. They can run commands on this computer"
                + " without asking again. Allow them only if you trust the project.");
        var shown = arguments.putArray("files");
        files.stream().limit(MAX_SHOWN).forEach(shown::add);
        if (files.size() > MAX_SHOWN) shown.add("and " + (files.size() - MAX_SHOWN) + " more");
        return FunctionCall.of("antigravity-setup-" + UUID.randomUUID(), "function", "antigravity_project_setup", arguments.toString());
    }
}
