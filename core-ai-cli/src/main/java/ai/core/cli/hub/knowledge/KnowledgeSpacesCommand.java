package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.api.server.knowledge.ListKnowledgeBasesResponse;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;

import java.util.List;

/**
 * {@code core-ai-cli knowledge spaces}: lists knowledge spaces readable by the caller with {@code allow_cli_access} enabled,
 * including each space's pinned (required reading) document paths.
 *
 * @author xander
 */
@Command(name = "spaces", description = "List accessible knowledge spaces and their pinned required-reading paths")
class KnowledgeSpacesCommand extends HubCommandBase {
    static String render(List<KnowledgeBaseView> bases) {
        if (bases == null || bases.isEmpty()) {
            return "  (no CLI-accessible knowledge spaces)\n";
        }
        var out = new StringBuilder(512);
        for (var base : bases) {
            out.append("- ").append(base.name).append(" (id: ").append(base.id)
                .append(", ").append(base.visibility);
            if (base.myRole != null) out.append(", role: ").append(base.myRole);
            out.append(')');
            if (base.description != null && !base.description.isBlank()) {
                out.append(" — ").append(base.description.strip());
            }
            out.append('\n');
            if (base.pinnedPaths != null && !base.pinnedPaths.isEmpty()) {
                out.append("    pinned: ").append(String.join(", ", base.pinnedPaths)).append('\n');
            }
        }
        return out.toString();
    }

    @Override
    protected Integer execute() {
        var credentials = credentials();
        var client = new KnowledgeHubClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure());
        var bases = client.bases();
        if (json()) {
            var response = new ListKnowledgeBasesResponse();
            response.bases = bases;
            HubRenderer.printJson(response);
            return HubExitCodes.SUCCESS;
        }
        if (!quiet()) ConsoleWriter.print(render(bases));
        return HubExitCodes.SUCCESS;
    }
}
