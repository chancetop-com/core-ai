package ai.core.cli.acp;

import ai.core.llm.LLMProviders;
import ai.core.session.TurnPersistence;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Answers what the user types in the editor: runs a slash command or a turn of the agent.
 *
 * @author xander
 */
final class AcpPromptHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(AcpPromptHandler.class);

    private final AcpSlashCommandHandler slashCommands;
    private final LLMProviders providers;

    AcpPromptHandler(AcpSlashCommandHandler slashCommands, LLMProviders providers) {
        this.slashCommands = slashCommands;
        this.providers = providers;
    }

    AcpSchema.PromptResponse handle(AcpSession session, String prompt, SyncPromptContext context) {
        if (prompt.isBlank()) return AcpSchema.PromptResponse.refusal();
        LOGGER.debug("ACP prompt: session={}, prompt={}", session.sessionId(),
                prompt.length() > 80 ? prompt.substring(0, 80) + "..." : prompt);
        return session.prompts().run(() -> answer(session, prompt, context),
                new AcpSchema.PromptResponse(AcpSchema.StopReason.CANCELLED));
    }

    private AcpSchema.PromptResponse answer(AcpSession session, String prompt, SyncPromptContext context) {
        if (prompt.startsWith("/")) {
            var result = slashCommands.handle(prompt, session, providers);
            if (result != null) {
                context.sendUpdate(session.sessionId(),
                        new AcpSchema.AgentMessageChunk("agent_message_chunk", new AcpSchema.TextContent(result)));
                return AcpSchema.PromptResponse.endTurn();
            }
        }
        var thought = new AtomicReference<>(new StringBuilder());
        session.agent().setStreamingCallback(new AcpStreamingCallback(context, session.sessionId(),
                new AtomicReference<>(new StringBuilder()), thought, session.recorder().streaming()));
        session.currentContext().set(context);
        return runTurn(session, prompt, context, thought);
    }

    private AcpSchema.PromptResponse runTurn(AcpSession session, String prompt, SyncPromptContext context,
                                             AtomicReference<StringBuilder> thought) {
        var sessionId = session.sessionId();
        var recorder = session.recorder();
        recorder.beginTurn(prompt);
        try {
            var result = session.stoppable(() -> session.agent().run(prompt));
            recorder.completeTurn(result);
            save(session);
            var untold = thought.getAndSet(null);
            if (untold != null && !untold.isEmpty()) {
                context.sendUpdate(sessionId,
                        new AcpSchema.AgentThoughtChunk("agent_thought_chunk", new AcpSchema.TextContent(untold.toString())));
            }
            LOGGER.debug("ACP prompt completed: session={}, resultLength={}", sessionId, result.length());
            return AcpSchema.PromptResponse.endTurn();
        } catch (Exception e) {
            LOGGER.error("ACP prompt execution failed", e);
            recorder.failTurn(e);
            save(session);
            context.sendMessage("Error: " + e.getMessage());
            return AcpSchema.PromptResponse.endTurn();
        } catch (Error e) {
            recorder.failTurn(e);
            save(session);
            throw e;
        }
    }

    void save(AcpSession session) {
        TurnPersistence.save(session.agent(), session.sessionId(), LOGGER, "ACP prompt");
    }
}
