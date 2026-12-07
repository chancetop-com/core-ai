package ai.core.server.domain;

/**
 * @author stephen
 */
public enum NotificationType {
    PAUSE,
    TERMINATE,
    AGENT_NOTIFICATION,
    AGENT_ATTENTION,
    COST_ALERT,
    GATEWAY_OVERFLOW,
    GATEWAY_AUTH_ERROR,
    GATEWAY_BREAKER_OPEN
}
