package ai.core.cli.antigravity;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Speaks the protocol as agy 1.6.4 was recorded doing it; the test decides what each prompt leads to. */
class FakeAgy implements AntigravityAgent.Launcher {
    static JsonNode json(String text) {
        try {
            return JsonUtil.OBJECT_MAPPER.readTree(text.replace('\'', '"'));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    final List<JsonNode> received = new CopyOnWriteArrayList<>();
    final BlockingQueue<JsonNode> answers = new LinkedBlockingQueue<>();
    volatile Script script = agy -> agy.endPrompt("end_turn");
    final AtomicInteger signedOutAnswers = new AtomicInteger();
    volatile boolean conversationGone;
    final AtomicInteger starts = new AtomicInteger();
    private volatile OutputStream output;
    private volatile JsonNode prompt;

    @Override
    public AcpConnection start(Path workspace, AcpConnection.Client client) {
        starts.incrementAndGet();
        var toClient = new MemoryPipe();
        var fromClient = new MemoryPipe();
        output = toClient.output;
        Thread.ofPlatform().daemon().start(() -> serve(fromClient, toClient.output));
        return new AcpConnection(toClient.input, fromClient.output, client, () -> { });
    }

    private void serve(MemoryPipe input, OutputStream own) {
        try (own; var reader = new BufferedReader(new InputStreamReader(input.input, StandardCharsets.UTF_8))) {
            for (var line = reader.readLine(); line != null; line = reader.readLine()) {
                var message = JsonUtil.OBJECT_MAPPER.readTree(line);
                received.add(message);
                if (message.has("method")) handle(message);
                else answers.add(message);
            }
        } catch (IOException e) {
            received.add(AcpConnection.object().put("closed", e.getMessage()));
        }
    }

    private void handle(JsonNode message) {
        switch (message.path("method").asText()) {
            case "initialize" -> reply(message, json("{'protocolVersion':1}"));
            case "session/new", "session/resume" -> open(message);
            case "session/set_model" -> {
                if (message.at("/params/modelId").asText().startsWith("no-such")) fail(message, -32602, "unknown model");
                else reply(message, json("{}"));
            }
            case "session/prompt" -> {
                prompt = message;
                Thread.ofPlatform().daemon().start(() -> script.run(this));
            }
            default -> {
                // session/cancel has no answer; the script reacts to it
            }
        }
    }

    private void open(JsonNode message) {
        if (signedOutAnswers.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
            fail(message, -32000, "Authentication required");
        } else if (conversationGone && "session/resume".equals(message.path("method").asText())) {
            fail(message, -32002, "Session not found: conversation-1");
        } else {
            reply(message, json("{'sessionId':'conversation-1','models':{'currentModelId':'gemini-default','availableModels':[]}}"));
        }
    }

    void update(String update) {
        var message = message("session/update");
        ((ObjectNode) message.path("params")).set("update", json(update));
        send(message);
    }

    /** @return the option the client selected, or "cancelled" */
    String askPermission(String toolCall) {
        var message = message("session/request_permission");
        message.put("id", "ask-" + System.nanoTime());
        var params = (ObjectNode) message.path("params");
        params.set("toolCall", json(toolCall));
        params.set("options", json("[{'optionId':'allow','name':'Allow','kind':'allow_once'},{'optionId':'deny','name':'Deny','kind':'reject_once'}]"));
        send(message);
        try {
            var answer = answers.poll(10, TimeUnit.SECONDS);
            if (answer == null) return "no answer";
            var outcome = answer.at("/result/outcome");
            return "selected".equals(outcome.path("outcome").asText()) ? outcome.path("optionId").asText() : outcome.path("outcome").asText();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    void endPrompt(String stopReason) {
        reply(prompt, json("{'stopReason':'" + stopReason + "','usage':{'inputTokens':100,'outputTokens':20,'cachedReadTokens':300,"
                + "'cachedWriteTokens':0,'thoughtTokens':5,'totalTokens':420}}"));
    }

    void failPrompt(int code, String text) {
        fail(prompt, code, text);
    }

    void crash() {
        try {
            output.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    JsonNode awaitMethod(String method) {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            for (var message : received) {
                if (method.equals(message.path("method").asText())) return message;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError(method + " was not sent");
    }

    List<String> methods() {
        return received.stream().filter(message -> message.has("method")).map(message -> message.path("method").asText()).toList();
    }

    private ObjectNode message(String method) {
        var message = AcpConnection.object();
        message.put("jsonrpc", "2.0");
        message.put("method", method);
        message.putObject("params").put("sessionId", "conversation-1");
        return message;
    }

    private void reply(JsonNode request, JsonNode result) {
        var message = AcpConnection.object();
        message.set("id", request.get("id"));
        message.set("result", result);
        send(message);
    }

    private void fail(JsonNode request, int code, String text) {
        var message = AcpConnection.object();
        message.set("id", request.get("id"));
        message.putObject("error").put("code", code).put("message", text);
        send(message);
    }

    private void send(JsonNode message) {
        try {
            // one write per message, so the threads of a test cannot mix them up
            output.write((message + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            received.add(AcpConnection.object().put("closed", e.getMessage()));
        }
    }

    @FunctionalInterface
    interface Script {
        void run(FakeAgy agy);
    }
}
