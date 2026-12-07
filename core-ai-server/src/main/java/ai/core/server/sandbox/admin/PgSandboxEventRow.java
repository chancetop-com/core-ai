package ai.core.server.sandbox.admin;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class PgSandboxEventRow {
    @Column(name = "id")
    public String id;

    @Column(name = "sandbox_id")
    public String sandboxId;

    @Column(name = "session_id")
    public String sessionId;

    @Column(name = "user_id")
    public String userId;

    @Column(name = "provider_type")
    public String providerType;

    @Column(name = "sandbox_kind")
    public String sandboxKind;

    @Column(name = "event_type")
    public String eventType;

    @Column(name = "severity")
    public String severity;

    @Column(name = "failure_code")
    public String failureCode;

    @Column(name = "summary")
    public String summary;

    @Column(name = "pod_name")
    public String podName;

    @Column(name = "pod_phase")
    public String podPhase;

    @Column(name = "exit_code")
    public Integer exitCode;

    @Column(name = "restart_count")
    public Integer restartCount;

    @Column(name = "k8s_reason")
    public String k8sReason;

    @Column(name = "server_pod")
    public String serverPod;

    @Column(name = "actor_user_id")
    public String actorUserId;

    @Column(name = "detail_json")
    public String detailJson;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;
}
