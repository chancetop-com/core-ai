package ai.core.cli.agent;

import ai.core.cli.auth.AuthConfig;
import ai.core.cli.decision.DecisionSupport;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviders;
import ai.core.skill.SkillConfig;
import ai.core.skill.SkillToolProvider;
import ai.core.tool.ToolCall;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class CliAgentVideoUnderstandingTest {
    @Test
    void aLoginIsRequiredBecauseTheServerOwnsTheFileCache() {
        assertNull(CliAgent.videoUnderstandingTool(null));
        assertNull(CliAgent.videoUnderstandingTool(new AuthConfig("https://hub", null, null, null, null, null, true, false)));
    }

    @Test
    void aLoggedInSessionGetsTheToolWithTheLocalPathHint() {
        var tool = CliAgent.videoUnderstandingTool(loggedIn());

        assertEquals("understand_video", tool.getName());
        assertTrue(tool.getDescription().contains("local video file path"),
                "a CLI or desktop turn hands the video over as a file reference, so the path form must be advertised");
        assertTrue(tool.getParameters().stream().anyMatch(parameter -> "attachment_reference_id".equals(parameter.getName())));
        assertTrue(tool.getParameters().stream().anyMatch(parameter -> "question".equals(parameter.getName())));
    }

    @Test
    void theSessionRegistryMountsTheToolOnlyWhenLoggedIn() {
        assertTrue(registry(loggedIn()).contains("understand_video"));
        assertFalse(registry(null).contains("understand_video"));
    }

    private Set<String> registry(AuthConfig auth) {
        return CliAgent.buildToolRegistry(config(), auth, DecisionSupport.EMPTY, skillProvider())
                .getToolCalls().stream().map(ToolCall::getName).collect(Collectors.toSet());
    }

    private SkillToolProvider skillProvider() {
        return new SkillToolProvider(SkillConfig.builder().build(), ".");
    }

    private AuthConfig loggedIn() {
        return new AuthConfig("https://hub.example.com", "key", "user-1", "stephen", "user", null, true, false);
    }

    private CliAgent.Config config() {
        var llmProvider = mock(LLMProvider.class);
        var providers = mock(LLMProviders.class);
        when(providers.getDefaultProvider()).thenReturn(llmProvider);
        return new CliAgent.Config(providers, null, 0, null, Path.of("."), null, false, false, false, false,
                "session-1", List.of(), List.of(), Map.of(), false, null, null, null,
                null, null, null, null, null, "cli", List.of(), null, null, Set.of(), null, null);
    }
}
