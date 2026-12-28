package ai.core.cli.antigravity;

import ai.core.agent.Agent;
import ai.core.agent.AttachedContent;
import ai.core.agent.CancellationToken;
import ai.core.agent.ExecutionContext;
import ai.core.agent.TurnRunner;
import ai.core.cli.upgrade.VersionUtil;
import ai.core.session.ServerPermissionLifecycle;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs the turns of one chat in the user's own Antigravity CLI over the Agent Client Protocol
 * (https://antigravity.google/docs/ide/extensions/acp/). The process starts with the first message and ends with the
 * session; a later one resumes the same conversation. A chat that another model has begun, or went on with in between,
 * gets a new conversation that starts with what was said so far.
 *
 * @author xander
 */
public final class AntigravityAgent implements TurnRunner, AcpConnection.Client, AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(AntigravityAgent.class);
    private static final long ANSWER_SECONDS = 90;
    private static final long CANCEL_SECONDS = 5;
    /** A freshly started agy can say "signed out" until it has read its sign-in from the system's keychain. */
    private static final long[] SIGN_IN_WAITS = {300, 700, 1_500};
    /** Would sign the user out of Antigravity everywhere; agy also obeys a command in the middle of a message. */
    private static final String LOGOUT = "/logout";

    static ObjectNode prompt(String conversation, String earlier, String query, List<AttachedContent> attachments) {
        var params = AcpConnection.object();
        params.put("sessionId", conversation);
        var blocks = params.putArray("prompt");
        addText(blocks, earlier);
        addText(blocks, query);
        if (attachments == null) return params;
        for (var attachment : attachments) {
            if (!attachment.isBase64()) continue;
            var block = blocks.addObject();
            if (attachment.type == AttachedContent.AttachedContentType.IMAGE) {
                block.put("type", "image");
                block.put("mimeType", attachment.mediaType);
                block.put("data", attachment.data);
            } else {
                block.put("type", "resource");
                var resource = block.putObject("resource");
                resource.put("uri", "attachment:///" + (attachment.filename == null ? "file" : attachment.filename.replace(' ', '_')));
                resource.put("mimeType", attachment.mediaType);
                resource.put("blob", attachment.data);
            }
        }
        return params;
    }

    private static void addText(ArrayNode blocks, String content) {
        if (content == null || content.isBlank()) return;
        var text = blocks.addObject();
        text.put("type", "text");
        text.put("text", content.replaceAll("(?<=\\s)/logout(?!\\S)", "/\u200blogout"));
    }

    private static AcpConnection launch(Path workspace, AcpConnection.Client client) throws IOException {
        var executable = AgyProcess.find();
        if (executable == null) throw new IllegalStateException(AgyFailures.NOT_INSTALLED);
        return AgyProcess.connect(executable, workspace, client);
    }

    private final String sessionId;
    private final Path workspace;
    private final AntigravitySessions sessions;
    private final Launcher launcher;
    private final Path allowedSetups;
    private ServerPermissionLifecycle permissions;
    private volatile AcpConnection connection;
    private volatile AntigravityTurn turn;
    private volatile String conversation;
    private volatile boolean closed;
    private String model;
    private String allowedSetup;

    public AntigravityAgent(String sessionId, Path workspace, AntigravitySessions sessions) {
        this(sessionId, workspace, sessions, AntigravityAgent::launch,
                Path.of(System.getProperty("user.home"), ".core-ai", "antigravity-projects.json"));
    }

    AntigravityAgent(String sessionId, Path workspace, AntigravitySessions sessions, Launcher launcher, Path allowedSetups) {
        this.sessionId = sessionId;
        this.workspace = workspace;
        this.sessions = sessions;
        this.launcher = launcher;
        this.allowedSetups = allowedSetups;
    }

    /** The session reports this agent's tool calls and asks the user for it. */
    public void bind(ServerPermissionLifecycle permissions) {
        this.permissions = permissions;
    }

    @Override
    public String runTurn(Agent agent, String query) {
        if (LOGOUT.equals(query.strip())) {
            throw new IllegalStateException("This would sign you out of Antigravity in every app. Run agy logout in a terminal if you want that.");
        }
        var context = agent.getExecutionContext();
        var token = context.getCancellationToken();
        var current = new AntigravityTurn(context, permissions);
        JsonNode answer = null;
        var stop = token.onCancel(this::cancelPrompt);
        AntigravityTurn.Result result;
        try {
            open(context);
            useModel(agent.getModel(), token);
            turn = current;
            var prompt = prompt(conversation, takeOver(agent), query, context.getAttachedContents());
            answer = awaitPrompt(connection.request("session/prompt", prompt), token);
            if (answer != null) sessions.set(sessionId, conversation);
        } catch (AcpException e) {
            disconnect();
            throw AgyFailures.of(e);
        } catch (InterruptedException e) {
            // stopped while agy was starting: there is nothing it could still answer
            disconnect();
            if (!token.isCancelled()) Thread.currentThread().interrupt();
        } finally {
            stop.run();
            turn = null;
            result = current.finish(answer);
            if (result.usage() != null) agent.addTokenCost(result.usage());
        }
        if (result.quotaNotice() != null && !token.isCancelled()) throw AgyFailures.quota(result.quotaNotice());
        return result.reply();
    }

    /**
     * @return what agy has to be told because it was said to another model. The conversation is saved once agy has
     * that; one that begins here is saved right away, so that a crash cannot lose it.
     */
    private String takeOver(Agent agent) {
        if (sessions.conversation(sessionId) != null) return null;
        var earlier = EarlierChat.before(agent.getMessages());
        if (earlier == null) sessions.set(sessionId, conversation);
        return earlier;
    }

    private void open(ExecutionContext context) throws InterruptedException {
        if (closed) throw AcpException.connectionLost("the session is closed");
        if (connection != null && connection.isOpen()) return;
        var token = context.getCancellationToken();
        requireAllowedSetup(context);
        try {
            connection = launcher.start(workspace, this);
        } catch (IOException e) {
            throw new IllegalStateException("Antigravity could not be started: " + e.getMessage(), e);
        }
        var hello = AcpConnection.object();
        hello.put("protocolVersion", 1);
        hello.putObject("clientCapabilities");
        var info = hello.putObject("clientInfo");
        info.put("name", "core-ai");
        info.put("version", VersionUtil.getCurrentVersion());
        call("initialize", hello, token);

        var saved = sessions.conversation(sessionId);
        var params = AcpConnection.object();
        if (saved != null) params.put("sessionId", saved);
        params.put("cwd", workspace.toString());
        params.putArray("mcpServers");
        var opened = openSession(saved == null ? "session/new" : "session/resume", params, token);
        conversation = saved != null ? saved : opened.path("sessionId").asText();
        model = opened.path("models").path("currentModelId").asText(null);
    }

    private void requireAllowedSetup(ExecutionContext context) throws InterruptedException {
        var setup = ProjectSetup.of(workspace);
        if (setup.isEmpty() || setup.fingerprint().equals(allowedSetup) || setup.isAllowedIn(allowedSetups)) return;
        var decision = permissions.ask(setup.question(), context);
        if (context.isCancelled()) throw new InterruptedException();
        switch (decision) {
            case APPROVE_ALWAYS -> setup.allowIn(allowedSetups);
            case APPROVE, APPROVE_SESSION -> allowedSetup = setup.fingerprint();
            default -> throw new IllegalStateException(AgyFailures.SETUP_REFUSED);
        }
    }

    private JsonNode openSession(String method, ObjectNode params, CancellationToken token) throws InterruptedException {
        for (var wait : SIGN_IN_WAITS) {
            try {
                return call(method, params, token);
            } catch (AcpException e) {
                if (e.code != AcpException.AUTH_REQUIRED) throw e;
                Thread.sleep(wait);
            }
        }
        return call(method, params, token);
    }

    private void useModel(String wanted, CancellationToken token) throws InterruptedException {
        if (wanted == null || wanted.isBlank() || wanted.equals(model)) return;
        var params = AcpConnection.object();
        params.put("sessionId", conversation);
        params.put("modelId", wanted);
        try {
            call("session/set_model", params, token);
        } catch (AcpException e) {
            if (e.code == AcpException.CONNECTION_LOST || e.code == AcpException.AUTH_REQUIRED) throw e;
            throw new IllegalStateException("Antigravity does not offer " + wanted
                    + " to your account. Pick another model, or refresh the list under Settings → Models & Gateway.", e);
        }
        model = wanted;
    }

    private JsonNode call(String method, ObjectNode params, CancellationToken token) throws InterruptedException {
        if (token.isCancelled()) throw new InterruptedException();
        try {
            return result(connection.request(method, params).get(ANSWER_SECONDS, TimeUnit.SECONDS));
        } catch (ExecutionException e) {
            throw failure(e);
        } catch (TimeoutException e) {
            throw new AcpException(0, "it did not answer in time", "", e);
        }
    }

    /** @return null when the turn was cancelled and agy did not wind it up in time */
    private JsonNode awaitPrompt(CompletableFuture<JsonNode> prompt, CancellationToken token) throws InterruptedException {
        // a stop that came just before the prompt was sent had nothing to cancel yet
        if (token.isCancelled()) cancelPrompt();
        try {
            return result(prompt.get());
        } catch (ExecutionException e) {
            if (token.isCancelled()) return null;
            throw failure(e);
        } catch (InterruptedException e) {
            if (!token.isCancelled()) throw e;
            return awaitCancelled(prompt);
        }
    }

    private JsonNode awaitCancelled(CompletableFuture<JsonNode> prompt) {
        try {
            return prompt.get(CANCEL_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            LOGGER.debug("the cancelled prompt ended with an error", e);
        } catch (TimeoutException | InterruptedException e) {
            // the next message resumes the conversation in a new process
            disconnect();
        }
        return null;
    }

    private JsonNode result(JsonNode answer) {
        return answer == null ? AcpConnection.object() : answer;
    }

    private RuntimeException failure(ExecutionException e) {
        return e.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException(e.getCause());
    }

    private void cancelPrompt() {
        var open = connection;
        if (open == null || turn == null) return;
        var params = AcpConnection.object();
        params.put("sessionId", conversation);
        open.notify("session/cancel", params);
    }

    @Override
    public void onNotification(String method, JsonNode params) {
        var current = turn;
        if (current == null || !"session/update".equals(method)) return;
        current.update(params.path("update"));
    }

    @Override
    public JsonNode onRequest(String method, JsonNode params) {
        if (!"session/request_permission".equals(method)) return null;
        var current = turn;
        if (current != null) return current.permission(params);
        // nobody is waiting for this work any more
        var cancelled = AcpConnection.object();
        cancelled.putObject("outcome").put("outcome", "cancelled");
        return cancelled;
    }

    private void disconnect() {
        var open = connection;
        connection = null;
        if (open != null) open.close();
    }

    @Override
    public void close() {
        closed = true;
        disconnect();
    }

    @FunctionalInterface
    interface Launcher {
        AcpConnection start(Path workspace, AcpConnection.Client client) throws IOException;
    }
}
