package ai.core.cli.hub.knowledge;

import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubExitCodes;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.util.concurrent.Callable;

/**
 * {@code core-ai-cli knowledge} — work with core-ai-server knowledge spaces from a terminal, coding agent or CI job.
 *
 * @author xander
 */
@Command(name = "knowledge", description = "Work with core-ai-server knowledge spaces",
        subcommands = {
            KnowledgeSpacesCommand.class,
            KnowledgeLsCommand.class,
            KnowledgeGrepCommand.class,
            KnowledgeReadCommand.class,
            KnowledgeProposeCommand.class,
            KnowledgeSyncCommand.class
        })
public class KnowledgeCommand implements Callable<Integer> {
    @Option(names = {"-h", "--help"}, usageHelp = true, description = "Show help")
    boolean helpRequested;

    @Override
    public Integer call() {
        ConsoleWriter.println("Usage: core-ai-cli knowledge <spaces|ls|grep|read|propose|sync> [options]");
        ConsoleWriter.println("  spaces [--json]");
        ConsoleWriter.println("        list accessible knowledge spaces and their pinned required-reading paths");
        ConsoleWriter.println("  ls <space> [--prefix /dir/] [--all] [--json]");
        ConsoleWriter.println("        show the document index (path, title and summary) of a space");
        ConsoleWriter.println("  grep <space> \"<keywords>\" [--prefix /dir/] [--exclude-doc ID] [--limit N] [--json]");
        ConsoleWriter.println("        search a space by keywords (strict AND first, partial fallback if needed)");
        ConsoleWriter.println("  read <space> <docId|path> [--version N] [--start-line 1] [--max-lines 200] [--json]");
        ConsoleWriter.println("        read a document with line numbers, citation and resolved internal links");
        ConsoleWriter.println("  propose <space> --mode <create|append|replace_section> ... --reason \"...\" [--json]");
        ConsoleWriter.println("        submit a change proposal for a NATIVE document (approved by an editor)");
        ConsoleWriter.println("  sync <space> <dir> [--prefix /docs/] [--source-url-base URL] [--prune] [--dry-run]");
        ConsoleWriter.println("        mirror local Markdown files into a space as read-only EXTERNAL documents");
        ConsoleWriter.println("Run 'core-ai-cli knowledge <subcommand> --help' for details.");
        return HubExitCodes.USAGE;
    }
}
