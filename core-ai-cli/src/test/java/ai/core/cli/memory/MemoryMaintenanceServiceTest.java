package ai.core.cli.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryMaintenanceServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void rebuildsTheIndexAndRunsAtMostOncePerDay() throws IOException {
        var workspace = tempDir.resolve("ws");
        var page = workspace.resolve(".core-ai/knowledge/project/page.md");
        var parent = page.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(page, "# Page\n");
        var changedCallbacks = new AtomicInteger(0);
        var service = new MemoryMaintenanceService(workspace, () -> null, changedCallbacks::incrementAndGet);

        var result = service.run();

        assertNotNull(result);
        assertTrue(result.changed());
        assertEquals(1, changedCallbacks.get(), "callback must run once when index changes");
        assertTrue(Files.readString(workspace.resolve(".core-ai/knowledge/MEMORY.md"))
                .contains("project/page.md"));
        assertFalse(service.runDailyIfDue(), "a manual run already counted for today");
    }

    @Test
    void doesNotInvokeCallbackWhenIndexUnchanged() throws IOException {
        var workspace = tempDir.resolve("ws-unchanged");
        var page = workspace.resolve(".core-ai/knowledge/project/page.md");
        var parent = page.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(page, "# Page\n");
        var changedCallbacks = new AtomicInteger(0);
        var service = new MemoryMaintenanceService(workspace, () -> null, changedCallbacks::incrementAndGet);

        var first = service.run();
        assertNotNull(first);
        assertTrue(first.changed());
        assertEquals(1, changedCallbacks.get());

        var second = service.run();
        assertNotNull(second);
        assertFalse(second.changed());
        assertEquals(1, changedCallbacks.get(), "callback must not run when index did not change");
    }
}
