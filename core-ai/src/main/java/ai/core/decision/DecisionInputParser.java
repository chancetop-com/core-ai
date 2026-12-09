package ai.core.decision;

import ai.core.utils.JsonUtil;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses, validates, serializes, and sanitizes multimodal decision {@code input} blocks.
 * Shared across core-ai providers, {@code DecideTool}, and the gateway controller.
 *
 * @author stephen
 */
public final class DecisionInputParser {
    public static final int MAX_TOTAL_BLOCKS = 16;
    public static final int MAX_VIDEO_BLOCKS = 4;
    public static final int MAX_IMAGE_BLOCKS = 10;
    public static final int MAX_AUDIO_BLOCKS = 4;
    public static final int MAX_DOCUMENT_BLOCKS = 4;
    public static final int MAX_AUDIT_FULL_PATH_CHARS = 120;

    private static final Pattern EXTENSION_PATTERN = Pattern.compile("(\\.[a-zA-Z0-9]{1,8})$");
    private static final Pattern SENSITIVE_QUERY_PARAM = Pattern.compile(
            "([?&](?:sig|signature|x-amz-signature|x-goog-signature|token|key)=)[^&\\s\"'<>\\]]+",
            Pattern.CASE_INSENSITIVE
    );

    public static List<DecisionInputBlock> parseJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            throw new InvalidInputException("BAD_REQUEST", "decision input must not be blank");
        }
        var trimmed = rawJson.trim();
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            Object parsed;
            try {
                parsed = JsonUtil.fromJson(Object.class, trimmed);
            } catch (RuntimeException e) {
                throw new InvalidInputException("BAD_REQUEST", "decision input must be valid JSON: " + e.getMessage(), e);
            }
            return parseObject(parsed);
        }
        return parseObject(rawJson);
    }

    public static List<DecisionInputBlock> parseObject(Object rawInput) {
        if (rawInput == null) throw new InvalidInputException("BAD_REQUEST", "decision input is required");
        if (rawInput instanceof String text) {
            if (text.isBlank()) throw new InvalidInputException("BAD_REQUEST", "decision text input must not be blank");
            return List.of(new DecisionInputBlock.Text(text));
        }
        if (rawInput instanceof Map<?, ?> blockMap) return List.of(parseBlock(blockMap));
        if (rawInput instanceof List<?> list) {
            if (list.isEmpty()) {
                throw new InvalidInputException("BAD_REQUEST", "decision input must contain at least one content block");
            }
            var blocks = new ArrayList<DecisionInputBlock>(list.size());
            for (var item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    throw new InvalidInputException("BAD_REQUEST", "each decision input block must be a JSON object");
                }
                blocks.add(parseBlock(map));
            }
            return List.copyOf(blocks);
        }
        throw new InvalidInputException("BAD_REQUEST", "decision input must be a string, content block object, or array of content blocks");
    }

    public static void validateNoInlineData(List<DecisionInputBlock> blocks) {
        if (blocks == null) return;
        for (var block : blocks) {
            if (block.data() != null) {
                throw new InvalidInputException("INLINE_DATA_NOT_SUPPORTED",
                        "inline base64 data is not supported; provide a public/signed HTTPS URI or Gemini Files API URI");
            }
        }
    }

    public static void validateBlockLimits(List<DecisionInputBlock> blocks, int maxTextLength) {
        if (blocks == null || blocks.isEmpty()) return;
        if (blocks.size() > MAX_TOTAL_BLOCKS) {
            throw new InvalidInputException("INPUT_LIMIT_EXCEEDED",
                    "decision input exceeds max block count (max " + MAX_TOTAL_BLOCKS + " blocks)");
        }
        int videos = 0;
        int images = 0;
        int audios = 0;
        int documents = 0;
        int textChars = 0;
        for (var block : blocks) {
            if (block instanceof DecisionInputBlock.Text text) textChars += text.text().length();
            else if (block instanceof DecisionInputBlock.Video) videos++;
            else if (block instanceof DecisionInputBlock.Image) images++;
            else if (block instanceof DecisionInputBlock.Audio) audios++;
            else if (block instanceof DecisionInputBlock.Document) documents++;
        }
        checkLimit(videos, MAX_VIDEO_BLOCKS, "video block count");
        checkLimit(images, MAX_IMAGE_BLOCKS, "image block count");
        checkLimit(audios, MAX_AUDIO_BLOCKS, "audio block count");
        checkLimit(documents, MAX_DOCUMENT_BLOCKS, "document block count");
        checkLimit(textChars, maxTextLength, "text length");
    }

    public static URI validateUriSchemeAndSource(String rawUri) {
        if (rawUri == null || rawUri.isBlank()) throw new InvalidInputException("INVALID_MEDIA_URI", "media uri is required");
        var trimmed = rawUri.trim();
        if (trimmed.regionMatches(true, 0, "gs://", 0, 5)) {
            throw new InvalidInputException("UNSUPPORTED_MEDIA_URI",
                    "Google Decisions API does not support gs:// or YouTube URLs; use a public/signed HTTPS URL or Gemini Files API URI");
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new InvalidInputException("INVALID_MEDIA_URI", "invalid media uri", e);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) throw new InvalidInputException("INVALID_MEDIA_URI", "media uri must use https");
        var host = uri.getHost();
        if (host == null || host.isBlank()) throw new InvalidInputException("INVALID_MEDIA_URI", "media uri must contain a valid host");
        if (uri.getRawUserInfo() != null) throw new InvalidInputException("FORBIDDEN_MEDIA_URI", "media uri must not contain credentials");
        var lowerHost = host.toLowerCase(Locale.ROOT);
        if ("youtube.com".equals(lowerHost) || lowerHost.endsWith(".youtube.com")
                || "youtu.be".equals(lowerHost) || lowerHost.endsWith(".youtu.be")) {
            throw new InvalidInputException("UNSUPPORTED_MEDIA_URI",
                    "Google Decisions API does not support gs:// or YouTube URLs; use a public/signed HTTPS URL or Gemini Files API URI");
        }
        return uri;
    }

    public static List<Map<String, Object>> toWireMaps(List<DecisionInputBlock> blocks) {
        var result = new ArrayList<Map<String, Object>>(blocks.size());
        for (var block : blocks) result.add(toWireMap(block));
        return result;
    }

    public static Map<String, Object> toWireMap(DecisionInputBlock block) {
        var map = new LinkedHashMap<String, Object>();
        map.put("type", block.type());
        if (block instanceof DecisionInputBlock.Text text) {
            map.put("text", text.text());
        } else if (block instanceof DecisionInputBlock.Image image) {
            putMediaSource(map, image.uri(), image.data(), image.mimeType());
            if (image.resolution() != null) map.put("resolution", image.resolution());
        } else if (block instanceof DecisionInputBlock.Audio audio) {
            putMediaSource(map, audio.uri(), audio.data(), audio.mimeType());
            putMediaProcessing(map, audio.processing());
        } else if (block instanceof DecisionInputBlock.Video video) {
            putMediaSource(map, video.uri(), video.data(), video.mimeType());
            if (video.resolution() != null) map.put("resolution", video.resolution());
            putMediaProcessing(map, video.processing());
        } else if (block instanceof DecisionInputBlock.Document document) {
            putMediaSource(map, document.uri(), document.data(), document.mimeType());
            putDocumentProcessing(map, document.processing());
        }
        return map;
    }

    public static Map<String, Integer> parseInputTokensByModality(Object rawValue) {
        if (rawValue == null) return Map.of();
        var result = new LinkedHashMap<String, Integer>();
        if (rawValue instanceof List<?> list) {
            for (var item : list) {
                if (!(item instanceof Map<?, ?> map)) continue;
                var modality = stringValue(map.get("modality"));
                var tokens = map.get("tokens");
                if (modality != null && !modality.isBlank() && tokens instanceof Number number) {
                    result.put(modality.trim().toLowerCase(Locale.ROOT), number.intValue());
                }
            }
        } else if (rawValue instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (entry.getKey() == null || !(entry.getValue() instanceof Number number)) continue;
                var modality = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
                if (!modality.isEmpty()) result.put(modality, number.intValue());
            }
        }
        return result;
    }

    public static String redactUriForTrace(String rawUri) {
        if (rawUri == null || rawUri.isBlank()) return rawUri;
        try {
            var uri = URI.create(rawUri.trim());
            if (uri.getScheme() == null || uri.getHost() == null) return stripQueryFallback(rawUri);
            var base = new StringBuilder().append(uri.getScheme()).append("://").append(uri.getHost());
            if (uri.getPort() != -1) base.append(':').append(uri.getPort());
            if (uri.getRawPath() != null) base.append(uri.getRawPath());
            if (uri.getRawQuery() != null || uri.getRawFragment() != null) base.append("?<redacted>");
            return base.toString();
        } catch (IllegalArgumentException e) {
            return stripQueryFallback(rawUri);
        }
    }

    public static String summarizeMediaUriForAudit(String rawUri, boolean includeFullPath) {
        if (rawUri == null || rawUri.isBlank()) return "<empty-uri>";
        try {
            var uri = URI.create(rawUri.trim());
            if (uri.getScheme() == null || uri.getHost() == null) return "<invalid-uri>";
            var origin = new StringBuilder()
                    .append(uri.getScheme().toLowerCase(Locale.ROOT))
                    .append("://")
                    .append(uri.getHost().toLowerCase(Locale.ROOT));
            if (uri.getPort() != -1) origin.append(':').append(uri.getPort());
            var rawPath = uri.getRawPath() == null ? "" : uri.getRawPath();
            if (includeFullPath) {
                var full = origin + rawPath;
                return full.length() <= MAX_AUDIT_FULL_PATH_CHARS ? full : full.substring(0, MAX_AUDIT_FULL_PATH_CHARS);
            }
            return origin + "/#" + shortSha256(rawPath) + extractExtension(rawPath);
        } catch (IllegalArgumentException e) {
            return "<invalid-uri>";
        }
    }

    public static String sanitizeErrorMessage(String message) {
        if (message == null || message.isEmpty()) return message;
        return SENSITIVE_QUERY_PARAM.matcher(message).replaceAll("$1<redacted>");
    }

    private static void checkLimit(int count, int limit, String label) {
        if (count > limit) {
            throw new InvalidInputException("INPUT_LIMIT_EXCEEDED", "decision input exceeds max " + label + " (max " + limit + ")");
        }
    }

    private static DecisionInputBlock parseBlock(Map<?, ?> map) {
        var rawType = stringValue(map.get("type"));
        if (rawType == null || rawType.isBlank()) {
            throw new InvalidInputException("UNSUPPORTED_CONTENT_TYPE", "decision input block type is required");
        }
        return switch (rawType.trim().toLowerCase(Locale.ROOT)) {
            case "text" -> parseTextBlock(map);
            case "image" -> parseMediaBlock("image", map, DecisionInputBlock.IMAGE_MIME_TYPES);
            case "audio" -> parseMediaBlock("audio", map, DecisionInputBlock.AUDIO_MIME_TYPES);
            case "video" -> parseMediaBlock("video", map, DecisionInputBlock.VIDEO_MIME_TYPES);
            case "document" -> parseMediaBlock("document", map, DecisionInputBlock.DOCUMENT_MIME_TYPES);
            default -> throw new InvalidInputException("UNSUPPORTED_CONTENT_TYPE", "unsupported decision input block type: " + rawType);
        };
    }

    private static DecisionInputBlock.Text parseTextBlock(Map<?, ?> map) {
        var text = stringValue(map.get("text"));
        if (text == null || text.isBlank()) throw new InvalidInputException("BAD_REQUEST", "text block requires non-blank text");
        return new DecisionInputBlock.Text(text);
    }

    private static DecisionInputBlock parseMediaBlock(String type, Map<?, ?> map, Set<String> allowedMimes) {
        var uri = optionalString(map, "uri");
        var data = optionalString(map, "data");
        boolean hasUri = uri != null && !uri.isBlank();
        boolean hasData = data != null && !data.isBlank();
        if (hasUri == hasData) {
            throw new InvalidInputException("INVALID_MEDIA_BLOCK", "media block must specify exactly one of uri or data");
        }
        var mimeType = validateMime(type, optionalString(map, "mime_type"), allowedMimes);
        return switch (type) {
            case "image" -> new DecisionInputBlock.Image(uri, data, mimeType, parseResolution("image", optionalString(map, "resolution")));
            case "audio" -> new DecisionInputBlock.Audio(uri, data, mimeType, parseMediaProcessing(map.get("processing")));
            case "video" -> new DecisionInputBlock.Video(uri, data, mimeType,
                    parseResolution("video", optionalString(map, "resolution")), parseMediaProcessing(map.get("processing")));
            default -> new DecisionInputBlock.Document(uri, data, mimeType, parseDocumentProcessing(map.get("processing")));
        };
    }

    private static String validateMime(String type, String rawMime, Set<String> allowed) {
        var normalized = DecisionInputBlock.normalizeMimeType(rawMime);
        if (normalized == null || normalized.isEmpty() || !allowed.contains(normalized)) {
            throw new InvalidInputException("UNSUPPORTED_MIME_TYPE",
                    "unsupported mime_type '" + rawMime + "' for " + type + " block");
        }
        return normalized;
    }

    private static String parseResolution(String blockType, String rawResolution) {
        if (rawResolution == null || rawResolution.isBlank()) return null;
        try {
            return DecisionInputBlock.validateResolution(blockType, rawResolution);
        } catch (IllegalArgumentException e) {
            throw new InvalidInputException("INVALID_PROCESSING_OPTION", "invalid resolution option: " + e.getMessage(), e);
        }
    }

    private static DecisionInputBlock.MediaProcessing parseMediaProcessing(Object raw) {
        if (raw == null) return null;
        if (!(raw instanceof Map<?, ?> map)) throw new InvalidInputException("INVALID_PROCESSING_OPTION", "processing must be a JSON object");
        try {
            return new DecisionInputBlock.MediaProcessing(
                    optionalString(map, "type"),
                    optionalString(map, "start_offset"),
                    optionalString(map, "end_offset"),
                    parseDoubleOption(map.get("fps"), "fps"),
                    parseStringListOption(map.get("content_layers"), "content_layers"));
        } catch (IllegalArgumentException e) {
            throw new InvalidInputException("INVALID_PROCESSING_OPTION", "invalid media processing option: " + e.getMessage(), e);
        }
    }

    private static DecisionInputBlock.DocumentProcessing parseDocumentProcessing(Object raw) {
        if (raw == null) return null;
        if (!(raw instanceof Map<?, ?> map)) throw new InvalidInputException("INVALID_PROCESSING_OPTION", "processing must be a JSON object");
        try {
            return new DecisionInputBlock.DocumentProcessing(
                    parseStringListOption(map.get("page_options"), "page_options"),
                    parseStringListOption(map.get("content_layers"), "content_layers"));
        } catch (IllegalArgumentException e) {
            throw new InvalidInputException("INVALID_PROCESSING_OPTION", "invalid document processing option: " + e.getMessage(), e);
        }
    }

    private static Double parseDoubleOption(Object raw, String field) {
        if (raw == null) return null;
        if (raw instanceof Number number) return number.doubleValue();
        throw new InvalidInputException("INVALID_PROCESSING_OPTION", field + " must be a number");
    }

    private static List<String> parseStringListOption(Object raw, String field) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) throw new InvalidInputException("INVALID_PROCESSING_OPTION", field + " must be an array of strings");
        var result = new ArrayList<String>(list.size());
        for (var item : list) {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new InvalidInputException("INVALID_PROCESSING_OPTION", field + " entries must be non-blank strings");
            }
            result.add(text.trim());
        }
        return List.copyOf(result);
    }

    private static void putMediaSource(Map<String, Object> map, String uri, String data, String mimeType) {
        if (uri != null) map.put("uri", uri);
        if (data != null) map.put("data", data);
        map.put("mime_type", mimeType);
    }

    private static void putMediaProcessing(Map<String, Object> map, DecisionInputBlock.MediaProcessing processing) {
        if (processing == null) return;
        var proc = new LinkedHashMap<String, Object>();
        proc.put("type", processing.type());
        if (processing.startOffset() != null) proc.put("start_offset", processing.startOffset());
        if (processing.endOffset() != null) proc.put("end_offset", processing.endOffset());
        if (processing.fps() != null) proc.put("fps", processing.fps());
        if (!processing.contentLayers().isEmpty()) proc.put("content_layers", processing.contentLayers());
        map.put("processing", proc);
    }

    private static void putDocumentProcessing(Map<String, Object> map, DecisionInputBlock.DocumentProcessing processing) {
        if (processing == null || processing.pageOptions().isEmpty() && processing.contentLayers().isEmpty()) return;
        var proc = new LinkedHashMap<String, Object>();
        if (!processing.pageOptions().isEmpty()) proc.put("page_options", processing.pageOptions());
        if (!processing.contentLayers().isEmpty()) proc.put("content_layers", processing.contentLayers());
        map.put("processing", proc);
    }

    private static String stripQueryFallback(String rawUri) {
        var idx = rawUri.indexOf('?');
        var frag = rawUri.indexOf('#');
        int cut = idx >= 0 && frag >= 0 ? Math.min(idx, frag) : Math.max(idx, frag);
        return cut >= 0 ? rawUri.substring(0, cut) + "?<redacted>" : rawUri;
    }

    private static String shortSha256(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String extractExtension(String path) {
        var matcher = EXTENSION_PATTERN.matcher(path);
        return matcher.find() ? matcher.group(1).toLowerCase(Locale.ROOT) : "";
    }

    private static String optionalString(Map<?, ?> map, String key) {
        var value = map.get(key);
        if (value == null) return null;
        if (value instanceof String text) return text;
        throw new InvalidInputException("BAD_REQUEST", key + " must be a string");
    }

    private static String stringValue(Object value) {
        return value instanceof String text ? text : null;
    }

    private DecisionInputParser() {
    }

    public static final class InvalidInputException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final String code;

        public InvalidInputException(String code, String message) {
            super(message);
            this.code = code;
        }

        public InvalidInputException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
