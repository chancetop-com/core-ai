package ai.core.api;

import ai.core.api.server.ToolApprovalWebService;
import core.framework.api.web.service.Path;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * core-ng keeps one node per dynamic path position and rejects two paths passing through it with
 * different variable names ("found conflict dynamic pattern"), so the server refuses to boot. The
 * clash only exists across web services, e.g. {@code /api/runs/:id} next to
 * {@code /api/runs/:runId/approvals}, which is why no single service test caught it. This scans
 * every web service interface in {@code ai.core.api.server} and requires the variable names to
 * agree per path position.
 *
 * @author core-ai-cli
 */
class ApiRoutePathVariableConflictTest {
    private static final String API_PACKAGE = "ai.core.api.server";
    private static final String API_PACKAGE_PATH = API_PACKAGE.replace('.', '/');

    private static File codeSource() {
        try {
            return new File(ToolApprovalWebService.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    // the api module reaches this test runtime either as a classes directory or as a jar
    private static List<String> classNames() {
        var location = codeSource();
        return location.isDirectory() ? classNamesInDirectory(new File(location, API_PACKAGE_PATH), API_PACKAGE) : classNamesInJar(location);
    }

    private static List<String> classNamesInDirectory(File directory, String packageName) {
        var names = new ArrayList<String>();
        var files = directory.listFiles();
        if (files == null) {
            return names;
        }
        for (var file : files) {
            if (file.isDirectory()) {
                names.addAll(classNamesInDirectory(file, packageName + "." + file.getName()));
                continue;
            }
            if (isApiClassFile(file.getName())) {
                names.add(packageName + "." + simpleClassName(file.getName()));
            }
        }
        return names;
    }

    private static List<String> classNamesInJar(File jar) {
        try (var jarFile = new JarFile(jar)) {
            return jarFile.stream()
                          .map(ZipEntry::getName)
                          .map(ApiRoutePathVariableConflictTest::apiClassNameInJar)
                          .filter(Objects::nonNull)
                          .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean isApiClassFile(String fileName) {
        return fileName.endsWith(".class") && !fileName.contains("$");
    }

    private static String simpleClassName(String fileName) {
        return fileName.substring(0, fileName.length() - ".class".length());
    }

    private static String apiClassNameInJar(String entryName) {
        if (entryName.startsWith(API_PACKAGE_PATH + "/") && isApiClassFile(entryName)) {
            return simpleClassName(entryName).replace('/', '.');
        }
        return null;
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
     * Mirrors the core-ng path trie: one dynamic node owns every path passing through it, so all of
     * them have to agree on the variable name whatever follows the segment.
     */
    private static Map<String, Set<String>> dynamicNamesByPrefix(List<String> paths) {
        var names = new LinkedHashMap<String, Set<String>>();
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
