package ai.core.server.agent;

import ai.core.server.domain.AgentDefinition;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Answers whether the editable draft has moved past the published snapshot. Every draft write bumps
 * {@code definitionRevision} through a compare-and-set and every publish freezes the revision it published in
 * the receipt, so a receipt older than the draft means the config that actually runs (scheduled and triggered
 * runs read the published snapshot) no longer matches what the editor shows.
 *
 * @author core-ai
 */
final class AgentPublishDrift {
    static boolean hasUnpublishedChanges(AgentDefinition entity) {
        var receipt = entity.qualityReceipt;
        if (receipt == null || receipt.definitionRevision == null) return false;
        int draft = entity.definitionRevision == null ? 0 : entity.definitionRevision;
        return draft > receipt.definitionRevision;
    }

    /**
     * Draft fields that differ from the published snapshot, in a stable order. An empty result means the
     * revision moved without any compared field changing (for example an edit that was reverted).
     *
     * @param resolvedSystemPrompt content of the draft's managed system prompt; null when the prompt is inline
     *                             or could not be resolved, in which case the prompt is not compared
     */
    static List<String> changedFields(AgentDefinition entity, String resolvedSystemPrompt) {
        var published = entity.publishedConfig;
        if (published == null) return List.of();
        var draft = AgentExecutableConfigFactory.fromEditableDefinition(entity);
        var changed = new ArrayList<String>();
        if (entity.publishedName != null && !Objects.equals(entity.name, entity.publishedName)) changed.add("name");
        if (entity.publishedDescription != null && !Objects.equals(entity.description, entity.publishedDescription)) {
            changed.add("description");
        }
        if (entity.publishedName != null && !Objects.equals(entity.displayName, entity.publishedDisplayName)) {
            changed.add("displayName");
        }
        if (promptComparable(entity, resolvedSystemPrompt)
            && differs(draftPrompt(entity, draft.systemPrompt, resolvedSystemPrompt), published.systemPrompt)) {
            changed.add("systemPrompt");
        }
        if (differs(draft.model, published.model)) changed.add("model");
        if (differs(draft.multiModalModel, published.multiModalModel)) changed.add("multiModalModel");
        if (differs(draft.preferCaptionPath, published.preferCaptionPath)) changed.add("preferCaptionPath");
        if (differs(draft.temperature, published.temperature)) changed.add("temperature");
        if (differs(draft.thinkingEffort, published.thinkingEffort)) changed.add("thinkingEffort");
        if (differs(draft.maxTurns, published.maxTurns)) changed.add("maxTurns");
        if (differs(draft.timeoutSeconds, published.timeoutSeconds)) changed.add("timeoutSeconds");
        if (differsSet(draft.tools, published.tools)) changed.add("tools");
        if (differsSet(draft.skillIds, published.skillIds)) changed.add("skillIds");
        if (differsSet(draft.subAgentIds, published.subAgentIds)) changed.add("subAgentIds");
        if (differsSet(draft.subAgentDispatchIds, published.subAgentDispatchIds)) changed.add("subAgentDispatchIds");
        if (differs(draft.inputTemplate, published.inputTemplate)) changed.add("inputTemplate");
        if (differsMap(draft.variables, published.variables)) changed.add("variables");
        if (differs(draft.responseSchema, published.responseSchema)) changed.add("responseSchema");
        if (differs(draft.responseSchemaStrict, published.responseSchemaStrict)) changed.add("responseSchemaStrict");
        if (differsJson(AgentHarnessConfigMapper.toView(draft.outcomeGuard), AgentHarnessConfigMapper.toView(published.outcomeGuard))) changed.add("outcomeGuard");
        if (differsJson(draft.budgetConfig, published.budgetConfig)) changed.add("budgetConfig");
        if (differsJson(draft.doomLoopConfig, published.doomLoopConfig)) changed.add("doomLoopConfig");
        if (differs(draft.decideFailClosed, published.decideFailClosed)) changed.add("decideFailClosed");
        if (differs(draft.enableMemory, published.enableMemory)) changed.add("enableMemory");
        if (differsJson(draft.sandboxConfig, published.sandboxConfig)) changed.add("sandboxConfig");
        if (differsJsonList(draft.datasetConfig, published.datasetConfig)) changed.add("datasetConfig");
        if (differsJsonList(draft.knowledgeConfig, published.knowledgeConfig)) changed.add("knowledgeConfig");
        return List.copyOf(changed);
    }

    /**
     * A managed prompt is published as its resolved content, so the draft's reference cannot be compared with the
     * snapshot directly; an unresolvable reference is left out instead of reported as a difference.
     */
    private static boolean promptComparable(AgentDefinition entity, String resolvedSystemPrompt) {
        return !managedPrompt(entity) || resolvedSystemPrompt != null;
    }

    private static String draftPrompt(AgentDefinition entity, String inlinePrompt, String resolvedSystemPrompt) {
        return managedPrompt(entity) ? resolvedSystemPrompt : inlinePrompt;
    }

    private static boolean managedPrompt(AgentDefinition entity) {
        return entity.systemPromptId != null && !entity.systemPromptId.isBlank();
    }

    private static boolean differs(Object draft, Object published) {
        if (draft == null && published == null) return false;
        if (draft == null || published == null) return true;
        return !Objects.equals(draft, published);
    }

    private static <T> boolean differsSet(List<T> draft, List<T> published) {
        return !Objects.equals(toSet(draft), toSet(published));
    }

    private static boolean differsMap(Map<String, String> draft, Map<String, String> published) {
        return !Objects.equals(draft == null ? Map.of() : draft, published == null ? Map.of() : published);
    }

    private static boolean differsJson(Object draft, Object published) {
        if (draft == null && published == null) return false;
        if (draft == null || published == null) return true;
        return !JsonUtil.OBJECT_MAPPER.valueToTree(draft).equals(JsonUtil.OBJECT_MAPPER.valueToTree(published));
    }

    private static boolean differsJsonList(List<?> draft, List<?> published) {
        boolean draftEmpty = draft == null || draft.isEmpty();
        boolean publishedEmpty = published == null || published.isEmpty();
        if (draftEmpty || publishedEmpty) return draftEmpty != publishedEmpty;
        return !JsonUtil.toJson(draft).equals(JsonUtil.toJson(published));
    }

    private static <T> Set<T> toSet(List<T> values) {
        return values == null ? Set.of() : new LinkedHashSet<>(values);
    }

    private AgentPublishDrift() {
    }
}
