package ai.core.server;

import core.framework.module.Module;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Keeps credentials out of the log of the whole server. One warning makes core-ng print every debug line of the action it
 * came up in: the headers and body of the incoming request, every SQL parameter, and the headers of every HTTP client call.
 * core-ng masks a field only when its name matches exactly, and proxies and HTTP/2 clients send header names in lower case,
 * so each header is registered in lower case as well, and in every spelling that is in common use.
 * {@link CredentialLogAppender} covers what core-ng prints without looking at names, such as SQL parameters. A credential
 * that is sent or stored under a new name has to be added here.
 *
 * @author Xander
 */
public class LogMaskModule extends Module {
    private static final String[] HEADERS = {
        "Authorization",
        "Api-Key", "API-Key", "apikey",
        "X-Api-Key", "X-API-Key", "X-API-KEY",
        "X-Goog-Api-Key",
        "Ocp-Apim-Subscription-Key",
        "X-Internal-Token",
        "X-Telegram-Bot-Api-Secret-Token"
    };
    private static final String[] FIELDS = {
        "password", "current_password", "new_password", "passwordHash", "sasl_password",
        "api_key", "apiKey", "googleCredentialsJson",
        "azure_speech_key", "azure_blob_account_key", "github_app_private_key",
        "bot_token", "slack_signing_secret", "secret_token", "secret", "callbackSecret", "credentials",
        "config", "raw_config", "rawConfig", "configJson", "headers", "env"
    };

    @Override
    protected void initialize() {
        log().maskFields(HEADERS);
        log().maskFields(Arrays.stream(HEADERS).map(header -> header.toLowerCase(Locale.ROOT)).toArray(String[]::new));
        log().maskFields(FIELDS);
        if (context.logManager.appender != null) {
            var names = Stream.of(HEADERS, FIELDS).flatMap(Arrays::stream).toList();
            context.logManager.appender = new CredentialLogAppender(context.logManager.appender, names);
        }
    }
}
