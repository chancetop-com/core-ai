package ai.core.server.agent;

import ai.core.api.server.agent.AgentDefinitionView;
import ai.core.api.server.agent.CreateAgentRequest;
import ai.core.api.server.agent.ExportAgentResponse;
import ai.core.api.server.agent.ImportAgentResponse;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.skill.SkillService;
import ai.core.server.systemprompt.SystemPromptService;
import core.framework.json.JSON;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentPortServiceTest {
    private static Fixture service() {
        var fixture = new Fixture();
        fixture.port.definitionService = fixture.definitionService;
        fixture.port.skillService = fixture.skillService;
        fixture.port.systemPromptService = fixture.systemPromptService;
        fixture.port.agentDefinitionStore = fixture.store;
        return fixture;
    }

    private static SkillDefinition skill(String id, String namespace, String name) {
        var skill = new SkillDefinition();
        skill.id = id;
        skill.namespace = namespace;
        skill.name = name;
        skill.qualifiedName = namespace + "/" + name;
        return skill;
    }

    private static AgentSandboxConfig fullSandboxConfig() {
        var sandbox = new AgentSandboxConfig();
        sandbox.enabled = Boolean.TRUE;
        sandbox.image = "chancetop/core-ai-sandbox-dev:1.0.61-dev.1";
        sandbox.memoryLimitMb = 8192;
        sandbox.cpuLimitMillicores = 4000;
        sandbox.timeoutSeconds = 3600;
        sandbox.networkEnabled = Boolean.TRUE;
        sandbox.gitRepoUrl = "https://github.com/chancetop-com/core-ai.git";
        sandbox.gitBranch = "master";
        sandbox.tmpSizeLimit = "2Gi";
        sandbox.maxAsyncTasks = 10;
        sandbox.environmentVariables = Map.of("AUTODEV_REPO_SLUG", "chancetop-com/core-ai");
        sandbox.workspaceEnabled = Boolean.TRUE;
        sandbox.workspaceSizeGb = 48;
        sandbox.workspaceProfile = "workspace-build";
        sandbox.workspaceBootstrapScript = "#!/usr/bin/env bash\necho bootstrap\n";
        sandbox.workspaceStartScript = "#!/usr/bin/env bash\necho start\n";
        sandbox.workspaceIdleSleepMinutes = 30;
        return sandbox;
    }

    @Test
    void exportPreviewAndImportPreserveHarnessSettingsWithoutResolvedSecrets() {
        var fixture = service();
        var agent = AgentHarnessConfigTest.configured();
        agent.outcomeGuard.resolvedRubricSnapshot = "not-portable";
        when(fixture.definitionService.getEntity("id")).thenReturn(agent);
        var exported = fixture.port.export("id");
        String content = JSON.toJSON(exported);
        assertFalse(content.contains("not-portable"));
        var preview = fixture.port.importAgent(content, null, true, "owner");
        assertEquals(JSON.toJSON(exported.outcomeGuard), JSON.toJSON(preview.config.outcomeGuard));
        when(fixture.definitionService.create(any(), eq("owner"))).thenReturn(new AgentDefinitionView());
        fixture.port.importAgent(content, null, false, "owner");
        var captured = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(fixture.definitionService).create(captured.capture(), eq("owner"));
        var imported = captured.getValue();
        assertEquals(JSON.toJSON(exported.outcomeGuard), JSON.toJSON(imported.outcomeGuard));
        assertTrue(imported.responseSchemaStrict);
        assertTrue(imported.decideFailClosed);
        assertEquals(1000L, imported.budgetConfig.maxTokens);
        assertEquals(8, imported.doomLoopConfig.windowSize);
    }

    @Test
    void parseEnvelopeAcceptsLegacyFileWithoutFormat() {
        ExportAgentResponse envelope = AgentPortService.parseEnvelope("""
            {"name": "legacy", "system_prompt": "hi"}
            """);

        assertEquals("legacy", envelope.name);
        assertEquals("hi", envelope.systemPrompt);
        assertNull(envelope.format);
    }

    @Test
    void exportAndImportPreserveDisplayNameAndLegacyFilesDefaultToNull() {
        var service = service();
        var agent = new AgentDefinition();
        agent.id = "agent-1";
        agent.name = "managed";
        agent.displayName = "智能顾问";
        agent.type = DefinitionType.AGENT;
        when(service.definitionService.getEntity("agent-1")).thenReturn(agent);

        ExportAgentResponse exported = service.port.export("agent-1");
        assertEquals("智能顾问", exported.displayName);

        when(service.definitionService.create(any(), eq("user-1"))).thenReturn(new AgentDefinitionView());
        service.port.importAgent(JSON.toJSON(exported), null, false, "user-1");
        var captor = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(service.definitionService).create(captor.capture(), eq("user-1"));
        assertEquals("智能顾问", captor.getValue().displayName);

        assertNull(AgentPortService.parseEnvelope("""
            {"name": "legacy", "system_prompt": "hi"}
            """).displayName);
        assertEquals("Title", AgentPortService.parseEnvelope("""
            {"name": "legacy", "display_name": "  Title  "}
            """).displayName);
        var error = assertThrows(BadRequestException.class, () -> AgentPortService.parseEnvelope("""
            {"name": "bad", "display_name": "bad\\nname"}
            """));
        assertEquals("INVALID_DISPLAY_NAME", error.errorCode());
    }

    @Test
    void importSuffixesNameWhenGloballyOccupied() {
        var service = service();
        when(service.definitionService.create(any(), eq("user-1"))).thenReturn(new AgentDefinitionView());
        var occupied = new AgentDefinition();
        occupied.id = "other-id";
        occupied.name = "report-bot";
        when(service.store.findNameConflicts(eq("report-bot"), isNull(), eq(true), isNull()))
            .thenReturn(List.of(occupied));
        when(service.store.findNameConflicts(eq("report-bot (1)"), isNull(), eq(true), isNull()))
            .thenReturn(List.of());

        service.port.importAgent("""
            {"name": "report-bot"}
            """, null, false, "user-1");

        var captor = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(service.definitionService).create(captor.capture(), eq("user-1"));
        assertEquals("report-bot (1)", captor.getValue().name);
    }

    @Test
    void parseEnvelopeRejectsUnknownFormat() {
        assertThrows(BadRequestException.class, () -> AgentPortService.parseEnvelope("""
            {"format": "something-else", "name": "x"}
            """));
    }

    @Test
    void parseEnvelopeRejectsMissingName() {
        assertThrows(BadRequestException.class, () -> AgentPortService.parseEnvelope("""
            {"format": "core-ai-agent-export/v1"}
            """));
    }

    @Test
    void exportResolvesManagedSystemPrompt() {
        var service = service();
        var agent = new AgentDefinition();
        agent.id = "agent-1";
        agent.name = "managed";
        agent.type = DefinitionType.AGENT;
        agent.systemPromptId = "prompt-1";
        when(service.definitionService.getEntity("agent-1")).thenReturn(agent);
        when(service.systemPromptService.resolveContent("prompt-1")).thenReturn("resolved prompt");

        ExportAgentResponse envelope = service.port.export("agent-1");

        assertEquals("resolved prompt", envelope.systemPrompt);
        assertEquals("core-ai-agent-export/v1", envelope.format);
    }

    @Test
    void importResolvesSkillByQualifiedName() {
        var service = service();
        var prodSkill = skill("prod-skill", "docs", "pdf-helper");
        when(service.skillService.findOrNull("uat-skill")).thenReturn(null);
        when(service.skillService.findByQualifiedNameOrNull("docs/pdf-helper")).thenReturn(prodSkill);
        when(service.definitionService.create(any(), eq("user-1"))).thenReturn(new AgentDefinitionView());

        ImportAgentResponse response = service.port.importAgent("""
            {"name": "portable", "skills": [{"id": "uat-skill", "qualified_name": "docs/pdf-helper", "name": "pdf-helper"}]}
            """, null, false, "user-1");

        ArgumentCaptor<CreateAgentRequest> captor = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(service.definitionService).create(captor.capture(), eq("user-1"));
        assertEquals(List.of("prod-skill"), captor.getValue().skillIds);
        assertTrue(response.unresolvedReferences.isEmpty());
    }

    @Test
    void importDropsUnavailableSkillAndReportsIt() {
        var service = service();
        when(service.skillService.findOrNull(any())).thenReturn(null);
        when(service.skillService.findByQualifiedNameOrNull(any())).thenReturn(null);
        when(service.definitionService.create(any(), eq("user-1"))).thenReturn(new AgentDefinitionView());

        ImportAgentResponse response = service.port.importAgent("""
            {"name": "portable", "skill_ids": ["uat-skill"]}
            """, null, false, "user-1");

        ArgumentCaptor<CreateAgentRequest> captor = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(service.definitionService).create(captor.capture(), eq("user-1"));
        assertNull(captor.getValue().skillIds);
        assertEquals(1, response.unresolvedReferences.size());
        assertEquals("SKILL", response.unresolvedReferences.get(0).refType);
        assertEquals("uat-skill", response.unresolvedReferences.get(0).refId);
    }

    @Test
    void importKeepsToolsAndScalarConfig() {
        var service = service();
        when(service.definitionService.create(any(), eq("user-1"))).thenReturn(new AgentDefinitionView());

        ImportAgentResponse response = service.port.importAgent("""
            {"name": "portable", "model": "gpt-4.1", "temperature": 0.3,
             "tools": [{"id": "builtin-web-search", "type": "BUILTIN"}], "enable_memory": true}
            """, null, false, "user-1");

        ArgumentCaptor<CreateAgentRequest> captor = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(service.definitionService).create(captor.capture(), eq("user-1"));
        assertEquals("gpt-4.1", captor.getValue().model);
        assertEquals(0.3, captor.getValue().temperature, 0.0001);
        assertTrue(captor.getValue().enableMemory);
        assertEquals(1, captor.getValue().tools.size());
        assertEquals("builtin-web-search", captor.getValue().tools.get(0).id);
        assertEquals("portable", response.config.name);
    }

    @Test
    void previewDoesNotCreateAgent() {
        var service = service();

        ImportAgentResponse response = service.port.importAgent("""
            {"name": "portable", "model": "gpt-4.1"}
            """, null, true, "user-1");

        assertNull(response.agent);
        assertEquals("portable", response.config.name);
        verify(service.definitionService, never()).create(any(), any());
    }

    @Test
    void exportAndImportRoundTripPreservesSandboxConfig() {
        var service = service();
        var agent = new AgentDefinition();
        agent.id = "agent-1";
        agent.name = "Core AI AutoDev";
        agent.type = DefinitionType.AGENT;
        agent.sandboxConfig = fullSandboxConfig();
        when(service.definitionService.getEntity("agent-1")).thenReturn(agent);
        when(service.definitionService.create(any(), eq("user-1"))).thenReturn(new AgentDefinitionView());

        ExportAgentResponse exported = service.port.export("agent-1");
        String envelopeJson = JSON.toJSON(exported);

        ImportAgentResponse imported = service.port.importAgent(envelopeJson, null, false, "user-1");

        ArgumentCaptor<CreateAgentRequest> captor = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(service.definitionService).create(captor.capture(), eq("user-1"));
        var importedSandbox = captor.getValue().sandboxConfig;
        assertNotNull(importedSandbox);
        assertEquals(Boolean.TRUE, importedSandbox.enabled);
        assertEquals("chancetop/core-ai-sandbox-dev:1.0.61-dev.1", importedSandbox.image);
        assertEquals(8192, importedSandbox.memoryLimitMb);
        assertEquals(4000, importedSandbox.cpuLimitMillicores);
        assertEquals(3600, importedSandbox.timeoutSeconds);
        assertEquals(Boolean.TRUE, importedSandbox.networkEnabled);
        assertEquals("https://github.com/chancetop-com/core-ai.git", importedSandbox.gitRepoUrl);
        assertEquals("master", importedSandbox.gitBranch);
        assertEquals("2Gi", importedSandbox.tmpSizeLimit);
        assertEquals(10, importedSandbox.maxAsyncTasks);
        assertEquals(Map.of("AUTODEV_REPO_SLUG", "chancetop-com/core-ai"), importedSandbox.envVars);
        assertEquals(Boolean.TRUE, importedSandbox.workspaceEnabled);
        assertEquals(48, importedSandbox.workspaceSizeGb);
        assertEquals("workspace-build", importedSandbox.workspaceProfile);
        assertEquals("#!/usr/bin/env bash\necho bootstrap\n", importedSandbox.workspaceBootstrapScript);
        assertEquals("#!/usr/bin/env bash\necho start\n", importedSandbox.workspaceStartScript);
        assertEquals(30, importedSandbox.workspaceIdleSleepMinutes);
        assertNotNull(imported.config.sandboxConfig);
        assertEquals("chancetop/core-ai-sandbox-dev:1.0.61-dev.1", imported.config.sandboxConfig.image);
    }

    @Test
    void importWithoutSandboxConfigLeavesSandboxConfigNull() {
        var service = service();
        when(service.definitionService.create(any(), eq("user-1"))).thenReturn(new AgentDefinitionView());

        ImportAgentResponse response = service.port.importAgent("""
            {"format": "core-ai-agent-export/v1", "name": "legacy-no-sandbox", "model": "gpt-5.2"}
            """, null, false, "user-1");

        ArgumentCaptor<CreateAgentRequest> captor = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(service.definitionService).create(captor.capture(), eq("user-1"));
        assertNull(captor.getValue().sandboxConfig);
        assertNull(response.config.sandboxConfig);
    }

    @Test
    void previewIncludesSandboxConfig() {
        var service = service();

        ImportAgentResponse response = service.port.importAgent("""
            {
              "format": "core-ai-agent-export/v1",
              "name": "autodev-preview",
              "sandbox_config": {
                "enabled": true,
                "image": "chancetop/core-ai-sandbox-dev:1.0.61-dev.1",
                "network_enabled": true,
                "workspace_enabled": true,
                "workspace_profile": "workspace-build",
                "workspace_size_gb": 48,
                "workspace_bootstrap_script": "#!/usr/bin/env bash\\necho boot",
                "workspace_start_script": "#!/usr/bin/env bash\\necho start",
                "workspace_idle_sleep_minutes": 30
              }
            }
            """, null, true, "user-1");

        assertNull(response.agent);
        verify(service.definitionService, never()).create(any(), any());
        assertNotNull(response.config.sandboxConfig);
        assertEquals("chancetop/core-ai-sandbox-dev:1.0.61-dev.1", response.config.sandboxConfig.image);
        assertEquals("workspace-build", response.config.sandboxConfig.workspaceProfile);
        assertEquals(48, response.config.sandboxConfig.workspaceSizeGb);
        assertEquals("#!/usr/bin/env bash\necho boot", response.config.sandboxConfig.workspaceBootstrapScript);
        assertEquals("#!/usr/bin/env bash\necho start", response.config.sandboxConfig.workspaceStartScript);
        assertEquals(30, response.config.sandboxConfig.workspaceIdleSleepMinutes);
    }

    @Test
    void exportAndImportRoundTripPreservesSubAgentDispatchIds() {
        var service = service();
        var sub = new AgentDefinition();
        sub.id = "sub-1";
        sub.name = "worker-a";
        sub.userId = "user-1";
        sub.type = DefinitionType.AGENT;
        var parent = new AgentDefinition();
        parent.id = "agent-parent";
        parent.name = "Coordinator";
        parent.type = DefinitionType.AGENT;
        parent.subAgentIds = List.of("sub-1");
        parent.subAgentDispatchIds = List.of("sub-1", "stale-sub");
        when(service.definitionService.getEntity("agent-parent")).thenReturn(parent);
        when(service.store.get("sub-1")).thenReturn(Optional.of(sub));
        when(service.definitionService.create(any(), eq("user-1"))).thenReturn(new AgentDefinitionView());

        ExportAgentResponse exported = service.port.export("agent-parent");
        assertEquals(List.of("sub-1"), exported.subAgentDispatchIds);

        ImportAgentResponse imported = service.port.importAgent(JSON.toJSON(exported), null, false, "user-1");
        assertEquals(List.of("sub-1"), imported.config.subAgentDispatchIds);
        ArgumentCaptor<CreateAgentRequest> captor = ArgumentCaptor.forClass(CreateAgentRequest.class);
        verify(service.definitionService).create(captor.capture(), eq("user-1"));
        assertEquals(List.of("sub-1"), captor.getValue().subAgentDispatchIds);
    }

    private static final class Fixture {
        final AgentPortService port = new AgentPortService();
        final AgentDefinitionService definitionService = mock(AgentDefinitionService.class);
        final SkillService skillService = mock(SkillService.class);
        final SystemPromptService systemPromptService = mock(SystemPromptService.class);
        final AgentDefinitionStore store = mock(AgentDefinitionStore.class);
    }
}
