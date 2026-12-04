package ai.core.cli.speech;

import ai.core.api.server.speech.SpeechVoiceStatusView;
import ai.core.api.server.speech.SpeechVoiceView;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Uploads the consent recording and voice samples, then (by default) waits for the two
 * asynchronous provider stages: consent verification and voice training.
 *
 * @author stephen
 */
@Command(name = "create", description = "Create a cloned voice profile from a consent recording and voice samples%n"
        + "--consent must be the voice talent's own recording of the official statement ('speech voice consent-text'); "
        + "--sample must be the same person, in the same language, in a quiet room (5-90 seconds in total).%n"
        + "Exit codes: 0 ready, 1 failed, 2 usage (local checks), 6 timed out (the profile keeps creating).")
class SpeechVoiceCreateCommand extends HubCommandBase {
    static final long DEFAULT_TIMEOUT_SECONDS = 300;

    @Option(names = "--name", paramLabel = "name", description = "Display name (1-64 chars, unique among your active voices)")
    String name;

    @Option(names = "--consent", paramLabel = "file", description = "Consent recording (wav or mp3)")
    Path consent;

    @Option(names = "--sample", paramLabel = "file", description = "Voice sample (wav or mp3); repeat for up to 5 samples")
    List<Path> samples = new ArrayList<>();

    @Option(names = "--talent-name", paramLabel = "name", description = "Voice talent's name, exactly as spoken in the consent recording")
    String talentName;

    @Option(names = "--company", paramLabel = "name", description = "Company name, exactly as spoken in the consent recording")
    String company;

    @Option(names = "--locale", description = "Language of consent and samples (BCP-47), default: ${DEFAULT-VALUE}", defaultValue = "zh-CN")
    String locale;

    @Option(names = "--base-model", description = "Base neural voice model, default: ${DEFAULT-VALUE}", defaultValue = "MAI-Voice-2")
    String baseModel;

    @Option(names = "--description", description = "Optional note (max 256 chars)")
    String description;

    @Option(names = "--no-wait", description = "Return right after the upload instead of waiting for READY")
    boolean noWait;

    @Option(names = "--timeout-seconds", description = "Longest wait for READY, default: ${DEFAULT-VALUE}", defaultValue = "300")
    long timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;

    SpeechVoiceWaiter waiter = SpeechVoiceWaiter.system();

    @Override
    protected Integer execute() {
        requireText("--name", name);
        requireText("--talent-name", talentName);
        requireText("--company", company);
        if (timeoutSeconds <= 0) throw new HubCliError(HubExitCodes.USAGE, "--timeout-seconds must be positive");
        var files = SpeechVoiceUploadCheck.verify(consent, samples);
        var credentials = credentials();
        var client = new SpeechClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure());
        var created = client.createVoice(new SpeechClient.VoiceUpload(name.trim(), talentName.trim(), company.trim(),
                locale, baseModel, description, files.consent(), files.samples()));
        if (noWait || SpeechVoiceText.settled(created)) return report(created);
        metadata("voice profile created (id=" + created.id + ", status=" + created.status
                + "), waiting for Azure consent verification...");
        var last = new SpeechVoiceStatusView[]{created.status};
        var settled = waiter.await(created.id, () -> poll(client, created.id, last), SpeechVoiceText::settled, timeoutSeconds);
        return report(settled);
    }

    private SpeechVoiceView poll(SpeechClient client, String id, SpeechVoiceStatusView[] last) {
        var view = client.getVoice(id);
        if (view.status != last[0]) {
            last[0] = view.status;
            metadata("voice profile " + id + ": " + view.status);
        }
        return view;
    }

    private Integer report(SpeechVoiceView view) {
        if (json()) {
            HubRenderer.printJson(view);
        } else {
            ConsoleWriter.println(SpeechVoiceText.detail(view));
        }
        if (view.status == SpeechVoiceStatusView.FAILED) {
            if (!json()) ConsoleWriter.printError(SpeechVoiceText.failure(view));
            return HubExitCodes.TOOL_ERROR;
        }
        if (view.status == SpeechVoiceStatusView.READY) {
            metadata("voice profile ready: core-ai-cli speech synthesize \"<text>\" --voice-profile " + view.id);
        } else {
            metadata("still " + view.status + "; check with 'core-ai-cli speech voice show " + view.id + "'");
        }
        return HubExitCodes.SUCCESS;
    }

    private void requireText(String option, String value) {
        if (value == null || value.isBlank()) throw new HubCliError(HubExitCodes.USAGE, option + " is required");
    }
}
