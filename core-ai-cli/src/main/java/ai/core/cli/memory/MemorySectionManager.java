package ai.core.cli.memory;

import ai.core.agent.Agent;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles memory section reloading in the agent's system prompt.
 *
 * <p>The old two-phase extraction (LLM extract → agent write) is replaced by
 * {@link MemoryTriggerService} which runs T1/T3 extraction agents.
 */
public final class MemorySectionManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(MemorySectionManager.class);

    private static final Pattern MEMORIES_SECTION = Pattern.compile("(?s)<memories>.*?</memories>");

    static String fingerprint(String content) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    /**
     * Reload the {@code <memories>} section in the agent's system prompt and first message.
     * Called after T1/T3 extraction agents complete, or on session resume / compression.
     */
    public static void reloadAgentMemorySection(Agent agent, MdMemoryProvider memoryProvider) {
        applyAgentMemorySection(agent, memoryProvider.load());
    }

    public static void applyAgentMemorySection(Agent agent, String content) {
        String replacement = memoriesBlock(content);
        // the memories section is injected as a prompt section, so it lives in the literal appendix
        String current = agent.getSystemPromptAppendix();
        if (current != null) {
            agent.setSystemPromptAppendix(replaceMemoriesSection(current, replacement));
        }
        if (!agent.getMessages().isEmpty()) {
            updateSystemMessage(agent.getMessages(), replacement);
        }
        LOGGER.debug("Memory section reloaded in system prompt");
    }

    static String memoriesBlock(String content) {
        return "<memories>\n" + (content.isBlank() ? "(empty)" : content) + "\n</memories>";
    }

    /**
     * The memories section already sent in the system message, or {@code null} when the session has no
     * system message yet (a brand-new session builds it from the current appendix) or memory is off.
     */
    static String currentMemoriesSection(Agent agent) {
        if (agent.getMessages().isEmpty()) return null;
        var first = agent.getMessages().getFirst();
        if (first.role != RoleType.SYSTEM || first.content == null || first.content.isEmpty()) return null;
        String text = first.content.getFirst().text;
        if (text == null) return null;
        var matcher = MEMORIES_SECTION.matcher(text);
        return matcher.find() ? matcher.group() : null;
    }

    // memory content is user data and may contain '$' (e.g. mongo operators), which would otherwise
    // be parsed as a group reference by the replacement string
    static String replaceMemoriesSection(String text, String replacement) {
        return MEMORIES_SECTION.matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
    }

    private static void updateSystemMessage(List<Message> messages, String replacement) {
        var systemMsg = messages.getFirst();
        if (systemMsg.content == null || systemMsg.content.isEmpty()) return;
        String text = systemMsg.content.getFirst().text;
        if (text == null) return;
        systemMsg.content = List.of(Content.of(replaceMemoriesSection(text, replacement)));
    }

    private MemorySectionManager() { /* static utility */ }
}
