package ai.core.cli.hub.knowledge;

import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubExitCodes;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.util.concurrent.Callable;

/**
 * {@code core-ai-cli knowledge} — work with core-ai-server knowledge spaces from a terminal or CI job.
 *
 * @author xander
 */
@Command(name = "knowledge", description = "Work with core-ai-server knowledge spaces",
        subcommands = KnowledgeSyncCommand.class)
public class KnowledgeCommand implements Callable<Integer> {
    @Option(names = {"-h", "--help"}, usageHelp = true, description = "Show help")
    boolean helpRequested;

    @Override
    public Integer call() {
        ConsoleWriter.println("Usage: core-ai-cli knowledge <sync> [options]");
        ConsoleWriter.println("  sync <space> <dir> [--prefix /docs/] [--source-url-base URL] [--prune] [--dry-run]");
        ConsoleWriter.println("        mirror local Markdown files into a space as read-only EXTERNAL documents");
        ConsoleWriter.println("Run 'core-ai-cli knowledge <subcommand> --help' for details.");
        return HubExitCodes.USAGE;
    }
}
