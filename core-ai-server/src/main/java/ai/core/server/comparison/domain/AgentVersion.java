package ai.core.server.comparison.domain;

import ai.core.server.domain.AgentPublishedConfig;

import java.time.ZonedDateTime;

/**
 * A saved candidate configuration ("version") of an agent: a full executable config snapshot that can
 * be edited freely, selected as a side of an experiment, and adopted after it wins.
 *
 * @author stephen
 */
public class AgentVersion {
    public String id;

    public String agentId;

    public String agentName;

    public String label;

    public AgentPublishedConfig config;

    public String createdBy;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
