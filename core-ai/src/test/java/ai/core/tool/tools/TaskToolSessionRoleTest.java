package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.agent.profile.AgentProfile;
import ai.core.agent.profile.AgentProfileKind;
import ai.core.agent.profile.AgentProfileProvider;
import ai.core.agent.profile.AgentProfileRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Session roles (e.g. dispatcher) are top-level session profiles; the task tool must not offer them
 * as subagent types.
 *
 * @author stephen
 */
class TaskToolSessionRoleTest {
    @Test
    void sessionRolesAreNotOfferedAsSubagentTypes() {
        var registry = new AgentProfileRegistry();
        registry.addProvider(new AgentProfileProvider() {
            @Override
            public List<AgentProfile> provide() {
                return List.of(
                        new AgentProfile().name("explore").description("explores the codebase").source("test"),
                        new AgentProfile().name("dispatcher").description("dispatches work")
                                .kind(AgentProfileKind.SESSION).tools(List.of("find_sessions")).source("test"));
            }

            @Override
            public int priority() {
                return 100;
            }
        });
        var context = ExecutionContext.builder().sessionId("task-session-role-test").build();
        context.setAgentProfileRegistry(registry);

        var description = TaskTool.builder().build().toTool(context).function.description;

        assertTrue(description.contains("- explore: explores the codebase"));
        assertFalse(description.contains("- dispatcher:"));
    }
}
