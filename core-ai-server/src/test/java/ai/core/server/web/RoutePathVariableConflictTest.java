package ai.core.server.web;

import ai.core.api.server.ToolApprovalWebService;
import core.framework.api.web.service.Path;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * core-ng rejects two dynamic path segments that share a position under the same static prefix but use
 * different variable names ("found conflict dynamic pattern"), and the app then refuses to boot. No unit
 * test of a single web service can see the other service's pattern, so the conflict only surfaces as a
 * crash-looping pod (e.g. {@code /api/runs/:id} next to {@code /api/runs/:runId/approvals}). This scans
 * every web service interface in {@code ai.core.api.server} and requires dynamic variable names to be
 * consistent per path position.
 *
 * @author core-ai-cli
 */
class RoutePathVariableConflictTest {
    private static final String API_PACKAGE = "ai/core/api/server";

    private static java.nio.file.Path classesRoot() {
        try {
            var location = java.nio.file.Path.of(ToolApprovalWebService.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            // the api module reaches the server test runtime either as a classes directory or as a jar
            return Files.isDirectory(location) ? location : FileSystems.newFileSystem(location, Map.of()).getPath("/");
        } catch (URISyntaxException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> classNames() {
        var root = classesRoot();
        try (var files = Files.walk(root.resolve(API_PACKAGE))) {
            return files.filter(file -> file.toString().endsWith(".class"))
                        .map(file -> root.relativize(file).toString())
                        .filter(name -> !name.contains("$"))
                        .map(name -> name.substring(0, name.length() - ".class".length()).replace('\\', '.').replace('/', '.'))
                        .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> declaredPaths() {
        var paths = new ArrayList<String>();
        for (var name : classNames()) {
            Class<?> type;
            try {
                type = Class.forName(name, false, Thread.currentThread().getContextClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
            if (!type.isInterface()) {
                continue;
            }
            var classPath = type.getAnnotation(Path.class);
            for (var method : type.getDeclaredMethods()) {
                var methodPath = method.getAnnotation(Path.class);
                if (methodPath == null) {
                    continue;
                }
                paths.add(classPath == null ? methodPath.value() : classPath.value() + methodPath.value());
            }
        }
        return paths;
    }

    /**
     * Mirrors the core-ng path trie: one dynamic node owns every path passing through it, so all of them
     * must agree on the variable name whatever follows the segment.
     */
    private static Map<String, TreeSet<String>> dynamicNamesByPrefix(List<String> paths) {
        var names = new LinkedHashMap<String, TreeSet<String>>();
        for (var path : paths) {
            var prefix = new StringBuilder();
            for (var segment : path.split("/")) {
                if (segment.isEmpty()) {
                    continue;
                }
                if (segment.startsWith(":")) {
                    names.computeIfAbsent(prefix.toString(), key -> new TreeSet<>()).add(segment.substring(1));
                    prefix.append("/*");
                } else {
                    prefix.append('/').append(segment);
                }
            }
        }
        return names;
    }

    @Test
    void dynamicPathVariableNamesAreConsistentPerPrefix() {
        var paths = declaredPaths();
        assertTrue(paths.size() > 100, "expected to scan the api web services, found " + paths.size() + " paths");

        var conflicts = new ArrayList<String>();
        for (var entry : dynamicNamesByPrefix(paths).entrySet()) {
            if (entry.getValue().size() > 1) {
                conflicts.add(entry.getKey() + " -> " + entry.getValue());
            }
        }
        assertEquals(List.of(), conflicts, "conflicting dynamic path variable names under one prefix: " + conflicts);
    }
}
