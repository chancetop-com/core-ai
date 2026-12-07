package ai.core.server;

import ai.core.sandbox.SandboxConfig;
import ai.core.sandbox.SandboxProvider;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.file.FileService;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.sandbox.PgSandboxBindingStore;
import ai.core.server.sandbox.SandboxBindingStore;
import ai.core.server.sandbox.SandboxManager;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.sandbox.SandboxServiceDependencies;
import ai.core.server.sandbox.TokenResolver;
import ai.core.server.sandbox.admin.AdminSandboxReconciler;
import ai.core.server.sandbox.admin.AdminSandboxService;
import ai.core.server.sandbox.admin.PgSandboxEventStore;
import ai.core.server.sandbox.admin.SandboxDiagnosticAuditor;
import ai.core.server.sandbox.admin.SandboxEventRecorder;
import ai.core.server.sandbox.admin.SandboxEventStore;
import ai.core.server.sandbox.admin.SandboxHealthProbe;
import ai.core.server.sandbox.agentsandbox.AgentSandboxApiVersion;
import ai.core.server.sandbox.agentsandbox.AgentSandboxClient;
import ai.core.server.sandbox.agentsandbox.AgentSandboxExtensionsClient;
import ai.core.server.sandbox.agentsandbox.AgentSandboxProvider;
import ai.core.server.sandbox.agentsandbox.AgentSandboxProviderConfig;
import ai.core.server.sandbox.agentsandbox.SandboxPodPlacement;
import ai.core.server.sandbox.docker.DockerSandboxProvider;
import ai.core.server.sandbox.kubernetes.KubernetesClient;
import ai.core.server.sandbox.kubernetes.KubernetesSandboxProvider;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import ai.core.server.sandboxhub.SessionTokenService;
import ai.core.server.settings.SandboxAttachmentLimit;
import ai.core.server.settings.SystemSettingsService;
import core.framework.module.Module;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * @author stephen
 */
