package ai.core.server.sandbox.kubernetes;

import core.framework.api.json.Property;

import java.util.List;
import java.util.Map;

/**
 * @author xander
 */
public final class KubernetesPodDetails {
    private KubernetesPodDetails() {
    }

    public static class PodSpec {
        @Property(name = "nodeName")
        public String nodeName;
        @Property(name = "containers")
        public List<ContainerSpec> containers;
    }

    public static class ContainerSpec {
        @Property(name = "name")
        public String name;
        @Property(name = "image")
        public String image;
        @Property(name = "resources")
        public ResourceRequirements resources;
    }

    public static class ResourceRequirements {
        @Property(name = "limits")
        public Map<String, String> limits;
        @Property(name = "requests")
        public Map<String, String> requests;
    }

    public static class ContainerStatus {
        @Property(name = "name")
        public String name;
        @Property(name = "ready")
        public Boolean ready;
        @Property(name = "restartCount")
        public Integer restartCount;
        @Property(name = "image")
        public String image;
        @Property(name = "state")
        public ContainerState state;
        @Property(name = "lastState")
        public ContainerState lastState;
    }

    public static class ContainerState {
        @Property(name = "waiting")
        public WaitingState waiting;
        @Property(name = "terminated")
        public TerminatedState terminated;
    }

    public static class WaitingState {
        @Property(name = "reason")
        public String reason;
        @Property(name = "message")
        public String message;
    }

    public static class TerminatedState {
        @Property(name = "exitCode")
        public Integer exitCode;
        @Property(name = "signal")
        public Integer signal;
        @Property(name = "reason")
        public String reason;
        @Property(name = "message")
        public String message;
        @Property(name = "finishedAt")
        public String finishedAt;
    }

    public static class K8sEventList {
        @Property(name = "items")
        public List<K8sEvent> items;
    }

    public static class K8sEvent {
        @Property(name = "type")
        public String type;
        @Property(name = "reason")
        public String reason;
        @Property(name = "message")
        public String message;
        @Property(name = "count")
        public Integer count;
        @Property(name = "firstTimestamp")
        public String firstTimestamp;
        @Property(name = "lastTimestamp")
        public String lastTimestamp;
        @Property(name = "eventTime")
        public String eventTime;
        @Property(name = "involvedObject")
        public EventObjectRef involvedObject;
    }

    public static class EventObjectRef {
        @Property(name = "kind")
        public String kind;
        @Property(name = "name")
        public String name;
    }
}
