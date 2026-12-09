package ai.core.server.rbac;

import java.util.List;

/**
 * RBAC action permission codes (catalog defined in docs/cn/design-rbac-permission.md).
 * Convention: {@code <domain>.<action>}; {@code manage} implies {@code view}.
 *
 * @author stephen
 */
public final class PermissionCodes {
    public static final String DASHBOARD_VIEW = "dashboard.view";
    public static final String CHAT_USE = "chat.use";
    public static final String TRACE_VIEW = "trace.view";

    public static final String AGENT_VIEW = "agent.view";
    public static final String AGENT_MANAGE = "agent.manage";
    // Publish-quality rule administration: a platform governance surface, not implied by agent.manage.
    // The controller annotation is only the first check; the service also requires a human admin.
    public static final String AGENT_QUALITY_MANAGE = "agent.quality.manage";
    public static final String WORKFLOW_VIEW = "workflow.view";
    public static final String WORKFLOW_MANAGE = "workflow.manage";
    public static final String PROMPT_VIEW = "prompt.view";
    public static final String PROMPT_MANAGE = "prompt.manage";
    public static final String TRIGGER_VIEW = "trigger.view";
    public static final String TRIGGER_MANAGE = "trigger.manage";
    public static final String TASK_VIEW = "task.view";

    public static final String TOOL_VIEW = "tool.view";
    public static final String MCP_VIEW = "mcp.view";
    public static final String MCP_MANAGE = "mcp.manage";
    // MCP Hub catalog search + tool execution. Independent from mcp.view (no config exposure);
    // mcp.manage implies mcp.call. P0 grants it to admin only — decide later whether default
    // `user` roles may execute registered MCP tools (they can have side effects).
    public static final String MCP_CALL = "mcp.call";
    public static final String APITOOL_VIEW = "apitool.view";
    public static final String APITOOL_MANAGE = "apitool.manage";
    // API-Tool Hub catalog search + operation execution (incl. /api/api-tools/mcp tools/list|call).
    // Independent from apitool.manage (schema/admin surface); apitool.manage implies apitool.call.
    // Default `user` role holds it — authenticated users already reach every API tool through
    // /api/api-tools/mcp and agent-mounted api-app refs; the Hub makes those calls auditable
    // and scopeable per app (api-app whitelist) instead of widening access.
    public static final String APITOOL_CALL = "apitool.call";
    public static final String SKILL_VIEW = "skill.view";
    public static final String SKILL_MANAGE = "skill.manage";
    // Desktop plugin registry: discovery is readable by signed-in users; publishing a package is
    // admin-only until the enterprise allow-list / provenance story is in place.
    public static final String PLUGIN_VIEW = "plugin.view";
    public static final String PLUGIN_MANAGE = "plugin.manage";
    public static final String DATASET_VIEW = "dataset.view";
    public static final String DATASET_MANAGE = "dataset.manage";
    public static final String REPORT_VIEW = "report.view";
    public static final String REPORT_MANAGE = "report.manage";
    public static final String PROJECT_VIEW = "project.view";
    public static final String PROJECT_MANAGE = "project.manage";
    public static final String EXPERIMENT_VIEW = "experiment.view";
    public static final String EXPERIMENT_REPLAY = "experiment.replay";
    // Offline Agent evaluation. The first release is a human-admin pilot: the codes are in the
    // catalog but not granted to the default user role, so ordinary authors need an explicit grant.
    public static final String EVALUATION_VIEW = "evaluation.view";
    public static final String EVALUATION_MANAGE = "evaluation.manage";
    public static final String EVALUATION_RUN = "evaluation.run";
    public static final String EVALUATION_ORACLE_VIEW = "evaluation.oracle.view";
    public static final String EVALUATION_EXPORT = "evaluation.export";
    // Media model comparison on the Generations page: each run is a real, billed image generation,
    // so it is not implied by trace.view (which every default `user` already holds).
    public static final String MEDIA_COMPARE = "media.compare";
    // Agent version comparison (online A/B): every tester turn runs two billed agent executions, so
    // the management surface is not implied by agent.manage; grant it via the Roles UI when needed.
    // Participant actions (open a pair, vote) only need chat.use.
    public static final String AGENT_COMPARE = "agent.compare";
    public static final String NOTIFICATION_VIEW = "notification.view";

    // gateway.view = read-only gateway model catalog (no keys), for model pickers such as the
    // agent editor; gateway.manage = provider/model configuration including secrets.
    public static final String GATEWAY_VIEW = "gateway.view";
    public static final String GATEWAY_MANAGE = "gateway.manage";
    public static final String SYSTEM_MANAGE = "system.manage";
    public static final String SANDBOX_SNAPSHOT_MANAGE = "sandbox.snapshot.manage";
    public static final String COSTALERT_MANAGE = "costalert.manage";
    public static final String USER_MANAGE = "user.manage";
    public static final String ANALYTICS_VIEW = "analytics.view";
    public static final String RBAC_MANAGE = "rbac.manage";
    // Cloning a real person's voice is a high-risk, billed capability: creating/deleting voice profiles
    // and reading the consent statement are not implied by chat.use. Listing, showing and synthesizing
    // with an already created profile only need chat.use.
    public static final String SPEECH_VOICE_MANAGE = "speech.voice.manage";
    public static final String KNOWLEDGE_VIEW = "knowledge.view";
    public static final String KNOWLEDGE_MANAGE = "knowledge.manage";

    /** Complete catalog, used for role config validation and admin UI checkboxes. */
    public static final List<String> ALL = List.of(
            DASHBOARD_VIEW, CHAT_USE, TRACE_VIEW,
            AGENT_VIEW, AGENT_MANAGE, AGENT_QUALITY_MANAGE,
            WORKFLOW_VIEW, WORKFLOW_MANAGE,
            PROMPT_VIEW, PROMPT_MANAGE,
            TRIGGER_VIEW, TRIGGER_MANAGE,
            TASK_VIEW,
            TOOL_VIEW, MCP_VIEW, MCP_MANAGE, MCP_CALL,
            APITOOL_VIEW, APITOOL_MANAGE, APITOOL_CALL,
            SKILL_VIEW, SKILL_MANAGE,
            PLUGIN_VIEW, PLUGIN_MANAGE,
            DATASET_VIEW, DATASET_MANAGE,
            REPORT_VIEW, REPORT_MANAGE,
            PROJECT_VIEW, PROJECT_MANAGE,
            EXPERIMENT_VIEW, EXPERIMENT_REPLAY, MEDIA_COMPARE, AGENT_COMPARE, NOTIFICATION_VIEW,
            EVALUATION_VIEW, EVALUATION_MANAGE, EVALUATION_RUN, EVALUATION_ORACLE_VIEW, EVALUATION_EXPORT,
            GATEWAY_VIEW, GATEWAY_MANAGE, SYSTEM_MANAGE, SANDBOX_SNAPSHOT_MANAGE, COSTALERT_MANAGE,
            USER_MANAGE, ANALYTICS_VIEW, RBAC_MANAGE, SPEECH_VOICE_MANAGE,
            KNOWLEDGE_VIEW, KNOWLEDGE_MANAGE);

    private PermissionCodes() {
    }
}
