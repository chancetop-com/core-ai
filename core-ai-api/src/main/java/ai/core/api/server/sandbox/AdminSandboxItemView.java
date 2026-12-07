package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

/**
 * @author xander
 */
public class AdminSandboxItemView {
    @Property(name = "sandboxId")
    public String sandboxId;

    @Property(name = "kind")
    public String kind;

    @Property(name = "status")
    public String status;

    @Property(name = "reconciliationState")
    public String reconciliationState;

    @Property(name = "userId")
    public String userId;

    @Property(name = "sessionId")
    public String sessionId;

    @Property(name = "podName")
    public String podName;

    @Property(name = "podPhase")
    public String podPhase;

    @Property(name = "podIp")
    public String podIp;

    @Property(name = "nodeName")
    public String nodeName;

    @Property(name = "restartCount")
    public Integer restartCount;

    @Property(name = "exitCode")
    public Integer exitCode;

    @Property(name = "k8sReason")
    public String k8sReason;

    @Property(name = "failureCode")
    public String failureCode;

    @Property(name = "failureSummary")
    public String failureSummary;

    @Property(name = "memoryUsageBytes")
    public Long memoryUsageBytes;

    @Property(name = "memoryLimitBytes")
    public Long memoryLimitBytes;

    @Property(name = "oomKillCount")
    public Long oomKillCount;

    @Property(name = "runningAsyncTasks")
    public Integer runningAsyncTasks;

    @Property(name = "createdAt")
    public String createdAt;

    @Property(name = "shutdownTime")
    public String shutdownTime;

    @Property(name = "bindingUpdatedAt")
    public String bindingUpdatedAt;

    @Property(name = "latestSnapshotAt")
    public String latestSnapshotAt;

    @Property(name = "latestSnapshotBytes")
    public Long latestSnapshotBytes;

    @Property(name = "latestSnapshotFileCount")
    public Integer latestSnapshotFileCount;

    @Property(name = "trackedLocally")
    public Boolean trackedLocally;

    @Property(name = "turnActive")
    public Boolean turnActive;
}
