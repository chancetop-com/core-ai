package ai.core.server.trigger.action;

import ai.core.server.agent.AgentDefinitionStore;

import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.TriggerType;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.run.AgentRunner;
import ai.core.server.skill.SkillService;
import ai.core.server.trigger.domain.Trigger;
import ai.core.server.trigger.filter.EventFilter;
import ai.core.server.util.IdLists;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Runs an agent for a webhook. At the daily spending limit the sender gets SKIPPED and not an error status: senders such as
 * Slack repeat a failed delivery and switch the subscription off. The skipped run tells the owner why nothing ran.
 *
 * @author stephen
 */
public class RunAgentAction implements TriggerAction {
    private static final Logger LOGGER = LoggerFactory.getLogger(RunAgentAction.class);

    @Inject
    AgentDefinitionStore agentDefinitionStore;

    @Inject
    AgentRunner agentRunner;

    @Inject
    SkillService skillService;

    @Inject
    PersonalAssistantService personalAssistantService;

    @Inject
    ApiUserQuotaService apiUserQuotaService;

    @Inject
    AgentRunLifecycleTransitions lifecycleTransitions;

    @Override
    public String type() {
        return "RUN_AGENT";
    }

    @Override
    public TriggerActionResult execute(Trigger trigger, String payload) {
        var agentId = trigger.actionConfig != null ? trigger.actionConfig.get("agent_id") : null;
        if (agentId == null || agentId.isBlank()) {
            LOGGER.warn("trigger {} has no agent_id configured, skipping", trigger.id);
            return TriggerActionResult.skipped();
        }
        var resolvedAgentId = personalAssistantService.resolve(agentId, trigger.userId);

        var storedDefinition = agentDefinitionStore.get(resolvedAgentId)
                .orElse(null);
        if (storedDefinition == null) {
            LOGGER.warn("agent not found for trigger {}, agentId={}", trigger.id, resolvedAgentId);
            return TriggerActionResult.skipped();
        }

        var definition = AgentDependencyAccessPolicy.executableTopLevelAgent(storedDefinition, trigger.userId);
        if (definition.publishedConfig == null) {
            var skillIds = IdLists.clean(definition.skillIds);
            if (!skillIds.isEmpty()) skillService.resolveAccessibleSkills(skillIds, trigger.userId);
        }

        // Apply event filter before running agent to avoid wasting tokens
        var filter = new EventFilter(trigger.actionConfig);
        if (!filter.matches(payload)) {
            LOGGER.info("trigger {} skipped by event filter for agentId={}", trigger.id, agentId);
            return TriggerActionResult.skipped();
        }

        var inputTemplate = trigger.actionConfig != null ? trigger.actionConfig.get("input_template") : null;
        if (inputTemplate == null || inputTemplate.isBlank()) {
            // Fall back to agent's inputTemplate when trigger has no explicit input_template
            // Priority: publishedConfig.inputTemplate > draft inputTemplate
            if (definition.publishedConfig != null && definition.publishedConfig.inputTemplate != null && !definition.publishedConfig.inputTemplate.isBlank()) {
                inputTemplate = definition.publishedConfig.inputTemplate;
            } else {
                inputTemplate = definition.inputTemplate;
            }
        }
        var input = resolveInput(inputTemplate, payload);

        try {
            apiUserQuotaService.checkCostQuota(definition.userId);
        } catch (QuotaExceededException e) {
            LOGGER.warn("trigger {} skipped, {}, agentId={}, userId={}", trigger.id, e.getMessage(), agentId, definition.userId);
            return TriggerActionResult.skipped(recordSkippedRun(definition, input, e.getMessage()));
        }

        Map<String, String> runtimeVariables = null;
        if (trigger.actionConfig != null && trigger.actionConfig.containsKey("variables")) {
            runtimeVariables = new HashMap<>();
        }

        var runId = agentRunner.run(definition, input, TriggerType.WEBHOOK, null, runtimeVariables);
        LOGGER.info("trigger {} triggered agent run, agentId={}, runId={}", trigger.id, agentId, runId);
        return TriggerActionResult.running(runId);
    }

    private String recordSkippedRun(AgentDefinition definition, String input, String reason) {
        var run = new AgentRun();
        run.id = UUID.randomUUID().toString();
        run.agentId = definition.id;
        run.userId = definition.userId;
        run.triggeredBy = TriggerType.WEBHOOK;
        run.input = input;
        run.error = reason;
        run.startedAt = ZonedDateTime.now();
        lifecycleTransitions.insertSkippedInTransaction(run);
        return run.id;
    }

    private String resolveInput(String template, String payload) {
        if (template == null || template.isBlank()) {
            return payload;
        }
        if (template.contains("{{payload}}")) {
            return template.replace("{{payload}}", payload != null ? payload : "");
        }
        return template;
    }
}
