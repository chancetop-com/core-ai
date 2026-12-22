package ai.core.server.gateway;

import java.util.regex.Pattern;

/**
 * Recognizes an upstream rejection of the json_schema response format itself (models that only
 * accept json_object). An invalid schema must keep surfacing as an error: only messages that
 * reject the response_format type are matched, never schema validation failures.
 *
 * @author stephen
 */
final class JsonSchemaRejection {
    private static final Pattern STATUS_CODE = Pattern.compile("(?i)(?:^|http(?:/\\d(?:\\.\\d)?)?\\s*|status(?:_?code)?[\\s:=]+)(\\d{3})\\b");
    private static final Pattern INVALID = Pattern.compile("invalid (?:json )?schema|invalid_json_schema|schema validation|schema is invalid", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUBJECT = Pattern.compile("response[_ ]format|structured outputs?", Pattern.CASE_INSENSITIVE);
    private static final Pattern REASON = Pattern.compile(
            "not supported|unsupported|not available|unavailable|does not support|only supports|incompatible|cannot be used|not allowed|must be (?:set to )?json_object",
            Pattern.CASE_INSENSITIVE);

    static boolean matches(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            var message = cause.getMessage();
            if (message == null) continue;
            var statusCode = statusCode(message);
            // only a request rejection is safe to retry: an in-stream failure may already have
            // delivered output, and a 5xx says nothing about the response format
            if (statusCode == null || statusCode != 400 && statusCode != 422) continue;
            if (!INVALID.matcher(message).find() && SUBJECT.matcher(message).find() && REASON.matcher(message).find()) return true;
        }
        return false;
    }

    private static Integer statusCode(String message) {
        var matcher = STATUS_CODE.matcher(message);
        return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
    }

    private JsonSchemaRejection() {
    }
}
