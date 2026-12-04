package ai.core.cli.speech;

import ai.core.api.server.speech.SpeechVoiceConsentTextView;
import ai.core.cli.ConsoleWriter;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.util.ArrayList;

/**
 * Prints the official consent statement the voice talent has to record, with the audio limits and
 * a ready-to-edit {@code voice create} example.
 *
 * @author stephen
 */
@Command(name = "consent-text", description = "Show the official consent statement to record and the audio requirements")
class SpeechVoiceConsentTextCommand extends HubCommandBase {
    private static final int DEFAULT_MIN_SECONDS = 5;
    private static final int DEFAULT_MAX_SECONDS = 90;
    private static final long DEFAULT_MAX_BYTES = SpeechVoiceUploadCheck.MAX_TOTAL_BYTES;

    @Option(names = "--locale", description = "Language of the recording (BCP-47), default: ${DEFAULT-VALUE}", defaultValue = "zh-CN")
    String locale;

    @Option(names = "--talent-name", paramLabel = "name", description = "Voice talent's name, filled into the statement")
    String talentName;

    @Option(names = "--company", paramLabel = "name", description = "Company name, filled into the statement")
    String company;

    @Override
    protected Integer execute() {
        var credentials = credentials();
        var view = new SpeechClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure())
                .consentText(locale, talentName, company);
        if (json()) {
            HubRenderer.printJson(view);
            return HubExitCodes.SUCCESS;
        }
        ConsoleWriter.println(render(view));
        return HubExitCodes.SUCCESS;
    }

    private String render(SpeechVoiceConsentTextView view) {
        var effectiveLocale = view.locale == null ? locale : view.locale;
        var lines = new ArrayList<String>();
        lines.add("Consent statement (" + effectiveLocale + "): the voice talent reads this aloud and records it");
        lines.add("  template: " + view.template);
        if (view.rendered != null && !view.rendered.equals(view.template)) lines.add("  rendered: " + view.rendered);
        if (talentName == null || company == null) lines.add("  (pass --talent-name and --company to fill the placeholders in)");
        lines.add("");
        lines.add("Audio requirements");
        lines.add("  length:   " + value(view.sampleDurationSecondsMin, DEFAULT_MIN_SECONDS) + "-"
                + value(view.sampleDurationSecondsMax, DEFAULT_MAX_SECONDS) + " seconds of voice samples in total");
        lines.add("  format:   16 kHz mono WAV or MP3 (consent and samples)");
        lines.add("  size:     consent + samples must total at most "
                + megabytes(view.maxTotalUploadBytes == null ? DEFAULT_MAX_BYTES : view.maxTotalUploadBytes) + " MB");
        lines.add("  language: consent and samples must be recorded in the same language"
                + (view.languageRequirement == null ? "" : " (" + view.languageRequirement + ")"));
        if (view.supportedBaseModels != null && !view.supportedBaseModels.isEmpty()) {
            lines.add("  models:   " + String.join(", ", view.supportedBaseModels)
                    + (view.defaultBaseModel == null ? "" : "  (default: " + view.defaultBaseModel + ")"));
        }
        lines.add("");
        lines.add("Next step");
        lines.add("  core-ai-cli speech voice create --name <display-name> --consent consent.wav --sample sample1.wav \\");
        lines.add("      --talent-name " + (talentName == null ? "<name>" : quote(talentName))
                + " --company " + (company == null ? "<company>" : quote(company)) + " --locale " + effectiveLocale);
        return String.join("\n", lines);
    }

    private String quote(String value) {
        return '"' + value + '"';
    }

    private int value(Integer value, int fallback) {
        return value == null ? fallback : value;
    }

    private String megabytes(long bytes) {
        return String.valueOf(bytes / 1024 / 1024);
    }
}
