package ai.core.cli.appserver;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class SessionAgentStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void setAndLoadAcrossInstances() {
        var store = new SessionAgentStore(tempDir);
        assertTrue(store.agent("s1").isEmpty());
        store.set("s1", "dispatcher");

        assertEquals("dispatcher", new SessionAgentStore(tempDir).agent("s1").orElseThrow());
    }

    @Test
    void removeAndRetainOnlyPersist() {
        var store = new SessionAgentStore(tempDir);
        store.set("s1", "dispatcher");
        store.set("s2", "dispatcher");
        store.remove("s1");
        assertTrue(new SessionAgentStore(tempDir).agent("s1").isEmpty());

        store.retainOnly(Set.of("s2"));
        assertEquals(Set.of("s2"), new SessionAgentStore(tempDir).ids());
    }

    @Test
    void corruptFileFallsBackToEmpty() throws Exception {
        Files.writeString(tempDir.resolve("agents.json"), "not json");

        var store = new SessionAgentStore(tempDir);
        assertTrue(store.agent("s1").isEmpty());
        store.set("s1", "dispatcher");
        assertEquals("dispatcher", new SessionAgentStore(tempDir).agent("s1").orElseThrow());
    }
}
