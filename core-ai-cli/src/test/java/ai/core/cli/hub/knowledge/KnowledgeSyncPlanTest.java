package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * @author xander
 */
class KnowledgeSyncPlanTest {
    @TempDir
    Path root;

    @Test
    void normalizesPrefix() {
        assertEquals("/", KnowledgeSyncPlan.normalizePrefix(null));
        assertEquals("/docs/", KnowledgeSyncPlan.normalizePrefix("docs"));
        assertEquals("/a/b/", KnowledgeSyncPlan.normalizePrefix("\\a//b\\"));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeSyncPlan.normalizePrefix("/a/../b"));
    }

    @Test
    void scansMarkdownAndSkipsHiddenLargeAndBinaryFiles() throws IOException {
        write("README.md", "# Readme");
        write("processes/order fulfil.markdown", "# Order");
        write("processes/notes.txt", "ignored");
        write(".git/HEAD.md", "ignored");
        write("node_modules/pkg/README.md", "ignored");
        write(".hidden.md", "ignored");
        Files.write(root.resolve("binary.md"), new byte[]{(byte) 0xC3, (byte) 0x28});
        write("big.md", "x".repeat(KnowledgeSyncPlan.MAX_FILE_BYTES + 1));

        var plan = KnowledgeSyncPlan.scan(root, "/docs/", "https://github.com/org/repo/blob/main/docs");

        assertEquals(List.of("/docs/README.md", "/docs/processes/order fulfil.md"), plan.files().stream().map(KnowledgeSyncPlan.SyncFile::path).toList());
        assertEquals("https://github.com/org/repo/blob/main/docs/processes/order%20fulfil.markdown", plan.files().get(1).sourceUrl());
        assertEquals("# Readme", plan.files().get(0).content());
        assertEquals(List.of("big.md", "binary.md"), plan.skipped().stream().map(KnowledgeSyncPlan.Skipped::relativePath).toList());
    }

    @Test
    void leavesSourceUrlEmptyWithoutBase() {
        assertNull(KnowledgeSyncPlan.sourceUrl(null, "a.md"));
        assertEquals("https://x/y/a%2Bb.md", KnowledgeSyncPlan.sourceUrl("https://x/y/", "a+b.md"));
    }

    @Test
    void splitsBatchesByCountAndBytes() {
        var files = new ArrayList<KnowledgeSyncPlan.SyncFile>();
        for (int i = 0; i < KnowledgeSyncPlan.MAX_BATCH_ITEMS + 5; i++) files.add(file("/a" + i + ".md", 10));
        assertEquals(List.of(KnowledgeSyncPlan.MAX_BATCH_ITEMS, 5), KnowledgeSyncPlan.batches(files).stream().map(List::size).toList());

        long half = KnowledgeSyncPlan.MAX_BATCH_BYTES / 2;
        var big = List.of(file("/a.md", half), file("/b.md", half), file("/c.md", 1));
        assertEquals(List.of(2, 1), KnowledgeSyncPlan.batches(big).stream().map(List::size).toList());
        assertEquals(List.of(), KnowledgeSyncPlan.batches(List.of()));
    }

    @Test
    void archivesOnlyMissingExternalDocumentsUnderPrefix() {
        var remote = List.of(summary("/docs/keep.md", "EXTERNAL"), summary("/docs/gone.md", "EXTERNAL"),
                summary("/docs/native.md", "NATIVE"), summary("/other/gone.md", "EXTERNAL"));

        var stale = KnowledgeSyncPlan.toArchive(remote, Set.of("/docs/keep.md"), "/docs/");

        assertEquals(List.of("/docs/gone.md"), stale.stream().map(doc -> doc.path).toList());
    }

    private void write(String relative, String content) throws IOException {
        var file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private KnowledgeSyncPlan.SyncFile file(String path, long bytes) {
        return new KnowledgeSyncPlan.SyncFile(path, path.substring(1), "", bytes, null);
    }

    private KnowledgeDocumentSummaryView summary(String path, String managedBy) {
        var view = new KnowledgeDocumentSummaryView();
        view.id = "id" + path;
        view.path = path;
        view.managedBy = managedBy;
        return view;
    }
}
