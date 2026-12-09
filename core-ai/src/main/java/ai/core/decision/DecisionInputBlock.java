package ai.core.decision;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Typed content block for multimodal decision {@code input}. Represents text, image, audio, video,
 * or PDF document inputs with structural and parameter invariant checks.
 *
 * @author stephen
 */
public sealed interface DecisionInputBlock permits
        DecisionInputBlock.Text,
        DecisionInputBlock.Image,
        DecisionInputBlock.Audio,
        DecisionInputBlock.Video,
        DecisionInputBlock.Document {

    Set<String> IMAGE_MIME_TYPES = Set.of(
            "image/png", "image/jpeg", "image/webp", "image/heic",
            "image/heif", "image/gif", "image/bmp", "image/tiff"
    );

    Set<String> AUDIO_MIME_TYPES = Set.of(
            "audio/wav", "audio/mp3", "audio/mpeg", "audio/aiff", "audio/aac",
            "audio/ogg", "audio/flac", "audio/m4a", "audio/opus", "audio/webm",
            "audio/l16", "audio/alaw", "audio/mulaw"
    );

    Set<String> VIDEO_MIME_TYPES = Set.of(
            "video/mp4", "video/mpeg", "video/mov", "video/quicktime",
            "video/avi", "video/webm", "video/wmv", "video/x-flv", "video/3gpp"
    );

    Set<String> DOCUMENT_MIME_TYPES = Set.of("application/pdf");

    List<String> IMAGE_RESOLUTIONS = List.of("low", "medium", "high", "ultra_high");
    List<String> VIDEO_RESOLUTIONS = List.of("low", "medium", "high");

    Pattern OFFSET_PATTERN = Pattern.compile("^\\d+(\\.\\d+)?s$");
    double MAX_FPS = 24.0;
    double MAX_CLIP_DURATION_SECONDS = 600.0;

    String type();

    default boolean isMedia() {
        return !(this instanceof Text);
    }

    default String uri() {
        return null;
    }

    default String data() {
        return null;
    }

    default String mimeType() {
        return null;
    }

    static String normalizeMimeType(String mimeType) {
        if (mimeType == null) return null;
        var trimmed = mimeType.trim();
        var semicolon = trimmed.indexOf(';');
        if (semicolon >= 0) trimmed = trimmed.substring(0, semicolon).trim();
        return trimmed.toLowerCase(Locale.ROOT);
    }

    static String normalizeOptional(String value) {
        if (value == null) return null;
        var trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String validateResolution(String blockType, String resolution) {
        var normalized = normalizeOptional(resolution);
        if (normalized == null) return null;
        var lower = normalized.toLowerCase(Locale.ROOT);
        var supported = switch (blockType) {
            case "image" -> IMAGE_RESOLUTIONS;
            case "video" -> VIDEO_RESOLUTIONS;
            default -> throw new IllegalArgumentException("resolution is not supported for " + blockType + " block");
        };
        if (!supported.contains(lower)) {
            throw new IllegalArgumentException("unsupported resolution '" + normalized + "' for " + blockType
                    + " block; supported levels: " + String.join(", ", supported));
        }
        return lower;
    }

    static String validateMimeType(String blockType, String mimeType, Set<String> allowed) {
        var normalized = normalizeMimeType(mimeType);
        if (normalized == null || normalized.isEmpty() || !allowed.contains(normalized)) {
            throw new IllegalArgumentException("unsupported mime_type '" + mimeType + "' for " + blockType + " block");
        }
        return normalized;
    }

    static void validateMediaSource(String uri, String data) {
        boolean hasUri = uri != null;
        boolean hasData = data != null;
        if (hasUri == hasData) {
            throw new IllegalArgumentException("media block must specify exactly one of uri or data");
        }
    }

    record Text(String text) implements DecisionInputBlock {
        public Text {
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("decision text block must not be blank");
            }
        }

        @Override
        public String type() {
            return "text";
        }
    }

    record Image(String uri, String data, String mimeType, String resolution) implements DecisionInputBlock {
        public Image {
            uri = normalizeOptional(uri);
            data = normalizeOptional(data);
            validateMediaSource(uri, data);
            mimeType = validateMimeType("image", mimeType, IMAGE_MIME_TYPES);
            resolution = validateResolution("image", resolution);
        }

        @Override
        public String type() {
            return "image";
        }
    }

    record Audio(String uri, String data, String mimeType, MediaProcessing processing) implements DecisionInputBlock {
        public Audio {
            uri = normalizeOptional(uri);
            data = normalizeOptional(data);
            validateMediaSource(uri, data);
            mimeType = validateMimeType("audio", mimeType, AUDIO_MIME_TYPES);
        }

        @Override
        public String type() {
            return "audio";
        }
    }

    record Video(String uri, String data, String mimeType, String resolution,
                 MediaProcessing processing) implements DecisionInputBlock {
        public Video {
            uri = normalizeOptional(uri);
            data = normalizeOptional(data);
            validateMediaSource(uri, data);
            mimeType = validateMimeType("video", mimeType, VIDEO_MIME_TYPES);
            resolution = validateResolution("video", resolution);
        }

        @Override
        public String type() {
            return "video";
        }
    }

    record Document(String uri, String data, String mimeType,
                    DocumentProcessing processing) implements DecisionInputBlock {
        public Document {
            uri = normalizeOptional(uri);
            data = normalizeOptional(data);
            validateMediaSource(uri, data);
            mimeType = validateMimeType("document", mimeType, DOCUMENT_MIME_TYPES);
        }

        @Override
        public String type() {
            return "document";
        }
    }

    record MediaProcessing(String type, String startOffset, String endOffset, Double fps, List<String> contentLayers) {
        public MediaProcessing {
            type = normalizeOptional(type);
            if (type == null) {
                type = "static";
            } else if (!"static".equals(type)) {
                throw new IllegalArgumentException("processing type must be 'static'");
            }
            startOffset = normalizeOffset("start_offset", startOffset);
            endOffset = normalizeOffset("end_offset", endOffset);
            validateOffsets(startOffset, endOffset);
            if (fps != null && (!Double.isFinite(fps) || fps <= 0.0 || fps > MAX_FPS)) {
                throw new IllegalArgumentException("fps must be in (0, 24]");
            }
            contentLayers = copyNonBlankList("content_layers", contentLayers);
        }

        private static String normalizeOffset(String field, String value) {
            if (value == null) return null;
            var trimmed = value.trim();
            if (!OFFSET_PATTERN.matcher(trimmed).matches()) {
                throw new IllegalArgumentException(field + " must match ^\\d+(\\.\\d+)?s$: " + value);
            }
            return trimmed;
        }

        private static void validateOffsets(String startOffset, String endOffset) {
            if (endOffset != null) {
                double start = startOffset != null ? parseSeconds(startOffset) : 0.0;
                double end = parseSeconds(endOffset);
                if (end <= start) {
                    throw new IllegalArgumentException("end_offset must be greater than start_offset");
                }
                if (end - start > MAX_CLIP_DURATION_SECONDS) {
                    throw new IllegalArgumentException("clip duration exceeds max " + (int) MAX_CLIP_DURATION_SECONDS + "s");
                }
            }
        }

        private static double parseSeconds(String offset) {
            return Double.parseDouble(offset.substring(0, offset.length() - 1));
        }

        private static List<String> copyNonBlankList(String field, List<String> items) {
            if (items == null || items.isEmpty()) return List.of();
            for (var item : items) {
                if (item == null || item.isBlank()) {
                    throw new IllegalArgumentException(field + " entries must not be blank");
                }
            }
            return List.copyOf(items);
        }
    }

    record DocumentProcessing(List<String> pageOptions, List<String> contentLayers) {
        public DocumentProcessing {
            pageOptions = copyNonBlankList("page_options", pageOptions);
            contentLayers = copyNonBlankList("content_layers", contentLayers);
        }

        public DocumentProcessing(List<String> pageOptions) {
            this(pageOptions, List.of());
        }

        private static List<String> copyNonBlankList(String field, List<String> items) {
            if (items == null || items.isEmpty()) return List.of();
            for (var item : items) {
                if (item == null || item.isBlank()) {
                    throw new IllegalArgumentException(field + " entries must not be blank");
                }
            }
            return List.copyOf(items);
        }
    }
}
