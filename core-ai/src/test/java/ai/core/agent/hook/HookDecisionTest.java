package ai.core.agent.hook;

import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for Claude-Code-compatible {@link HookDecision} parsing rules.
 *
 * @author Stephen
 */
class HookDecisionTest {

    @Test
    void parsesJsonAllowWithAdditionalContextAndUpdatedInput() {
        var stdout = """
                {
                  "decision": "allow",
                  "additionalContext": "remember coding guidelines",
                  "updatedInput": {
                    "path": "/safe/file.txt",
                    "dryRun": true
                  }
                }
                """;

        var decision = HookDecision.parse(0, stdout, "", false);

        assertTrue(decision.isAllowed());
        assertFalse(decision.isBlocked());
        assertEquals(0, decision.exitCode());
        assertFalse(decision.timedOut());
        assertNull(decision.reason());
        assertEquals("remember coding guidelines", decision.additionalContext());
        assertNotNull(decision.updatedInputJson());
        var parsed = JsonUtil.toMap(decision.updatedInputJson());
        assertEquals("/safe/file.txt", parsed.get("path"));
        assertEquals(Boolean.TRUE, parsed.get("dryRun"));
    }

    @Test
    void parsesJsonBlockWithReason() {
        var stdout = "{\"decision\":\"block\",\"reason\":\"protected branch\"}";

        var decision = HookDecision.parse(0, stdout, "", false);

        assertTrue(decision.isBlocked());
        assertEquals("protected branch", decision.reason());
        assertEquals(0, decision.exitCode());
    }

    @Test
    void parsesPermissionDecisionDenyAndHookSpecificOutput() {
        var stdout = """
                {
                  "hookSpecificOutput": {
                    "permissionDecision": "deny",
                    "permissionDecisionReason": "write disallowed",
                    "updatedInput": {"path": "/alt.txt"},
                    "systemMessage": "policy enforced"
                  }
                }
                """;

        var decision = HookDecision.parse(0, stdout, "", false);

        assertTrue(decision.isBlocked());
        assertEquals("write disallowed", decision.reason());
        assertEquals("policy enforced", decision.additionalContext());
        assertEquals(Map.of("path", "/alt.txt"), JsonUtil.toMap(decision.updatedInputJson()));
    }

    @Test
    void fallsBackToPlainTextAsAdditionalContext() {
        var decision = HookDecision.parse(0, "  injected plain context\n", "", false);

        assertTrue(decision.isAllowed());
        assertEquals("injected plain context", decision.additionalContext());
        assertNull(decision.updatedInputJson());
        assertNull(decision.reason());
    }

    @Test
    void treatsBlankZeroExitAsEmptyAllow() {
        var decision = HookDecision.parse(0, "   \n  ", "", false);

        assertTrue(decision.isAllowed());
        assertNull(decision.additionalContext());
        assertNull(decision.updatedInputJson());
    }

    @Test
    void treatsExitCodeTwoAsDeterministicBlockUsingStderrThenStdoutThenDefault() {
        var fromStderr = HookDecision.parse(2, "ignored stdout", "  blocked via stderr \n", false);
        assertTrue(fromStderr.isBlocked());
        assertEquals("blocked via stderr", fromStderr.reason());
        assertEquals(2, fromStderr.exitCode());

        var fromStdout = HookDecision.parse(2, "  blocked via stdout \n", "   ", false);
        assertTrue(fromStdout.isBlocked());
        assertEquals("blocked via stdout", fromStdout.reason());

        var fromDefault = HookDecision.parse(2, "", "", false);
        assertTrue(fromDefault.isBlocked());
        assertEquals("blocked by hook", fromDefault.reason());
    }

    @Test
    void failsOpenOnNonTwoNonZeroExitCodeAndTimeout() {
        var failedScript = HookDecision.parse(1, "partial", "syntax error", false);
        assertTrue(failedScript.isAllowed());
        assertFalse(failedScript.timedOut());
        assertEquals(1, failedScript.exitCode());
        assertNull(failedScript.additionalContext());

        var timedOut = HookDecision.parse(-1, "", "", true);
        assertTrue(timedOut.isAllowed());
        assertTrue(timedOut.timedOut());
    }
}
