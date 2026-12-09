package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentItem;
import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubExitCodes;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;

/**
 * Executes a {@link KnowledgeSyncPlan} against the server: resolves the space, upserts in batches, then optionally archives
 * EXTERNAL mirrors under the prefix that no longer exist locally. Archiving never runs when nothing was found locally.
 *
 * @author xander
 */
public class KnowledgeSyncRunner {
    static KnowledgeBaseView resolveBase(List<KnowledgeBaseView> bases, String idOrName) {
        for (var base : bases) {
            if (idOrName.equals(base.id)) return base;
        }
        var byName = bases.stream().filter(base -> base.name != null && base.name.trim().equalsIgnoreCase(idOrName.trim())).toList();
        if (byName.size() == 1) return byName.getFirst();
        if (byName.size() > 1) throw new HubCliError(HubExitCodes.USAGE, "knowledge space name is ambiguous, pass the id instead: " + idOrName);
        var names = bases.stream().map(base -> base.name).filter(name -> name != null && !name.isBlank()).toList();
        var hint = names.isEmpty()
                ? " (no space is visible to core-ai-cli; a space owner must enable allow_cli_access)"
                : " (available spaces: " + String.join(", ", names) + ")";
        throw new HubCliError(HubExitCodes.NOT_FOUND, "knowledge space not found: " + idOrName + hint);
    }

    private final KnowledgeHubClient client;
    private final Consumer<String> progress;

    public KnowledgeSyncRunner(KnowledgeHubClient client, Consumer<String> progress) {
        this.client = client;
        this.progress = progress;
    }

    public Report run(Request request, KnowledgeSyncPlan.Plan plan) {
        var base = resolveBase(client.bases(), request.space());
        if (request.prune() && plan.files().isEmpty()) {
            throw new HubCliError(HubExitCodes.USAGE, "no Markdown files found locally; refusing to --prune every document under " + request.prefix());
        }
        var report = new Report(base.id, base.name, request, plan);
        if (!request.dryRun()) upsert(base.id, request, plan, report);
        if (request.prune()) prune(base.id, request, plan, report);
        return report;
    }

    private void upsert(String kbId, Request request, KnowledgeSyncPlan.Plan plan, Report report) {
        var batches = KnowledgeSyncPlan.batches(plan.files());
        for (int i = 0; i < batches.size(); i++) {
            var batch = batches.get(i);
            progress.accept("uploading batch " + (i + 1) + "/" + batches.size() + " (" + batch.size() + " files)");
            var upsert = new BatchUpsertKnowledgeDocumentsRequest();
            upsert.sourceRef = request.sourceRef();
            upsert.items = batch.stream().map(file -> item(file, request.sourceVersion())).toList();
            var response = client.batchUpsert(kbId, upsert);
            report.created += value(response.created);
            report.updated += value(response.updated);
            report.unchanged += value(response.unchanged);
            report.skippedStale += value(response.skipped);
            if (response.results == null) continue;
            for (var result : response.results) {
                if ("REJECTED".equals(result.outcome)) report.rejected.add(new Rejected(result.path, result.message));
            }
        }
    }

    private void prune(String kbId, Request request, KnowledgeSyncPlan.Plan plan, Report report) {
        var localPaths = new HashSet<String>();
        for (var file : plan.files()) localPaths.add(file.path());
        var stale = KnowledgeSyncPlan.toArchive(client.documents(kbId, request.prefix()), localPaths, request.prefix());
        for (var doc : stale) {
            if (!request.dryRun()) client.archive(kbId, doc.id);
            report.archived.add(doc.path);
        }
    }

    private BatchUpsertKnowledgeDocumentItem item(KnowledgeSyncPlan.SyncFile file, long sourceVersion) {
        var item = new BatchUpsertKnowledgeDocumentItem();
        item.path = file.path();
        item.content = file.content();
        item.sourceUrl = file.sourceUrl();
        item.sourceVersion = sourceVersion;
        return item;
    }

    private int value(Integer count) {
        return count == null ? 0 : count;
    }

    public record Request(String space, String prefix, long sourceVersion, String sourceRef, boolean prune, boolean dryRun) {
    }

    public record Rejected(String path, String message) {
    }

    public static final class Report {
        public final String kbId;
        public final String kbName;
        public final String prefix;
        public final long sourceVersion;
        public final int files;
        public final List<KnowledgeSyncPlan.Skipped> skippedLocal;
        public final boolean dryRun;
        public final List<Rejected> rejected = new ArrayList<>();
        public final List<String> archived = new ArrayList<>();
        public int created;
        public int updated;
        public int unchanged;
        public int skippedStale;

        Report(String kbId, String kbName, Request request, KnowledgeSyncPlan.Plan plan) {
            this.kbId = kbId;
            this.kbName = kbName;
            this.prefix = request.prefix();
            this.sourceVersion = request.sourceVersion();
            this.files = plan.files().size();
            this.skippedLocal = plan.skipped();
            this.dryRun = request.dryRun();
        }
    }
}