class SandboxModule extends Module {

    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxModule.class);
    private static final String DOCKER_SERVER_HOST = "host.docker.internal";
    private static final String KUBERNETES_SERVER_HOST = "core-ai-server";

    SandboxService sandboxService;

    @Override
    protected void initialize() {
        var sessionTokenService = bindSessionTokens();
        var providerName = property("sys.sandbox.provider").orElse(null);
        // declared in sys.properties so env/-D overrides work; touched before branching (core-ng fails on declared-but-unread)
        property("sys.sandbox.docker.socket");
        property("sys.sandbox.docker.workspace.base");
        property("sys.sandbox.server.url");
        property("sys.sandbox.attachments.maxBytes");
        property("sys.sandbox.agentSandbox.apiVersion");
        property("sys.sandbox.timeout");
        var bindings = bindingStore();
        if (providerName == null || providerName.isBlank()) {
            bindSandboxService(new SandboxService(bean(SandboxSnapshotService.class),
                    bean(ObjectStorageServiceResolver.class), bean(FileService.class),
                    bean(SessionAttachmentRefRepository.class), bindings), sessionTokenService, bindings, "disabled");
            return;
        }

        var defaultConfig = resolveDefaultConfig();
        SandboxProvider provider;
        String serverUrlFromSandbox;
        if ("kubernetes".equalsIgnoreCase(providerName)) {
            provider = createKubernetesSandboxProvider(defaultConfig);
            serverUrlFromSandbox = resolveServerUrlFromSandbox(KUBERNETES_SERVER_HOST);
        } else if ("agent-sandbox".equalsIgnoreCase(providerName)) {
            provider = createAgentSandboxProvider();
            serverUrlFromSandbox = resolveServerUrlFromSandbox(KUBERNETES_SERVER_HOST);
        } else if ("docker".equalsIgnoreCase(providerName)) {
            var dockerSocket = property("sys.sandbox.docker.socket").orElse("unix:///var/run/docker.sock");
            var workspaceBase = Path.of(property("sys.sandbox.docker.workspace.base").orElse("/tmp/workspaces"));
            if (!dockerSocket.startsWith("tcp://"))
                LOGGER.warn("sys.sandbox.docker.socket={} is not a tcp:// endpoint; the docker provider will talk to localhost:2375 — inside a container that is the container itself", dockerSocket);
            provider = new DockerSandboxProvider(dockerSocket, workspaceBase, null);
            serverUrlFromSandbox = resolveServerUrlFromSandbox(DOCKER_SERVER_HOST);
        } else {
            bindSandboxService(new SandboxService(bean(SandboxSnapshotService.class),
                    bean(ObjectStorageServiceResolver.class), bean(FileService.class),
                    bean(SessionAttachmentRefRepository.class), bindings), sessionTokenService, bindings, "disabled");
            return;
        }
        bindSandboxService(new SandboxService(provider, defaultConfig, serverUrlFromSandbox,
                new SandboxServiceDependencies(bean(SandboxSnapshotService.class),
                        bean(ObjectStorageServiceResolver.class), bean(FileService.class),
                        bean(SessionAttachmentRefRepository.class), bindings)), sessionTokenService, bindings, providerName);

        onShutdown(sandboxService::shutdown);
    }

    private void bindSandboxService(SandboxService service, SessionTokenService sessionTokenService,
                                    SandboxBindingStore bindings, String providerType) {
        sandboxService = service;
        configureAttachmentLimit(service);
        configureBackgroundTasks(service);
        bind(service);
        var manager = bindSandboxManager(service);
        service.sessionTokens(sessionTokenService);
        bindAdminObservability(manager, bindings, providerType);
    }

    private void bindAdminObservability(SandboxManager manager, SandboxBindingStore bindings, String providerType) {
        var eventStore = bind(SandboxEventStore.class, bind(PgSandboxEventStore.class));
        var recorder = bind(new SandboxEventRecorder(eventStore, providerType));
        var auditor = bind(new SandboxDiagnosticAuditor(recorder, manager.provider()));
        manager.auditor = auditor;
        if (manager.provider() instanceof AgentSandboxProvider agentProvider) {
            agentProvider.auditor(auditor);
        }
        var snapshotService = bean(SandboxSnapshotService.class);
        snapshotService.auditor = auditor;
        var healthProbe = bind(new SandboxHealthProbe());
        var reconciler = bind(new AdminSandboxReconciler(manager, bindings, snapshotService, eventStore, healthProbe));
        bind(new AdminSandboxService(manager, bindings, snapshotService, eventStore, auditor, reconciler));
    }

    private void configureBackgroundTasks(SandboxService service) {
        service.backgroundTasksEnabled = "true".equalsIgnoreCase(property("sys.tasks.background.enabled").orElse("false"));
        service.backgroundOutputMaxBytes = longProperty("sys.tasks.background.outputMaxBytes", 1024 * 1024);
        ai.core.session.BackgroundTaskManager.configureMaxTasks(intProperty("sys.tasks.background.maxPerSession", 5));
        ai.core.server.workspace.WorkspaceTaskOutputs.retentionDays(
                intProperty("sys.tasks.background.outputRetentionDays", 7));
    }

    private int intProperty(String key, int defaultValue) {
        var value = property(key).orElse(null);
        return value == null ? defaultValue : Integer.parseInt(value.trim());
    }

    private long longProperty(String key, long defaultValue) {
        var value = property(key).orElse(null);
        return value == null ? defaultValue : Long.parseLong(value.trim());
    }

    /**
     * The manager is bound on its own so the runtime stats endpoint and the quota wiring can reach it;
     * a deployment without a sandbox provider gets an empty manager, which keeps those dependencies
     * satisfiable and reports zero sandboxes (which is the truth there).
     */
    private SandboxManager bindSandboxManager(SandboxService service) {
        var manager = service.sandboxManager();
        return bind(manager != null ? manager : new SandboxManager(null));
    }

    private SandboxBindingStore bindingStore() {
        return bind(new PgSandboxBindingStore());
    }

    // Both sides read the SAME property value as raw UTF-8 bytes -- the Go runtime's hub proxy
    // replays whatever this server minted, so no hex decoding is allowed here. An empty secret
    // disables the sandbox hub entirely (SessionTokenService treats it as "not configured").
    private SessionTokenService bindSessionTokens() {
        var service = new SessionTokenService();
        service.secret = parseSecret(property("sys.sandbox.sessionToken.secret").orElse(""));
        service.previousSecret = parseSecret(property("sys.sandbox.sessionToken.secret.previous").orElse(""));
        return bind(service);
    }

    private byte[] parseSecret(String raw) {
        return raw == null || raw.isBlank() ? new byte[0] : raw.getBytes(StandardCharsets.UTF_8);
    }

    // Sandbox lifetime in seconds, overridable via SYS_SANDBOX_TIMEOUT; defaults to createDefaultConfig (3900s).
    private SandboxConfig resolveDefaultConfig() {
        var config = SandboxService.createDefaultConfig();
        property("sys.sandbox.timeout")
                .map(String::trim)
                .filter(v -> !v.isEmpty())
                .ifPresent(v -> config.timeoutSeconds = Integer.valueOf(v));
        return config;
    }

    // Deployment fallback for copying chat attachments into a sandbox; the live value comes from
    // Admin → System Configuration (sandbox_attachment_max_bytes) and is read on every staging decision.
    private long attachmentMaxBytes() {
        return property("sys.sandbox.attachments.maxBytes")
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(Long::valueOf)
                .orElse(SandboxAttachmentLimit.DEFAULT_BYTES);
    }

    private void configureAttachmentLimit(SandboxService service) {
        var fallback = attachmentMaxBytes();
        service.attachmentMaxBytes = fallback;
        service.attachmentMaxBytesSupplier = SandboxAttachmentLimit.liveLimit(bean(SystemSettingsService.class), fallback);
    }

    private String resolveNamespace() {
        var configured = property("sys.sandbox.kubernetes.namespace").orElse(null);
        if (configured != null && !configured.isBlank()) return configured;
        try {
            return Files.readString(Path.of("/var/run/secrets/kubernetes.io/serviceaccount/namespace")).trim();
        } catch (Exception e) {
            return "core-ai-sandbox";
        }
    }

    private String resolveServerUrlFromSandbox(String defaultHost) {
        var configured = property("sys.sandbox.server.url").orElse(null);
        if (configured != null && !configured.isBlank()) return trimTrailingSlash(configured.trim());
        return "http://" + defaultHost + ":8080";
    }

    private String trimTrailingSlash(String url) {
        if (url.endsWith("/")) return url.substring(0, url.length() - 1);
        return url;
    }

    private SandboxProvider createKubernetesSandboxProvider(SandboxConfig defaultConfig) {
        var namespace = resolveNamespace();
        var token = property("sys.sandbox.kubernetes.token").orElse(null);
        KubernetesClient kubernetesClient;
        if (token != null && !token.isBlank()) {
            var apiServer = property("sys.sandbox.kubernetes.apiServer").orElse("https://kubernetes.default.svc");
            kubernetesClient = new KubernetesClient(apiServer, token, namespace, 60);
        } else {
            kubernetesClient = KubernetesClient.createInCluster(namespace, 60);
        }
        var useHostPort = "true".equalsIgnoreCase(property("sys.sandbox.kubernetes.hostPort").orElse("false"));
        return new KubernetesSandboxProvider(kubernetesClient, defaultConfig, useHostPort);
    }

    private SandboxProvider createAgentSandboxProvider() {
        var namespace = resolveNamespace();
        var token = property("sys.sandbox.kubernetes.token").orElse(null);
        var apiServer = property("sys.sandbox.kubernetes.apiServer").orElse("https://kubernetes.default.svc");
        TokenResolver tokenResolver = (token != null && !token.isBlank())
                ? TokenResolver.fixed(token)
                : TokenResolver.inCluster();
        var apiVersion = AgentSandboxApiVersion.of(property("sys.sandbox.agentSandbox.apiVersion").orElse("v1alpha1"));
        var client = new AgentSandboxClient(apiServer, namespace, tokenResolver, 120, apiVersion);
        var useHostPort = "true".equalsIgnoreCase(property("sys.sandbox.kubernetes.hostPort").orElse("false"));
        KubernetesClient kubernetesClient = null;
        try {
            if (token != null && !token.isBlank()) {
                kubernetesClient = new KubernetesClient(apiServer, token, namespace, 60);
            } else {
                kubernetesClient = KubernetesClient.createInCluster(namespace, 60);
            }
        } catch (Exception e) {
            LOGGER.warn("failed to create kubernetes client for agent sandbox pod readiness checks, continuing without it", e);
        }
        // Warm pool mode: if template name is configured, use SandboxClaim via extensions API
        var templateName = property("sys.sandbox.agentSandbox.template").orElse("core-ai-sandbox");
        var warmPoolName = property("sys.sandbox.agentSandbox.warmPool").orElse("core-ai-sandbox");
        AgentSandboxExtensionsClient extensionsClient = null;
        if (!templateName.isBlank()) {
            extensionsClient = new AgentSandboxExtensionsClient(apiServer, namespace, tokenResolver, 120);
        }
        var config = new AgentSandboxProviderConfig();
        config.client = client;
        config.apiVersion = apiVersion;
        config.extensionsClient = extensionsClient;
        config.kubernetesClient = kubernetesClient;
        config.useHostPort = useHostPort;
        config.templateName = templateName;
        config.warmPoolName = warmPoolName;
        // direct-CR sandboxes only; the warm-pool template carries its own pod spec (env project)
        config.podPlacement = new SandboxPodPlacement(property("sys.sandbox.priorityClass").orElse(null),
                SandboxPodPlacement.parseNodeSelector(property("sys.sandbox.nodeSelector").orElse(null)));
        return new AgentSandboxProvider(config);
    }
}
