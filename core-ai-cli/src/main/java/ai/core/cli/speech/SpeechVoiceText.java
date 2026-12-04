package ai.core.cli.speech;

import ai.core.api.server.speech.SpeechVoiceStatusView;
import ai.core.api.server.speech.SpeechVoiceView;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Plain-text rendering of voice profiles for the human (non-JSON) output mode.
 *
 * @author stephen
 */
final class SpeechVoiceText {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);
    private static final int MIN_NAME_WIDTH = 4;

    static boolean settled(SpeechVoiceView view) {
        return view.status == SpeechVoiceStatusView.READY || view.status == SpeechVoiceStatusView.FAILED
                || view.status == SpeechVoiceStatusView.DELETED;
    }

    static String detail(SpeechVoiceView view) {
        var lines = new ArrayList<String>();
        lines.add(line("id", view.id));
        lines.add(line("name", view.displayName));
        lines.add(line("status", view.status == null ? null : view.status.name()));
        lines.add(line("base model", view.baseModel));
        lines.add(line("locale", view.locale));
        lines.add(line("talent", view.voiceTalentName));
        lines.add(line("company", view.companyName));
        lines.add(line("samples", view.sampleCount == null ? null : view.sampleCount.toString()));
        lines.add(line("description", view.description));
        lines.add(line("created", time(view)));
        if (view.consentFailureCode != null) lines.add(line("consent failure", view.consentFailureCode));
        if (view.failureCode != null || view.failureMessage != null) {
            lines.add(line("failure", join(view.failureCode, view.failureMessage)));
        }
        return String.join("\n", lines);
    }

    static String failure(SpeechVoiceView view) {
        var lines = new ArrayList<String>();
        lines.add("voice profile " + view.id + " failed");
        if (view.consentFailureCode != null) lines.add("  consent failure code: " + view.consentFailureCode);
        if (view.failureCode != null) lines.add("  failure code: " + view.failureCode);
        if (view.failureMessage != null) lines.add("  " + view.failureMessage);
        return String.join("\n", lines);
    }

    static String table(List<SpeechVoiceView> voices) {
        int idWidth = "ID".length();
        int nameWidth = MIN_NAME_WIDTH;
        for (var voice : voices) {
            idWidth = Math.max(idWidth, text(voice.id).length());
            nameWidth = Math.max(nameWidth, text(voice.displayName).length());
        }
        var format = "%-" + (idWidth + 2) + "s%-" + (nameWidth + 2) + "s%-17s%-26s%-8s%s";
        var rows = new ArrayList<String>();
        rows.add(String.format(Locale.ROOT, format, "ID", "NAME", "STATUS", "BASE MODEL", "LOCALE", "CREATED"));
        for (var voice : voices) {
            rows.add(String.format(Locale.ROOT, format, text(voice.id), text(voice.displayName),
                    voice.status == null ? "-" : voice.status.name(), text(voice.baseModel), text(voice.locale), time(voice)));
        }
        return String.join("\n", rows);
    }

    private static String line(String label, String value) {
        return String.format(Locale.ROOT, "%-16s%s", label + ":", text(value));
    }

    private static String join(String code, String message) {
        if (code == null) return message;
        return message == null ? code : code + ": " + message;
    }

    private static String time(SpeechVoiceView view) {
        return view.createdAt == null ? "-" : TIME.format(view.createdAt);
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    private SpeechVoiceText() {
    }
}
