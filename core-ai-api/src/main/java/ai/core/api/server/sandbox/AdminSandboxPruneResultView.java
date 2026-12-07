package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class AdminSandboxPruneResultView {
    @Property(name = "dryRun")
    public Boolean dryRun;

    @Property(name = "orphanResources")
    public List<String> orphanResources;

    @Property(name = "danglingBindingSessions")
    public List<String> danglingBindingSessions;

    @Property(name = "deletedCount")
    public Integer deletedCount;
}
