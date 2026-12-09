package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentResult;
import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;
import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubExitCodes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class KnowledgeSyncRunnerTest {
    private KnowledgeHubClient client;
    private KnowledgeSyncRunner runner;

    @BeforeEach
    void setUp() {
        client = mock(KnowledgeHubClient.class);
        when(client.bases()).thenReturn(List.of(base("kb-1", "Engineering Handbook"), base("kb-2", "Biz Processes")));
        runner = new KnowledgeSyncRunner(client, message -> { });
    }

    @Test
    void resolvesSpaceByIdOrName() {
        var bases = List.of(base("kb-1", "Docs"), base("kb-2", "docs "), base("kb-3", "Other"));
        assertEquals("kb-3", KnowledgeSyncRunner.resolveBase(bases, "other").id);
        assertEquals("kb-2", KnowledgeSyncRunner.resolveBase(bases, "kb-2").id);
        var ambiguous = assertThrows(HubCliError.class, () -> KnowledgeSyncRunner.resolveBase(bases, "docs"));
        assertEquals(HubExitCodes.USAGE, ambiguous.exitCode);
        var missing = assertThrows(HubCliError.class, () -> KnowledgeSyncRunner.resolveBase(List.of(), "x"));
        assertEquals(HubExitCodes.NOT_FOUND, missing.exitCode);
    }

    @Test
    void upsertsFilesAndArchivesMissingMirrors() {
        when(client.batchUpsert(eq("kb-1"), any())).thenReturn(response(1, 0, 1, List.of(result("/docs/bad.md", "REJECTED", "too big"))));
        var remote = new KnowledgeDocumentSummaryView();
        remote.id = "doc-old";
        remote.path = "/docs/old.md";
        remote.managedBy = "EXTERNAL";
        when(client.documents("kb-1", "/docs/")).thenReturn(List.of(remote));

        var report = runner.run(request(true, false), plan("/docs/a.md", "/docs/b.md"));

        var captor = ArgumentCaptor.forClass(BatchUpsertKnowledgeDocumentsRequest.class);
        verify(client).batchUpsert(eq("kb-1"), captor.capture());
        assertEquals("git:abc", captor.getValue().sourceRef);
        assertEquals(List.of(42L, 42L), captor.getValue().items.stream().map(item -> item.sourceVersion).toList());
        assertEquals(1, report.created);
        assertEquals(1, report.unchanged);
        assertEquals(1, report.rejected.size());
        assertEquals(List.of("/docs/old.md"), report.archived);
        verify(client).archive("kb-1", "doc-old");
    }

    @Test
    void dryRunNeverWrites() {
        var remote = new KnowledgeDocumentSummaryView();
        remote.id = "doc-old";
        remote.path = "/docs/old.md";
        remote.managedBy = "EXTERNAL";
        when(client.documents("kb-1", "/docs/")).thenReturn(List.of(remote));

        var report = runner.run(request(true, true), plan("/docs/a.md"));

        verify(client, never()).batchUpsert(anyString(), any());
        verify(client, never()).archive(anyString(), anyString());
        assertEquals(List.of("/docs/old.md"), report.archived);
    }

    @Test
    void refusesToPruneWhenNothingFoundLocally() {
        var error = assertThrows(HubCliError.class, () -> runner.run(request(true, false), plan()));
        assertEquals(HubExitCodes.USAGE, error.exitCode);
        verify(client, never()).documents(anyString(), anyString());
    }

    private KnowledgeSyncRunner.Request request(boolean prune, boolean dryRun) {
        return new KnowledgeSyncRunner.Request("engineering handbook", "/docs/", 42L, "git:abc", prune, dryRun);
    }

    private KnowledgeSyncPlan.Plan plan(String... paths) {
        var files = new ArrayList<KnowledgeSyncPlan.SyncFile>();
        for (var path : paths) files.add(new KnowledgeSyncPlan.SyncFile(path, path.substring(6), "# x", 3, null));
        return new KnowledgeSyncPlan.Plan(files, List.of());
    }

    private KnowledgeBaseView base(String id, String name) {
        var view = new KnowledgeBaseView();
        view.id = id;
        view.name = name;
        return view;
    }

    private BatchUpsertKnowledgeDocumentsResponse response(int created, int updated, int unchanged, List<BatchUpsertKnowledgeDocumentResult> results) {
        var response = new BatchUpsertKnowledgeDocumentsResponse();
        response.created = created;
        response.updated = updated;
        response.unchanged = unchanged;
        response.skipped = 0;
        response.rejected = (int) results.stream().filter(r -> "REJECTED".equals(r.outcome)).count();
        response.results = results;
        return response;
    }

    private BatchUpsertKnowledgeDocumentResult result(String path, String outcome, String message) {
        var result = new BatchUpsertKnowledgeDocumentResult();
        result.path = path;
        result.outcome = outcome;
        result.message = message;
        return result;
    }
}
