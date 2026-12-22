package ai.core.llm;

import java.util.regex.Pattern;

/**
 * @author Lim Chen
 */
public final class ResponseFormatRejection {
    private static final Pattern STATUS = Pattern.compile("(?i)(?:^|http(?:/\\d(?:\\.\\d)?)?\\s*|status(?:[ _]?code)?[\\s:=]+)(\\d{3})\\b");
    private static final Pattern SUBJECT = Pattern.compile("(?i)\\b(?:response[ _-]?format|text\\.format|json[_ ](?:object|schema)|structured[_ ]outputs?)\\b");
    private static final Pattern CAPABILITY = Pattern.compile("(?i)not (?:support|allowed|available|compatible|permitted|implemented)|"
        + "unsupported|unavailable|incompatible|only supports|mutually exclusive|must be (?:set to )?json_object|"
        + "(?:cannot|can not|can't) (?:be )?(?:used?|combined?|specified|provided|enabled|set|specify|provide|enable)|"
        + "(?:unknown|unrecognized|unexpected) (?:request )?(?:parameter|argument|field)");
    private static final Pattern INVALID_SCHEMA = Pattern.compile("(?i)invalid[ _](?:json[ _])?schema|schema[ _]validation|schema (?:is )?invalid|"
        + "(?:unsupported|unknown|invalid|unrecognized) (?:schema )?keyword|(?:text\\.format|response_format\\.json_schema)\\.schema\\b");

    public static boolean matches(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            var message = cause.getMessage();
            if (message == null) continue;
            var status = STATUS.matcher(message);
            if (status.find()) {
                var code = status.group(1);
                return ("400".equals(code) || "422".equals(code)) && SUBJECT.matcher(message).find()
                    && CAPABILITY.matcher(message).find() && !INVALID_SCHEMA.matcher(message).find();
            }
        }
        return false;
    }

    private ResponseFormatRejection() {
    }
}
