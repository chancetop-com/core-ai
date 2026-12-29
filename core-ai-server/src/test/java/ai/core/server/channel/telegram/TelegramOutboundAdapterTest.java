package ai.core.server.channel.telegram;

import core.framework.http.HTTPClient;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPRequest;
import core.framework.internal.log.LogManager;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Xander
 */
class TelegramOutboundAdapterTest {
    @Test
    void failedSendDoesNotLogTheBotToken() {
        var token = "123456789:made-up-bot-token";
        var adapter = new TelegramOutboundAdapter();
        adapter.httpClient = mock(HTTPClient.class);
        when(adapter.httpClient.execute(any())).thenAnswer(invocation -> {
            HTTPRequest request = invocation.getArgument(0);
            throw new HTTPClientException("http request failed, uri=" + request.uri + ", error=timeout", "HTTP_REQUEST_FAILED");
        });

        var trace = new LogManager().run("test", null, log -> {
            adapter.sendText(null, "chat-1", "hello", null, Map.of("bot_token", token));
            return log.trace();
        });

        assertTrue(trace.contains("failed to send telegram message, chatId=chat-1"), trace);
        assertTrue(trace.contains("error=timeout"), trace);
        assertFalse(trace.contains(token), trace);
    }
}
