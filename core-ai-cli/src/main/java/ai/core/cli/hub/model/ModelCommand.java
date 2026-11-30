package ai.core.cli.hub.model;

import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubExitCodes;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.util.concurrent.Callable;

/**
 * {@code core-ai-cli model} — list the hub's chat models and call one directly with client-defined
 * messages, without registering an agent or LLM_CALL definition on core-ai-server.
 *
 * @author stephen
 */
@Command(name = "model", description = "List hub chat models and call one with client-defined messages",
        subcommands = {ModelListCommand.class, ModelCallCommand.class})
public class ModelCommand implements Callable<Integer> {
    @Option(names = {"-h", "--help"}, usageHelp = true, description = "Show help")
    boolean helpRequested;

    @Override
    public Integer call() {
        ConsoleWriter.println("Usage: core-ai-cli model <list|call> [options]");
        ConsoleWriter.println("Run 'core-ai-cli model <subcommand> --help' for details.");
        return HubExitCodes.USAGE;
    }
}
