package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class AdminSandboxDetailView {
    @Property(name = "sandbox")
    public AdminSandboxItemView sandbox;

    @Property(name = "runtimeVersion")
    public String runtimeVersion;

    @Property(name = "runtimeBound")
    public Boolean runtimeBound;

    @Property(name = "maxAsyncTasks")
    public Integer maxAsyncTasks;

    @Property(name = "workspaceAvailBytes")
    public Long workspaceAvailBytes;

    @Property(name = "tmpAvailBytes")
    public Long tmpAvailBytes;

    @Property(name = "uptimeSeconds")
    public Long uptimeSeconds;

    @Property(name = "containers")
    public List<ContainerView> containers;

    @Property(name = "k8sEvents")
    public List<K8sEventView> k8sEvents;

    @Property(name = "snapshots")
    public List<SnapshotView> snapshots;

    @Property(name = "events")
    public List<AdminSandboxEventView> events;

    public static class ContainerView {
        @Property(name = "name")
        public String name;

        @Property(name = "ready")
        public Boolean ready;

        @Property(name = "restartCount")
        public Integer restartCount;

        @Property(name = "image")
        public String image;

        @Property(name = "waitingReason")
        public String waitingReason;

        @Property(name = "waitingMessage")
        public String waitingMessage;

        @Property(name = "terminatedReason")
        public String terminatedReason;

        @Property(name = "lastTerminatedReason")
        public String lastTerminatedReason;

        @Property(name = "exitCode")
        public Integer exitCode;

        @Property(name = "finishedAt")
        public String finishedAt;

        @Property(name = "terminatedMessage")
        public String terminatedMessage;
    }

    public static class K8sEventView {
        @Property(name = "type")
        public String type;

        @Property(name = "reason")
        public String reason;

        @Property(name = "message")
        public String message;

        @Property(name = "count")
        public Integer count;

        @Property(name = "lastTimestamp")
        public String lastTimestamp;
    }

    public static class SnapshotView {
        @Property(name = "id")
        public String id;

        @Property(name = "epoch")
        public Long epoch;

        @Property(name = "status")
        public String status;

        @Property(name = "sizeBytes")
        public Long sizeBytes;

        @Property(name = "fileCount")
        public Integer fileCount;

        @Property(name = "runtimeVersion")
        public String runtimeVersion;

        @Property(name = "createdAt")
        public String createdAt;

        @Property(name = "expiresAt")
        public String expiresAt;
    }
}
