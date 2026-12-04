package ai.core.cli.speech;

import ai.core.api.server.speech.SpeechVoiceStatusView;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/**
 * Shows one voice profile; the server refreshes a profile that is still being created.
 *
 * @author stephen
 */
@Command(name = "show", description = "Show one cloned voice profile")
class SpeechVoiceShowCommand extends HubCommandBase {
    @Parameters(index = "0", paramLabel = "voice-profile-id", description = "Voice profile id (vp_...)")
    String id;

    @Override
    protected Integer execute() {
        if (id == null || id.isBlank()) throw new HubCliError(HubExitCodes.USAGE, "voice-profile-id is required");
        var credentials = credentials();
        var view = new SpeechClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure()).getVoice(id.trim());
        if (json()) {
            HubRenderer.printJson(view);
            return HubExitCodes.SUCCESS;
        }
        ConsoleWriter.println(SpeechVoiceText.detail(view));
        if (view.status == SpeechVoiceStatusView.CREATING_CONSENT || view.status == SpeechVoiceStatusView.CREATING_VOICE) {
            metadata("still " + view.status + ", run this command again in a few seconds");
        }
        return HubExitCodes.SUCCESS;
    }
}
