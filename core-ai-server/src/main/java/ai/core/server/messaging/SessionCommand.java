package ai.core.server.messaging;

import ai.core.api.server.session.ApprovalDecision;
import ai.core.utils.JsonUtil;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public record SessionCommand(CommandType type, String sessionId, String userId, String payload, String requestId) {
    public static final String POD_STREAM_PREFIX = "coreai:commands:pod:";
    public static final String UNOWNED_STREAM = "coreai:commands:unowned";
    public static final String UNOWNED_CONSUMER_GROUP = "cg:unowned";

    static String podStreamKey(String hostname) {
        return POD_STREAM_PREFIX + hostname;
    }

    public static SessionCommand fromMap(Map<String, String> map) {
        var type = CommandType.valueOf(map.get("type"));
        var sessionId = map.get("sessionId");
        var userId = map.get("userId");
        var payload = map.get("payload");
        var requestId = map.get("requestId");
        return new SessionCommand(type, sessionId, userId, payload, requestId);
    }

    public SessionCommand withRequestId(String id) {
        return new SessionCommand(type, sessionId, userId, payload, id);
    }

    public static SessionCommand sendMessage(String sessionId, String userId, String message, Map<String, Object> variables) {
        return sendMessage(sessionId, userId, message, variables, null);
    }

    public static SessionCommand sendMessage(String sessionId, String userId, String message, Map<String, Object> variables, List<Map<String, String>> pendingFiles) {
        return sendMessage(sessionId, userId, message, variables, pendingFiles, null);
    }

    public static SessionCommand sendMessage(String sessionId, String userId, String message, Map<String, Object> variables,
                                             List<Map<String, String>> pendingFiles, List<Map<String, String>> multimodalAttachments) {
        var payloadMap = new HashMap<String, Object>();
        payloadMap.put("message", message);
        payloadMap.put("variables", variables != null ? variables : Map.of());
        if (pendingFiles != null && !pendingFiles.isEmpty()) {
            payloadMap.put("pendingFiles", pendingFiles);
        }
        if (multimodalAttachments != null && !multimodalAttachments.isEmpty()) {
            payloadMap.put("multimodalAttachments", multimodalAttachments);
        }
        var payload = JsonUtil.toJson(payloadMap);
        return new SessionCommand(CommandType.SEND_MESSAGE, sessionId, userId, payload, null);
    }

    /**
     * An inbound channel message. The channel and the platform-side address ride along so the replica that
     * owns the session can refresh its notice block before the turn starts — the live agent whose prompt
     * that block lives in exists only there.
     */
    public static SessionCommand channelSendMessage(String sessionId, String userId, String message, String channelId, String noticeRecipient) {
        return channelSendMessage(sessionId, userId, message, channelId, noticeRecipient, null);
    }

    public static SessionCommand channelSendMessage(String sessionId, String userId, String message, String channelId, String noticeRecipient,
                                                    List<Map<String, String>> multimodalAttachments) {
        var payloadMap = new HashMap<String, Object>();
        payloadMap.put("message", message);
        payloadMap.put("variables", Map.of());
        if (multimodalAttachments != null && !multimodalAttachments.isEmpty()) {
            payloadMap.put("multimodalAttachments", multimodalAttachments);
        }
        if (channelId != null && !channelId.isBlank()) payloadMap.put("channelId", channelId);
        if (noticeRecipient != null && !noticeRecipient.isBlank()) payloadMap.put("noticeRecipient", noticeRecipient);
        return new SessionCommand(CommandType.SEND_MESSAGE, sessionId, userId, JsonUtil.toJson(payloadMap), null);
    }

    /**
     * A finished long-running tool call, addressed to the session that issued it. Travels the same road
     * as a user message so it reaches the owning replica and rebuilds a session that is no longer live.
     */
    public static SessionCommand taskNotification(String sessionId, String userId, String taskId, String toolName, String status, String notificationXml) {
        var payloadMap = new HashMap<String, Object>();
        payloadMap.put("taskId", taskId);
        payloadMap.put("status", status);
        payloadMap.put("notification", notificationXml);
        if (toolName != null) payloadMap.put("tool", toolName);
        return new SessionCommand(CommandType.TASK_NOTIFICATION, sessionId, userId, JsonUtil.toJson(payloadMap), null);
    }

    public static SessionCommand agentEventTrigger(String sessionId, String userId, String deliveryId, Map<String, Object> payloadMap) {
        return new SessionCommand(CommandType.AGENT_EVENT_TRIGGER, sessionId, userId, JsonUtil.toJson(payloadMap), deliveryId);
    }

    public static SessionCommand approveToolCall(String sessionId, String userId, String callId, ApprovalDecision decision) {
        var payload = JsonUtil.toJson(Map.of(
                "callId", callId,
                "decision", decision.name()
        ));
        return new SessionCommand(CommandType.APPROVE_TOOL, sessionId, userId, payload, null);
    }

    public static SessionCommand resumeApproval(String sessionId, String userId, String approvalId, long resumeEpoch) {
        var payload = JsonUtil.toJson(Map.of(
                "approvalId", approvalId,
                "resumeEpoch", resumeEpoch
        ));
        return new SessionCommand(CommandType.RESUME_APPROVAL, sessionId, userId, payload, null);
    }

    public static SessionCommand cancelTurn(String sessionId, String userId) {
        return new SessionCommand(CommandType.CANCEL_TURN, sessionId, userId, "{}", null);
    }

    public static SessionCommand closeSession(String sessionId, String userId) {
        return new SessionCommand(CommandType.CLOSE_SESSION, sessionId, userId, "{}", null);
    }

    // --- RPC command factories (with requestId) ---

    public static SessionCommand loadTools(String sessionId, String userId, String toolsJson, String requestId) {
        return new SessionCommand(CommandType.LOAD_TOOLS, sessionId, userId, toolsJson, requestId);
    }

    public static SessionCommand loadSkills(String sessionId, String userId, String skillIdsJson, String requestId) {
        return new SessionCommand(CommandType.LOAD_SKILLS, sessionId, userId, skillIdsJson, requestId);
    }

    public static SessionCommand unloadSkills(String sessionId, String userId, String skillIdsJson, String requestId) {
        return new SessionCommand(CommandType.UNLOAD_SKILLS, sessionId, userId, skillIdsJson, requestId);
    }

    public static SessionCommand loadSubAgents(String sessionId, String userId, String agentIdsJson, String requestId) {
        return new SessionCommand(CommandType.LOAD_SUB_AGENTS, sessionId, userId, agentIdsJson, requestId);
    }

    public static SessionCommand generateAgentDraft(String sessionId, String userId, String requestId) {
        return new SessionCommand(CommandType.GENERATE_AGENT_DRAFT, sessionId, userId, "{}", requestId);
    }

    public static SessionCommand a2aCancelTask(String sessionId, String userId, String taskId, String requestId) {
        var payload = JsonUtil.toJson(Map.of("taskId", taskId));
        return new SessionCommand(CommandType.A2A_CANCEL_TASK, sessionId, userId, payload, requestId);
    }

    public static SessionCommand a2aStartTask(String sessionId, String userId, String payloadJson, String requestId) {
        return new SessionCommand(CommandType.A2A_START_TASK, sessionId, userId, payloadJson, requestId);
    }

    public static SessionCommand a2aResumeTask(String sessionId, String userId, String messageJson, String requestId) {
        return new SessionCommand(CommandType.A2A_RESUME_TASK, sessionId, userId, messageJson, requestId);
    }

    public static SessionCommand sandboxCatalog(String sessionId, String userId, String requestId) {
        return new SessionCommand(CommandType.SANDBOX_CATALOG, sessionId, userId, "{}", requestId);
    }

    public static SessionCommand sandboxToolCall(String sessionId, String userId, String payloadJson, String requestId) {
        return new SessionCommand(CommandType.SANDBOX_TOOL_CALL, sessionId, userId, payloadJson, requestId);
    }

    public static SessionCommand sandboxToolPoll(String sessionId, String userId, String taskId, String requestId) {
        var payload = JsonUtil.toJson(Map.of("taskId", taskId));
        return new SessionCommand(CommandType.SANDBOX_TOOL_POLL, sessionId, userId, payload, requestId);
    }

    public static SessionCommand cancelInvocation(String invocationId, String runId, String requestId) {
        var payload = JsonUtil.toJson(Map.of("invocationId", invocationId, "runId", runId));
        return new SessionCommand(CommandType.CANCEL_INVOCATION, invocationId, null, payload, requestId);
    }

    // sessionId carries the run id so the RPC is routed to the pod that owns the run
    public static SessionCommand cancelAgentRun(String runId, String requestId) {
        var payload = JsonUtil.toJson(Map.of("runId", runId));
        return new SessionCommand(CommandType.CANCEL_AGENT_RUN, runId, null, payload, requestId);
    }

    public Map<String, String> toStreamMap() {
        var map = new HashMap<String, String>();
        map.put("sessionId", sessionId);
        map.put("userId", userId);
        map.put("type", type.name());
        map.put("payload", payload);
        map.put("timestamp", Instant.now().toString());
        if (requestId != null) {
            map.put("requestId", requestId);
        }
        return map;
    }
}
