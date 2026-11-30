package ai.core.server.domain;

/**
 * A member (agent or workflow) whose produced artifacts count as reports this project evaluates
 * (e.g. the SEO audit agent). The name is snapshotted at definition time so display survives
 * member removal.
 *
 * @author stephen
 */
public class ProjectReportSource {
    public String type;   // agent | workflow

    public String id;

    public String name;
}
