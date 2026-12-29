package ai.core.server;

import core.framework.log.LogAppender;
import core.framework.log.message.ActionLogMessage;
import core.framework.log.message.StatMessage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Masks credentials core-ng prints as plain text, before an action log leaves the process:
 * keys and tokens issued by this server, recognized by their prefix wherever they appear,
 * secret fields of JSON documents that are passed as SQL parameters,
 * environment variables, whose names users choose, as an object or as the list Kubernetes takes,
 * and the bot token that is part of every Telegram URL.
 * core-ng cuts long values off, so a JSON value counts even when its closing quote is missing.
 *
 * @author Xander
 */
final class CredentialLogAppender implements LogAppender {
    private static final String MASK = "******";
    private static final String JSON_TEXT = "[^\"\\\\\\n]*+(?:\\\\.[^\"\\\\\\n]*+)*+";
    private static final Pattern ISSUED_KEY = Pattern.compile(
        "(?:\\b|(?<=\\\\[nrt]))(coreai|cai|ctk|cmk|cst|whk|cap)_[A-Za-z0-9_-]{16,}(?:\\.[A-Za-z0-9_-]+)?");
    private static final Pattern TELEGRAM_TOKEN = Pattern.compile("(/bot)\\d+:[A-Za-z0-9_-]+");
    private static final Pattern ENVIRONMENT = Pattern.compile(
        "(\"(?:env|env_vars|environmentVariables)\"\\s*:\\s*\\{)(?:[^\"}\\n]++|\"" + JSON_TEXT + "\"?+)*+"
            + "|(\"env\"\\s*:\\s*\\[)(?:[^\"\\]\\n]++|\"" + JSON_TEXT + "\"?+)*+");

    private final LogAppender delegate;
    private final Pattern secretField;

    CredentialLogAppender(LogAppender delegate, List<String> secretFields) {
        this.delegate = delegate;
        secretField = Pattern.compile("(?i)(\"(?:" + String.join("|", secretFields) + ")\"\\s*:\\s*\")" + JSON_TEXT);
    }

    @Override
    public void append(ActionLogMessage message) {
        if (message.context != null) {
            var context = new LinkedHashMap<>(message.context);
            context.replaceAll((key, values) -> values.stream().map(this::mask).toList());
            message.context = context;
        }
        message.errorMessage = mask(message.errorMessage);
        message.traceLog = mask(message.traceLog);
        delegate.append(message);
    }

    @Override
    public void append(StatMessage message) {
        delegate.append(message);
    }

    private String mask(String text) {
        if (text == null) return null;
        var masked = ISSUED_KEY.matcher(text).replaceAll("$1_" + MASK);
        masked = TELEGRAM_TOKEN.matcher(masked).replaceAll("$1" + MASK);
        masked = ENVIRONMENT.matcher(masked).replaceAll("$1$2" + MASK);
        return secretField.matcher(masked).replaceAll("$1" + MASK);
    }
}
