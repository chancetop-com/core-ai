package ai.core.cli.appserver;

import ai.core.agent.ExecutionContext;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameters;
import ai.core.tool.ToolCallResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.UUID;

/**
 * Desktop-only tool: creates a new worker session in this workspace and hands it the first task
 * message, returning immediately with the new session id, turn id and task run reference.
 *
 * @author stephen
 */
final class StartSessionTool extends ToolCall {
    static final String TOOL_NAME = "start_session";
    private static final Logger LOGGER = LoggerFactory.getLogger(StartSessionTool.class);
    private static final int TITLE_MAX_CHARS = 64;

    private static final String TOOL_DESC = """
            Create a new worker session in this workspace and hand it the first task message. Returns
            immediately with the new session id and turn id; the worker session runs independently in
            the background and appears in the session list, where the user can open it.

            Use this when the work belongs in a fresh session (a new task, parallel work, or anything
            that should not run in the current session). Use send_session_message instead when an
            existing session is the right target. When this session has a channel origin, the worker's
            final answer for this turn is sent back to the user's original channel automatically
            unless deliver_result is false.
            """;

    static StartSessionTool create(EngineSessionRegistry registry) {
        var builder = new Builder();
        builder.name(TOOL_NAME);
        builder.description(TOOL_DESC);
        builder.parameters(ToolCallParameters.of(
                ToolCallParameters.ParamSpec.of(String.class, "prompt",
                        "The first user message handed to the new worker session.").required(),
                ToolCallParameters.ParamSpec.of(String.class, "title",
                        "Optional title for the new session; defaults to a short summary of the prompt.").optional(),
                ToolCallParameters.ParamSpec.of(String.class, "agent",
                        "Optional session role name for the new session; omit for a normal full-capability worker.").optional(),
                ToolCallParameters.ParamSpec.of(Boolean.class, "deliver_result",
                        "Send the worker's final answer for this turn back to the user's original channel "
                                + "when this session has a channel origin. Defaults to true.")
                        .optional()
        ));
        builder.needAuth(Boolean.FALSE);
        builder.directReturn(Boolean.FALSE);
        builder.llmVisible(Boolean.TRUE);
        builder.discoverable(Boolean.FALSE);
        var tool = new StartSessionTool(registry);
        builder.build(tool);
        return tool;
    }

    private static String defaultTitle(String prompt) {
        var oneLine = prompt.replaceAll("\\s+", " ").trim();
        if (oneLine.length() > TITLE_MAX_CHARS) {
            oneLine = oneLine.substring(0, TITLE_MAX_CHARS) + "…";
        }
        return "[task] " + oneLine;
    }

    private final EngineSessionRegistry registry;

    private StartSessionTool(EngineSessionRegistry registry) {
        this.registry = registry;
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return ToolCallResult.failed(TOOL_NAME + " requires execution context");
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        if (context == null) return ToolCallResult.failed(TOOL_NAME + " requires execution context");
        Map<String, Object> args;
        try {
            args = parseArguments(arguments);
        } catch (Exception e) {
            return ToolCallResult.failed("Failed to parse start_session arguments: " + e.getMessage());
        }
        var prompt = getStringValue(args, "prompt");
        if (prompt == null || prompt.isBlank()) return ToolCallResult.failed("prompt is required");
        var title = getStringValue(args, "title");
        if (title == null || title.isBlank()) title = defaultTitle(prompt);
        var agent = getStringValue(args, "agent");
        if (agent != null && agent.isBlank()) agent = null;
        var deliverResult = !Boolean.FALSE.equals(args.get("deliver_result"));

        String sessionId;
        try {
            var createParams = Params.object();
            createParams.put("title", title);
            if (agent != null) createParams.put("agent", agent);
            sessionId = registry.create(createParams).path("sessionId").asText("");
        } catch (RuntimeException e) {
            return ToolCallResult.failed(SessionToolSupport.errorText(e));
        }
        if (sessionId.isBlank()) return ToolCallResult.failed("start_session could not create a session");

        var turnId = UUID.randomUUID().toString();
        SendSessionMessageTool.Forwarded forwarded;
        try {
            var target = registry.find(sessionId);
            if (target == null) {
                deleteSession(sessionId);
                return ToolCallResult.failed("start_session created a session that could not be opened: " + sessionId);
            }
            forwarded = EngineSessionMessageForwarder.enqueue(target, prompt, turnId);
        } catch (RuntimeException e) {
            deleteSession(sessionId);
            return ToolCallResult.failed(SessionToolSupport.errorText(e));
        }

        var text = String.format(
                "Started session %s.%nstatus: %s%nqueued: %s%nturn_id: %s%ntask_run_ref: %s",
                forwarded.sessionId(), forwarded.status(), forwarded.queued(), forwarded.turnId(),
                forwarded.taskRunRef() == null ? "" : forwarded.taskRunRef());
        if (deliverResult) {
            text += "\nresult_delivery: " + SessionToolSupport.registerResultDelivery(
                    registry, context, sessionId, turnId, title, forwarded.taskRunRef());
        }
        return ToolCallResult.completed(text);
    }

    private void deleteSession(String sessionId) {
        try {
            var params = Params.object();
            params.putArray("sessionIds").add(sessionId);
            registry.delete(params);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to clean up session {} after start_session failure: {}", sessionId, e.getMessage());
        }
    }

    private static final class Builder extends ToolCall.Builder<Builder, StartSessionTool> {
        @Override
        protected Builder self() {
            return this;
        }
    }
}
