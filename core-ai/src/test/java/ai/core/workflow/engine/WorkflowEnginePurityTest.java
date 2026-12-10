package ai.core.workflow.engine;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guardrail verifying that the relocated workflow engine core remains free of
 * server, I/O, networking, SQL, and orchestration-runtime concepts.
 *
 * @author Stephen
 */
class WorkflowEnginePurityTest {
    private static final Path ENGINE_SOURCE_DIR = Path.of("src", "main", "java", "ai", "core", "workflow", "engine");

    private static final List<String> FORBIDDEN_IMPORT_PREFIXES = List.of(
        "ai.core.server.",
        "java.io.",
        "java.nio.",
        "java.net.",
        "java.sql."
    );

    private static final Set<String> FORBIDDEN_WORDS = Set.of(
        "version",
        "lease",
        "session",
        "approval"
    );

    private static final Pattern IMPORT_PATTERN = Pattern.compile("^\\s*import\\s+(?:static\\s+)?([\\w.*]+)\\s*;");
    private static final Pattern WORD_SPLIT_PATTERN = Pattern.compile("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|[^a-zA-Z]+");

    private static List<Path> engineJavaFiles() throws IOException {
        assertTrue(Files.isDirectory(ENGINE_SOURCE_DIR),
            "Expected workflow engine source directory to exist: " + ENGINE_SOURCE_DIR.toAbsolutePath());
        try (Stream<Path> stream = Files.walk(ENGINE_SOURCE_DIR)) {
            List<Path> files = stream
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".java"))
                .sorted()
                .toList();
            assertFalse(files.isEmpty(),
                "Expected at least one .java source file under: " + ENGINE_SOURCE_DIR.toAbsolutePath());
            return files;
        }
    }

    private static void collectForbiddenImports(Path file, List<String> lines, List<String> violations) {
        for (int i = 0; i < lines.size(); i++) {
            Matcher matcher = IMPORT_PATTERN.matcher(lines.get(i));
            if (matcher.find()) {
                checkImportPrefix(file, i + 1, matcher.group(1), violations);
            }
        }
    }

    private static void checkImportPrefix(Path file, int lineNumber, String imported, List<String> violations) {
        for (String prefix : FORBIDDEN_IMPORT_PREFIXES) {
            if (imported.startsWith(prefix)) {
                violations.add(file.getFileName() + ":" + lineNumber + " forbidden import: " + imported);
            }
        }
    }

    private static void collectForbiddenWords(Path file, List<String> lines, List<String> violations) {
        for (int i = 0; i < lines.size(); i++) {
            checkLineWords(file, i + 1, lines.get(i), violations);
        }
    }

    private static void checkLineWords(Path file, int lineNumber, String line, List<String> violations) {
        for (String token : WORD_SPLIT_PATTERN.split(line)) {
            if (token.isEmpty()) {
                continue;
            }
            String lower = token.toLowerCase(Locale.ROOT);
            if (FORBIDDEN_WORDS.contains(lower)) {
                violations.add(file.getFileName() + ":" + lineNumber + " forbidden word '" + lower + "' in: " + line.trim());
            }
        }
    }

    @Test
    void engineSourcesHaveNoForbiddenImports() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : engineJavaFiles()) {
            collectForbiddenImports(file, Files.readAllLines(file, StandardCharsets.UTF_8), violations);
        }
        assertTrue(violations.isEmpty(), "Forbidden imports found:\n" + String.join("\n", violations));
    }

    @Test
    void engineSourcesHaveNoForbiddenConcepts() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : engineJavaFiles()) {
            collectForbiddenWords(file, Files.readAllLines(file, StandardCharsets.UTF_8), violations);
        }
        assertTrue(violations.isEmpty(), "Forbidden concepts found:\n" + String.join("\n", violations));
    }
}
