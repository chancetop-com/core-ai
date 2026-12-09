package ai.core.api.server.async;

import core.framework.api.json.Property;

/**
 * Target definition kind supported by asynchronous invocations.
 *
 * @author xander
 */
public enum AsyncTargetType {
    @Property(name = "AGENT")
    AGENT,
    @Property(name = "LLM_CALL")
    LLM_CALL
}
