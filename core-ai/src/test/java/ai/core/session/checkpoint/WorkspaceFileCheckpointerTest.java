package ai.core.session.checkpoint;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies durable workspace file-level checkpointing, idempotent per-turn snapshots,
 * multi-turn rewind, disk reload, workspace boundary enforcement, and blob deduplication.
 *
 * @author Stephen
 */
class WorkspaceFileCheckpointerTest {

    @Test
    void multipleEditsInSameTurnRewindToOriginalPreTurnContent(@TempDir Path tempDir) throws Exception {
        var workspace = tempDir.resolve("ws");
        var storage = tempDir.resolve("storage");
        Files.createDirectories(workspace);
        var file = workspace.resolve("hello.txt");
        Files.writeString(file, "original-v0", StandardCharsets.UTF_8);

        var checkpointer = new WorkspaceFileCheckpointer(storage, "sess-1", workspace);

        assertTrue(checkpointer.snapshotBeforeMutation("t1", file, "edit_file"));
        Files.writeString(file, "edit-1", StandardCharsets.UTF_8);

        assertFalse(checkpointer.snapshotBeforeMutation("t1", file, "edit_file"),
                "second snapshot in same turn must keep original pre-turn state");
        Files.writeString(file, "edit-2", StandardCharsets.UTF_8);

        var report = checkpointer.rewindTurn("t1");
        assertEquals(1, report.restoredFiles().size());
        assertTrue(report.deletedFiles().isEmpty());
        assertTrue(report.skippedFiles().isEmpty());
        assertEquals("original-v0", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void newlyCreatedFileIsDeletedOnRewind(@TempDir Path tempDir) throws Exception {
        var workspace = tempDir.resolve("ws");
        var storage = tempDir.resolve("storage");
        Files.createDirectories(workspace);
        var newFile = workspace.resolve("nested/created.txt");

        var checkpointer = new WorkspaceFileCheckpointer(storage, "sess-2", workspace);
        assertTrue(checkpointer.snapshotBeforeMutation("t1", newFile, "write_file"));
        Files.createDirectories(newFile.getParent());
        Files.writeString(newFile, "brand new content", StandardCharsets.UTF_8);
        assertTrue(Files.exists(newFile));

        var report = checkpointer.rewindTurn("t1");
        assertTrue(report.restoredFiles().isEmpty());
        assertEquals(1, report.deletedFiles().size());
        assertEquals(1, report.totalAffected());
        assertFalse(report.isEmpty());
        assertFalse(Files.exists(newFile));
    }

    @Test
    void multiTurnRewindFromTurnRevertsLaterTurnsWhilePreservingEarlierTurn(@TempDir Path tempDir) throws Exception {
        var workspace = tempDir.resolve("ws");
        var storage = tempDir.resolve("storage");
        Files.createDirectories(workspace);
        var shared = workspace.resolve("shared.txt");
        var createdInT2 = workspace.resolve("t2-only.txt");
        var createdInT3 = workspace.resolve("t3-only.txt");
        Files.writeString(shared, "v0", StandardCharsets.UTF_8);

        var checkpointer = new WorkspaceFileCheckpointer(storage, "sess-3", workspace);

        checkpointer.snapshotBeforeMutation("t1", shared, "edit_file");
        Files.writeString(shared, "v1", StandardCharsets.UTF_8);

        checkpointer.snapshotBeforeMutation("t2", shared, "edit_file");
        Files.writeString(shared, "v2", StandardCharsets.UTF_8);
        checkpointer.snapshotBeforeMutation("t2", createdInT2, "write_file");
        Files.writeString(createdInT2, "t2-content", StandardCharsets.UTF_8);

        checkpointer.snapshotBeforeMutation("t3", shared, "edit_file");
        Files.writeString(shared, "v3", StandardCharsets.UTF_8);
        checkpointer.snapshotBeforeMutation("t3", createdInT2, "edit_file");
        Files.writeString(createdInT2, "t2-edited-in-t3", StandardCharsets.UTF_8);
        checkpointer.snapshotBeforeMutation("t3", createdInT3, "write_file");
        Files.writeString(createdInT3, "t3-content", StandardCharsets.UTF_8);

        var report = checkpointer.rewindFromTurn("t2");
        assertEquals(1, report.restoredFiles().size());
        assertEquals(2, report.deletedFiles().size());
        assertTrue(report.skippedFiles().isEmpty());
        assertEquals("v1", Files.readString(shared, StandardCharsets.UTF_8));
        assertFalse(Files.exists(createdInT2));
        assertFalse(Files.exists(createdInT3));
        assertEquals(List.of("t1"), checkpointer.checkpointedTurns());
    }

    @Test
    void reloadedCheckpointerRewindsAccuratelyAndRespectsRewindMarkers(@TempDir Path tempDir) throws Exception {
        var workspace = tempDir.resolve("ws");
        var storage = tempDir.resolve("storage");
        Files.createDirectories(workspace);
        var file = workspace.resolve("app.txt");
        Files.writeString(file, "initial", StandardCharsets.UTF_8);

        var original = new WorkspaceFileCheckpointer(storage, "sess-4", workspace);
        original.snapshotBeforeMutation("t1", file, "edit_file");
        Files.writeString(file, "after-t1", StandardCharsets.UTF_8);
        original.snapshotBeforeMutation("t2", file, "edit_file");
        Files.writeString(file, "after-t2", StandardCharsets.UTF_8);

        var reloaded = WorkspaceFileCheckpointer.load(storage, "sess-4", workspace);
        assertEquals(List.of("t1", "t2"), reloaded.checkpointedTurns());

        var report = reloaded.rewindTurn("t2");
        assertEquals(1, report.restoredFiles().size());
        assertEquals("after-t1", Files.readString(file, StandardCharsets.UTF_8));

        var afterRewindReload = WorkspaceFileCheckpointer.load(storage, "sess-4", workspace);
        assertEquals(List.of("t1"), afterRewindReload.checkpointedTurns());
        assertTrue(afterRewindReload.rewindTurn("t2").isEmpty());
    }

    @Test
    void workspaceBoundaryGuardBlocksPathsOutsideWorkspace(@TempDir Path tempDir) throws Exception {
        var workspace = tempDir.resolve("ws");
        var outside = tempDir.resolve("outside.txt");
        var storage = tempDir.resolve("storage");
        Files.createDirectories(workspace);
        Files.writeString(outside, "sensitive", StandardCharsets.UTF_8);

        var checkpointer = new WorkspaceFileCheckpointer(storage, "sess-5", workspace);
        assertFalse(checkpointer.snapshotBeforeMutation("t1", outside, "write_file"));
        assertFalse(checkpointer.snapshotBeforeMutation("t1", Path.of("../outside.txt"), "write_file"));
        assertTrue(checkpointer.checkpointedTurns().isEmpty());
    }

    @Test
    void oversizedFilesAreSkippedAndIdenticalBlobsAreDeduplicated(@TempDir Path tempDir) throws Exception {
        var workspace = tempDir.resolve("ws");
        var storage = tempDir.resolve("storage");
        Files.createDirectories(workspace);
        var large = workspace.resolve("large.bin");
        var fileA = workspace.resolve("a.txt");
        var fileB = workspace.resolve("b.txt");
        Files.write(large, new byte[2048]);
        Files.writeString(fileA, "same-content", StandardCharsets.UTF_8);
        Files.writeString(fileB, "same-content", StandardCharsets.UTF_8);

        var checkpointer = new WorkspaceFileCheckpointer(storage, "sess-6", workspace, 1024);
        assertFalse(checkpointer.snapshotBeforeMutation("t1", large, "write_file"));
        assertTrue(checkpointer.snapshotBeforeMutation("t1", fileA, "edit_file"));
        assertTrue(checkpointer.snapshotBeforeMutation("t2", fileB, "edit_file"));

        try (var blobs = Files.list(checkpointer.blobsDir())) {
            assertEquals(1, blobs.count(), "identical content across files/turns must share one SHA-256 blob");
        }
    }
}
