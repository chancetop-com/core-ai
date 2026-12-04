package ai.core.cli.appserver;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class SessionModelStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void setAndLoadAcrossInstances() {
        var store = new SessionModelStore(tempDir);
        assertTrue(store.model("s1").isEmpty());
        store.set("s1", "model-b", "litellm");

        var entry = new SessionModelStore(tempDir).model("s1").orElseThrow();
        assertEquals("model-b", entry.model);
        assertEquals("litellm", entry.provider);
        assertEquals("server", entry.connectionId);
        assertEquals("server", entry.effectiveConnectionId());
    }

    @Test
    void dualWritesDirectConnectionIdAndReadsLegacyV1Entries() throws Exception {
        var store = new SessionModelStore(tempDir);
        store.set("s-mm", "MiniMax-M4", "minimax");

        var reloaded = new SessionModelStore(tempDir).model("s-mm").orElseThrow();
        assertEquals("minimax", reloaded.connectionId);
        assertEquals("minimax", reloaded.provider);
        assertEquals("MiniMax-M4", reloaded.model);

        Files.writeString(tempDir.resolve("models.json"),
                "{\"legacy-ds\":{\"model\":\"MiniMax-M4\",\"provider\":\"deepseek\"},\"legacy-srv\":{\"model\":\"claude-sonnet-4\",\"provider\":\"litellm\"}}");
        var legacy = new SessionModelStore(tempDir);
        assertEquals("deepseek", legacy.model("legacy-ds").orElseThrow().effectiveConnectionId());
        assertEquals("server", legacy.model("legacy-srv").orElseThrow().effectiveConnectionId());
    }

    @Test
    void removePersists() {
        var store = new SessionModelStore(tempDir);
        store.set("s1", "model-b", "openai");
        store.remove("s1");
        assertTrue(new SessionModelStore(tempDir).model("s1").isEmpty());
    }

    @Test
    void corruptFileFallsBackToEmpty() throws Exception {
        Files.writeString(tempDir.resolve("models.json"), "not json");

        var store = new SessionModelStore(tempDir);
        assertTrue(store.model("s1").isEmpty());
        store.set("s1", "model-b", "openai");
        assertEquals("model-b", new SessionModelStore(tempDir).model("s1").orElseThrow().model);
    }
}
