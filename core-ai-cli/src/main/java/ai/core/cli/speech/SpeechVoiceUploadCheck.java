package ai.core.cli.speech;

import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubExitCodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Local checks run before any byte is uploaded: sample count, files exist, only wav/mp3, and the
 * 9 MB total that keeps the multipart body under the server's 10 MB entity limit. A failure is a
 * usage error (exit 2) and no request is sent.
 *
 * @author stephen
 */
final class SpeechVoiceUploadCheck {
    static final int MIN_SAMPLES = 1;
    static final int MAX_SAMPLES = 5;
    static final long MAX_TOTAL_BYTES = 9L * 1024 * 1024;
    private static final Set<String> EXTENSIONS = Set.of("wav", "mp3");
    private static final String FFMPEG_WAV = "ffmpeg -i input.wav -ac 1 -ar 16000 -c:a pcm_s16le sample_16k.wav";
    private static final String FFMPEG_MP3 = "ffmpeg -i input.wav -ac 1 -ar 16000 -b:a 64k sample.mp3";

    static Checked verify(Path consent, List<Path> samples) {
        if (consent == null) throw usage("--consent is required: record the statement from 'core-ai-cli speech voice consent-text'");
        if (samples == null || samples.size() < MIN_SAMPLES) {
            throw usage("at least one --sample is required (1-" + MAX_SAMPLES + ")");
        }
        if (samples.size() > MAX_SAMPLES) {
            throw usage("too many --sample files: " + samples.size() + " (max " + MAX_SAMPLES + ")");
        }
        var normalizedConsent = file("--consent", consent);
        var normalizedSamples = new ArrayList<Path>();
        for (var sample : samples) {
            normalizedSamples.add(file("--sample", sample));
        }
        long total = size(normalizedConsent);
        for (var sample : normalizedSamples) {
            total += size(sample);
        }
        if (total > MAX_TOTAL_BYTES) {
            throw usage(String.format(Locale.ROOT, "consent + samples total %.1f MB, over the 9 MB upload limit. Re-encode as 16 kHz mono:%n"
                    + "  WAV: %s%n  MP3: %s", total / 1024.0 / 1024.0, FFMPEG_WAV, FFMPEG_MP3));
        }
        return new Checked(normalizedConsent, normalizedSamples, total);
    }

    private static Path file(String option, Path path) {
        var normalized = path.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized)) throw usage(option + " file not found: " + normalized);
        var name = String.valueOf(normalized.getFileName()).toLowerCase(Locale.ROOT);
        var dot = name.lastIndexOf('.');
        var extension = dot >= 0 ? name.substring(dot + 1) : "";
        if (!EXTENSIONS.contains(extension)) {
            throw usage(option + " must be a wav or mp3 file, got: " + normalized + ". Convert it with: " + FFMPEG_WAV);
        }
        return normalized;
    }

    private static long size(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            throw new HubCliError(HubExitCodes.USAGE, "cannot read audio file: " + path, e);
        }
    }

    private static HubCliError usage(String message) {
        return new HubCliError(HubExitCodes.USAGE, message);
    }

    private SpeechVoiceUploadCheck() {
    }

    record Checked(Path consent, List<Path> samples, long totalBytes) {
    }
}
