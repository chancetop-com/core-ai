package ai.core.server.trace.domain;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * @author Xander
 */
public class PromptTemplate {
    public String id;

    public String name;

    public String description;

    public String template;

    public List<String> variables;

    public String model;

    public Map<String, String> modelParameters;

    public Integer version;

    public Integer publishedVersion;

    public PromptStatus status;

    public List<String> tags;

    public String createdBy;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
