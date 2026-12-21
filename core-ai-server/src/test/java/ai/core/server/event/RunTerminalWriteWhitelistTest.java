package ai.core.server.event;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Architectural guardrails: (T13) all {@code AgentRun} terminal writes must route through
 * {@link AgentRunLifecycleTransitions}, and (T25) runtime SQL in event PG stores must not contain
 * single-quote literals.
 *
 * @author stephen
 */
class RunTerminalWriteWhitelistTest {
    private static final Set<String> ALLOWED_RUN_TERMINAL_WRITERS = Set.of(
            "AgentRunLifecycleTransitions.java",
            "AgentRunStore.java",
            "PgAgentRunStore.java");

    private static final List<Pattern> FORBIDDEN_DIRECT_CALLS = List.of(
            Pattern.compile("agentRunStore\\s*\\.\\s*replaceIfUnfinished\\s*\\("),
            Pattern.compile("agentRunStore\\s*\\.\\s*failIfUnfinished\\s*\\("),
            Pattern.compile("agentRunStore\\s*\\.\\s*cancelIfUnfinished\\s*\\("),
            Pattern.compile("agentRunStore\\s*\\.\\s*reconcileIfUnfinished\\s*\\("),
            Pattern.compile("agentRunStore\\s*\\.\\s*markRunningIfPending\\s*\\("),
            Pattern.compile("agentRunStore\\s*\\.\\s*rejectIfPending\\s*\\("),
            Pattern.compile("agentRunStore\\s*\\.\\s*replace\\s*\\("));

    private static final Pattern STRING_LITERAL = Pattern.compile("\"([^\"\\\\]|\\\\.)*\"");

    @Test
    void allAgentRunTerminalWritesRouteThroughLifecycleTransitions() throws IOException {
        var root = Path.of("src/main/java");
        var violations = new ArrayList<String>();
        try (var stream = Files.walk(root)) {
            for (var path : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                var fileNamePath = path.getFileName();
                if (fileNamePath == null) continue;
                var fileName = fileNamePath.toString();
                if (ALLOWED_RUN_TERMINAL_WRITERS.contains(fileName)) continue;
                var content = Files.readString(path);
                for (var pattern : FORBIDDEN_DIRECT_CALLS) {
                    if (pattern.matcher(content).find()) {
                        violations.add(path + " matched " + pattern.pattern());
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), "Direct AgentRunStore terminal writes outside AgentRunLifecycleTransitions: " + violations);
    }

    @Test
    void eventPgStoresContainZeroSingleQuotesInSqlLiterals() throws IOException {
        var files = List.of(
                Path.of("src/main/java/ai/core/server/event/PgEventStore.java"),
                Path.of("src/main/java/ai/core/server/event/PgEventSubscriptionStore.java"),
                Path.of("src/main/java/ai/core/server/event/PgEventDeliveryStore.java"));
        var violations = new ArrayList<String>();
        for (var file : files) {
            var content = Files.readString(file);
            var matcher = STRING_LITERAL.matcher(content);
            while (matcher.find()) {
                var literal = matcher.group();
                if (literal.indexOf('\'') != -1) {
                    violations.add(file.getFileName() + ": " + literal);
                }
            }
        }
        assertTrue(violations.isEmpty(), "Single quotes found in PG store string literals: " + violations);
    }
}
