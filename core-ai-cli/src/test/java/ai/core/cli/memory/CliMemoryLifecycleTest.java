package ai.core.cli.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Verifies subagent isolation for {@link CliMemoryLifecycle}.
 *
 * @author Stephen
 */
class CliMemoryLifecycleTest {

    @TempDir
    Path tempDir;

    @Test
    void doesNotInheritInSubagent() {
        var service = new MemoryTriggerService(tempDir);
        var lifecycle = new CliMemoryLifecycle(service, true);

        assertFalse(lifecycle.inheritInSubagent());
    }
}
