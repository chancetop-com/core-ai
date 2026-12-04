package ai.core.cli.speech;

import ai.core.cli.ConsoleWriter;
import picocli.CommandLine.Command;

import java.util.concurrent.Callable;

/**
 * Command group for cloned voice profiles: record the consent statement, upload it with voice
 * samples, then list, inspect or delete the resulting profiles.
 *
 * @author stephen
 */
@Command(name = "voice", description = "Create and manage cloned voice profiles (Azure Personal Voice)",
        subcommands = {SpeechVoiceConsentTextCommand.class, SpeechVoiceCreateCommand.class, SpeechVoiceListCommand.class, SpeechVoiceShowCommand.class, SpeechVoiceDeleteCommand.class})
class SpeechVoiceCommand implements Callable<Integer> {
    @Override
    public Integer call() {
        ConsoleWriter.println("Run 'core-ai-cli speech voice <subcommand> --help' for details.");
        return 0;
    }
}
