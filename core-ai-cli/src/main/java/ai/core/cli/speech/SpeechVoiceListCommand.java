package ai.core.cli.speech;

import ai.core.api.server.speech.SpeechVoiceStatusView;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.util.Arrays;
import java.util.Locale;

/**
 * Lists voice profiles; the list reads stored state only, so a profile still creating is
 * refreshed by {@code voice show}.
 *
 * @author stephen
 */
@Command(name = "list", description = "List cloned voice profiles")
class SpeechVoiceListCommand extends HubCommandBase {
    @Option(names = "--status", paramLabel = "status", description = "Only profiles in this status: CREATING_CONSENT, CREATING_VOICE, READY, FAILED")
    String status;

    @Option(names = "--all", description = "Admins only: list the voices of every user")
    boolean all;

    @Override
    protected Integer execute() {
        var effectiveStatus = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (effectiveStatus != null && Arrays.stream(SpeechVoiceStatusView.values()).noneMatch(value -> value.name().equals(effectiveStatus))) {
            throw new HubCliError(HubExitCodes.USAGE, "unsupported --status: " + status + " (use CREATING_CONSENT, CREATING_VOICE, READY or FAILED)");
        }
        var credentials = credentials();
        var response = new SpeechClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure())
                .listVoices(effectiveStatus, all);
        if (json()) {
            HubRenderer.printJson(response);
            return HubExitCodes.SUCCESS;
        }
        if (Boolean.FALSE.equals(response.azureConfigured)) metadata("Azure Speech is not configured on this server");
        if (response.voices == null || response.voices.isEmpty()) {
            ConsoleWriter.println("no voice profiles");
        } else {
            ConsoleWriter.println(SpeechVoiceText.table(response.voices));
        }
        return HubExitCodes.SUCCESS;
    }
}
