package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

/**
 * @author xander
 */
public class AdminSandboxEventView {
    @Property(name = "id")
    public String id;

    @Property(name = "sandboxId")
    public String sandboxId;

    @Property(name = "sessionId")
    public String sessionId;

    @Property(name = "userId")
    public String userId;

    @Property(name = "providerType")
    public String providerType;

    @Property(name = "sandboxKind")
    public String sandboxKind;

    @Property(name = "eventType")
    public String eventType;

    @Property(name = "severity")
    public String severity;

    @Property(name = "failureCode")
    public String failureCode;

    @Property(name = "summary")
    public String summary;

    @Property(name = "podName")
    public String podName;

    @Property(name = "podPhase")
    public String podPhase;

    @Property(name = "exitCode")
    public Integer exitCode;

    @Property(name = "restartCount")
    public Integer restartCount;

    @Property(name = "k8sReason")
    public String k8sReason;

    @Property(name = "serverPod")
    public String serverPod;

    @Property(name = "actorUserId")
    public String actorUserId;

    @Property(name = "detailJson")
    public String detailJson;

    @Property(name = "createdAt")
    public String createdAt;
}
