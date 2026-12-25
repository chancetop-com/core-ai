package ai.core.tool.approval;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import core.framework.crypto.Hash;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * @author Stephen
 */
public final class CanonicalToolArguments {
    private static final ObjectReader ARGUMENT_READER = JsonUtil.OBJECT_MAPPER.readerFor(Map.class)
            .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final ObjectWriter ARGUMENT_WRITER = JsonUtil.OBJECT_MAPPER_WITH_NULLS
            .writer(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public static CanonicalArgs canonicalize(Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return new CanonicalArgs("{}", Hash.sha256Hex("{}"));
        }
        try {
            var rawJson = ARGUMENT_WRITER.writeValueAsString(args);
            Map<?, ?> normalized = ARGUMENT_READER.readValue(rawJson);
            var canonicalJson = ARGUMENT_WRITER.writeValueAsString(normalized);
            return new CanonicalArgs(canonicalJson, Hash.sha256Hex(canonicalJson));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("failed to canonicalize tool arguments", e);
        }
    }

    public static CanonicalArgs canonicalizeJson(String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return new CanonicalArgs("{}", Hash.sha256Hex("{}"));
        }
        try {
            Map<?, ?> payload = ARGUMENT_READER.readValue(argumentsJson);
            var canonicalJson = ARGUMENT_WRITER.writeValueAsString(payload);
            return new CanonicalArgs(canonicalJson, Hash.sha256Hex(canonicalJson));
        } catch (JsonProcessingException e) {
            return new CanonicalArgs(argumentsJson, Hash.sha256Hex(argumentsJson));
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseCanonicalMap(String canonicalJson) {
        if (canonicalJson == null || canonicalJson.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = ARGUMENT_READER.readValue(canonicalJson);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("failed to parse canonical tool arguments", e);
        }
    }

    private CanonicalToolArguments() {
    }

    public record CanonicalArgs(String canonicalJson, String sha256Hex) {
    }
}
