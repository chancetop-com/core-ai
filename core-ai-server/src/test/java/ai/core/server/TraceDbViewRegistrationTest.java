package ai.core.server;

import core.framework.db.Column;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * core-ng validates a view class only when {@code db().view()} registers it, and an unregistered one fails
 * the first query with "view class is not registered" instead of failing the startup, so a trace row class
 * that nobody registered reaches a pod as a runtime 500. This scans the trace packages for db view classes
 * and requires each of them in {@link TraceDbModule#views()}.
 *
 * @author stephen
 */
class TraceDbViewRegistrationTest {
    private static Path classesRoot() {
        try {
            return Path.of(TraceDbModule.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Path> classFiles(Path root) {
        try (var files = Files.walk(root.resolve("ai/core/server/trace"))) {
            return files.filter(file -> file.toString().endsWith(".class")).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String className(Path root, Path file) {
        var relative = root.relativize(file).toString();
        return relative.substring(0, relative.length() - ".class".length()).replace('\\', '.').replace('/', '.');
    }

    private static boolean isDbView(Class<?> candidate) {
        for (var field : candidate.getDeclaredFields()) {
            if (field.isAnnotationPresent(Column.class)) return true;
        }
        return false;
    }

    @Test
    void everyTraceRowViewIsRegistered() {
        var root = classesRoot();
        var registered = TraceDbModule.views();
        var missing = new ArrayList<String>();
        for (var file : classFiles(root)) {
            var name = className(root, file);
            if (name.contains("$") || !name.endsWith("Row")) continue;
            Class<?> viewClass;
            try {
                viewClass = Class.forName(name, false, Thread.currentThread().getContextClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
            if (isDbView(viewClass) && !registered.contains(viewClass)) missing.add(name);
        }
        assertEquals(List.of(), missing, "trace db views missing from TraceDbModule.views()");
    }
}
