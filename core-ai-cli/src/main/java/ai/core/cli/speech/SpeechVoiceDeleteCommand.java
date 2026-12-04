package ai.core.cli.speech;

import ai.core.api.server.speech.SpeechVoiceDeleteView;
import ai.core.api.server.speech.SpeechVoiceStatusView;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.http.RemoteApiException;
import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * Deletes a voice profile and its provider resources. Never prompts: without {@code --yes} it
 * refuses with exit code 2, so scripts and agents cannot hang on stdin.
 *
 * @author stephen
 */
@Command(name = "delete", description = "Delete a cloned voice profile (requires --yes)%n"
        + "Exit codes: 0 deleted (or still DELETING with --no-wait), 2 missing --yes, 5 not found, 6 timed out.")
class SpeechVoiceDeleteCommand extends HubCommandBase {
    @Parameters(index = "0", paramLabel = "voice-profile-id", description = "Voice profile id (vp_...)")
    String id;

    @Option(names = "--yes", description = "Confirm the deletion; there is no interactive prompt")
    boolean yes;

    @Option(names = "--no-wait", description = "Return DELETING immediately instead of waiting until the profile is gone")
    boolean noWait;

    @Option(names = "--timeout-seconds", description = "Longest wait for the deletion, default: ${DEFAULT-VALUE}", defaultValue = "300")
    long timeoutSeconds = SpeechVoiceCreateCommand.DEFAULT_TIMEOUT_SECONDS;

    SpeechVoiceWaiter waiter = SpeechVoiceWaiter.system();

    @Override
    protected Integer execute() {
        if (id == null || id.isBlank()) throw new HubCliError(HubExitCodes.USAGE, "voice-profile-id is required");
        if (!yes) {
            throw new HubCliError(HubExitCodes.USAGE, "refusing to delete voice profile " + id
                    + " without confirmation: re-run with --yes (the voice cannot be recovered)");
        }
        if (timeoutSeconds <= 0) throw new HubCliError(HubExitCodes.USAGE, "--timeout-seconds must be positive");
        var credentials = credentials();
        var client = new SpeechClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure());
        var deleted = client.deleteVoice(id.trim());
        if (deleted.status == SpeechVoiceStatusView.DELETED || noWait) {
            report(deleted);
            return HubExitCodes.SUCCESS;
        }
        metadata("voice profile " + deleted.id + " is DELETING, waiting for cleanup...");
        var status = waiter.await(deleted.id, () -> statusOf(client, deleted.id), s -> s == SpeechVoiceStatusView.DELETED, timeoutSeconds);
        var result = new SpeechVoiceDeleteView();
        result.id = deleted.id;
        result.status = status;
        report(result);
        return HubExitCodes.SUCCESS;
    }

    private SpeechVoiceStatusView statusOf(SpeechClient client, String voiceId) {
        try {
            return client.getVoice(voiceId).status;
        } catch (RemoteApiException e) {
            if (e.statusCode == 404) return SpeechVoiceStatusView.DELETED;
            throw e;
        }
    }

    private void report(SpeechVoiceDeleteView view) {
        if (json()) {
            HubRenderer.printJson(view);
        } else {
            ConsoleWriter.println(view.id + "  " + view.status);
        }
    }
}
