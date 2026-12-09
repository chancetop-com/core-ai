package ai.core.cli.hub.knowledge;

import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mirrors a local folder of Markdown files (a Git docs directory, an exported site snapshot) into a knowledge space as
 * read-only EXTERNAL documents. Unchanged files are no-ops on the server, so it is safe to run on every CI build.
 *
 * @author xander
 */
@Command(name = "sync", description = "Mirror local Markdown files into a knowledge space as read-only EXTERNAL documents")
class KnowledgeSyncCommand extends HubCommandBase {
    @Parameters(index = "0", paramLabel = "space", description = "Knowledge space id or name")
    String space;

    @Parameters(index = "1", paramLabel = "dir", description = "Local folder scanned recursively for *.md / *.markdown")
    Path dir;

    @Option(names = "--prefix", description = "Knowledge path prefix for the synced files (default /)")
    String prefix;

    @Option(names = "--source-url-base", description = "Base URL of the source, e.g. https://github.com/org/repo/blob/main/docs/")
    String sourceUrlBase;

    @Option(names = "--source-version", description = "Monotonic version for this run, e.g. the commit time (default: now in epoch ms)")
    Long sourceVersion;

    @Option(names = "--source-ref", description = "Lineage recorded on each revision, e.g. git:<sha> (default cli-sync)")
    String sourceRef;

    @Option(names = "--prune", description = "Archive EXTERNAL documents under the prefix that no longer exist locally")
    boolean prune;

    @Option(names = "--dry-run", description = "Scan and report without writing to the server")
    boolean dryRun;

    @Override
    protected Integer execute() {
        var normalizedPrefix = KnowledgeSyncPlan.normalizePrefix(prefix);
        KnowledgeSyncPlan.Plan plan;
        try {
            plan = KnowledgeSyncPlan.scan(dir.toAbsolutePath().normalize(), normalizedPrefix, sourceUrlBase);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        metadata("found " + plan.files().size() + " Markdown files in " + dir + (plan.skipped().isEmpty() ? "" : ", skipped " + plan.skipped().size()));
        var credentials = credentials();
        var client = new KnowledgeHubClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure());
        var request = new KnowledgeSyncRunner.Request(space, normalizedPrefix,
                sourceVersion != null ? sourceVersion : System.currentTimeMillis(),
                sourceRef == null || sourceRef.isBlank() ? "cli-sync" : sourceRef.trim(), prune, dryRun);
        var report = new KnowledgeSyncRunner(client, this::metadata).run(request, plan);
        if (json()) {
            HubRenderer.printJson(toJson(report));
        } else {
            render(report);
        }
        if (!report.rejected.isEmpty()) {
            if (!json()) ConsoleWriter.printError("error: " + report.rejected.size() + " documents were rejected by the server");
            return HubExitCodes.TOOL_ERROR;
        }
        return HubExitCodes.SUCCESS;
    }

    private void render(KnowledgeSyncRunner.Report report) {
        var mode = report.dryRun ? "Dry run for " : "Synced ";
        ConsoleWriter.println(mode + report.files + " files into " + report.kbName + " under " + report.prefix);
        if (!report.dryRun) {
            ConsoleWriter.println("  created " + report.created + ", updated " + report.updated + ", unchanged " + report.unchanged
                + ", stale skipped " + report.skippedStale + ", rejected " + report.rejected.size());
        }
        if (!report.archived.isEmpty()) {
            ConsoleWriter.println("  " + (report.dryRun ? "would archive " : "archived ") + report.archived.size() + ": " + preview(report.archived));
        }
        for (var skipped : report.skippedLocal) {
            ConsoleWriter.printError("skipped " + skipped.relativePath() + ": " + skipped.reason());
        }
        for (var rejected : report.rejected) {
            ConsoleWriter.printError("rejected " + rejected.path() + ": " + rejected.message());
        }
    }

    private String preview(List<String> paths) {
        int limit = 10;
        var shown = String.join(", ", paths.subList(0, Math.min(limit, paths.size())));
        return paths.size() > limit ? shown + ", ..." : shown;
    }

    private Map<String, Object> toJson(KnowledgeSyncRunner.Report report) {
        var out = new LinkedHashMap<String, Object>();
        out.put("kb_id", report.kbId);
        out.put("kb_name", report.kbName);
        out.put("prefix", report.prefix);
        out.put("source_version", report.sourceVersion);
        out.put("dry_run", report.dryRun);
        out.put("files", report.files);
        out.put("created", report.created);
        out.put("updated", report.updated);
        out.put("unchanged", report.unchanged);
        out.put("skipped_stale", report.skippedStale);
        out.put("rejected", report.rejected.stream().map(r -> Map.of("path", r.path(), "message", r.message() == null ? "" : r.message())).toList());
        out.put("archived", report.archived);
        out.put("skipped_local", report.skippedLocal.stream().map(s -> Map.of("path", s.relativePath(), "reason", s.reason())).toList());
        return out;
    }
}
