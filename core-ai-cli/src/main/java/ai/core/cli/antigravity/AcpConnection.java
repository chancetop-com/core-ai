package ai.core.cli.antigravity;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The client side of the Agent Client Protocol: JSON-RPC, one message per line. It works on plain JSON because agents
 * add fields and update types faster than typed models follow, and an unknown one must not end the conversation.
 *
 * @author xander
 */
final class AcpConnection implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(AcpConnection.class);
    private static final int METHOD_NOT_FOUND = -32601;

    static ObjectNode object() {
        return JsonNodeFactory.instance.objectNode();
    }

    private static String text(JsonNode node) {
        return node.isTextual() ? node.asText() : node.isMissingNode() || node.isNull() ? "" : node.toString();
    }

    private final OutputStream output;
    private final Client client;
    private final Runnable onClose;
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();

    AcpConnection(InputStream input, OutputStream output, Client client, Runnable onClose) {
        this.output = output;
        this.client = client;
        this.onClose = onClose;
        Thread.ofVirtual().name("acp-reader").start(() -> read(input));
    }

    boolean isOpen() {
        return !closed.get();
    }

    CompletableFuture<JsonNode> request(String method, ObjectNode params) {
        var id = ids.incrementAndGet();
        var answer = new CompletableFuture<JsonNode>();
        pending.put(id, answer);
        var message = message(method, params);
        message.put("id", id);
        write(message);
        // the connection may have ended before the request was in the map
        if (closed.get()) failPending();
        return answer;
    }

    void notify(String method, ObjectNode params) {
        write(message(method, params));
    }

    private ObjectNode message(String method, ObjectNode params) {
        var message = object();
        message.put("jsonrpc", "2.0");
        message.put("method", method);
        message.set("params", params);
        return message;
    }

    private void write(ObjectNode message) {
        var line = (message + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            synchronized (output) {
                output.write(line);
                output.flush();
            }
        } catch (IOException e) {
            LOGGER.debug("the agent no longer reads its input: {}", e.getMessage());
            close();
        }
    }

    private void read(InputStream input) {
        try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (var line = reader.readLine(); line != null; line = reader.readLine()) {
                if (!line.isBlank()) receive(line);
            }
        } catch (IOException e) {
            LOGGER.debug("reading from the agent ended: {}", e.getMessage());
        } finally {
            close();
        }
    }

    private void receive(String line) {
        try {
            var message = JsonUtil.OBJECT_MAPPER.readTree(line);
            if (message.has("method")) {
                if (message.has("id")) Thread.ofVirtual().name("acp-request").start(() -> answer(message));
                else client.onNotification(message.path("method").asText(), message.path("params"));
            } else {
                settle(message);
            }
        } catch (JsonProcessingException e) {
            LOGGER.debug("the agent wrote a line that is not JSON");
        } catch (RuntimeException e) {
            // one message that cannot be handled must not cut off the ones after it
            LOGGER.warn("failed to handle a message from the agent", e);
        }
    }

    private void settle(JsonNode message) {
        var answer = pending.remove(message.path("id").asLong());
        if (answer == null) return;
        var error = message.get("error");
        if (error == null || error.isNull()) answer.complete(message.path("result"));
        else answer.completeExceptionally(new AcpException(error.path("code").asInt(), text(error.path("message")), text(error.path("data"))));
    }

    private void answer(JsonNode request) {
        var reply = object();
        reply.put("jsonrpc", "2.0");
        reply.set("id", request.get("id"));
        JsonNode result = null;
        try {
            result = client.onRequest(request.path("method").asText(), request.path("params"));
        } catch (RuntimeException e) {
            LOGGER.warn("failed to answer the agent, method={}", request.path("method").asText(), e);
        }
        if (result != null) {
            reply.set("result", result);
        } else {
            var error = reply.putObject("error");
            error.put("code", METHOD_NOT_FOUND);
            error.put("message", "not supported by this client");
        }
        write(reply);
    }

    private void failPending() {
        for (var id : pending.keySet()) {
            var answer = pending.remove(id);
            if (answer != null) answer.completeExceptionally(AcpException.connectionLost("the agent stopped"));
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try {
            output.close();
        } catch (IOException e) {
            LOGGER.debug("closing the agent's input failed: {}", e.getMessage());
        }
        onClose.run();
        failPending();
    }

    interface Client {
        /** Called on the reading thread, in the order the agent wrote. */
        void onNotification(String method, JsonNode params);

        /** May wait for the user. @return the result, or null for a method this client does not offer */
        JsonNode onRequest(String method, JsonNode params);
    }
}
