package ai.core.cli.appserver;

import ai.core.api.server.session.ApprovalDecision;
import ai.core.cli.CliAppHelper;
import ai.core.cli.agent.CliAgent;
import ai.core.cli.antigravity.AntigravityChats;
import ai.core.cli.helper.HelperConfigStore;
import ai.core.cli.memory.MemoryTriggerService;
import ai.core.llm.LLMProviderType;
import ai.core.session.InProcessAgentSession;
import ai.core.session.SessionLoad;
import ai.core.session.SessionLoads;
import ai.core.session.SessionLock;
import ai.core.cli.upgrade.VersionUtil;
import ai.core.session.ToolPermissionStore;
import ai.core.session.transcript.CommittedContextLog;
import ai.core.session.transcript.InterruptedTurnRecovery;
import ai.core.session.transcript.LlmContextLogRecorder;
import ai.core.session.transcript.TranscriptMetadata;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.session.transcript.TranscriptStore;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Live engine sessions: creation (agent wiring identical to the CLI REPL minus the terminal),
 * listing / resume / delete, history pagination and the per-session operations the desktop calls.
 *
 * @author stephen
 */
public class EngineSessionRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(EngineSessionRegistry.class);
    private static final NotificationSink NOOP_SINK = (method, params) -> { };
    private static final Function<String, String> NO_INTERACTIVE_USER =
            question -> "(no interactive user is attached to this session; proceed with best judgment)";

    private static RpcException sessionNotFound(String id) {
        return RpcException.business("SESSION_NOT_FOUND", "session not found: " + id, "sessionId", id);
    }

    static List<EngineSession> resolveModelTargets(String sessionId, Map<String, EngineSession> liveSessions,
                                                   Predicate<String> persisted) {
        return SessionLifecycle.resolveModelTargets(sessionId, liveSessions, persisted);
    }

    private final EngineBootstrap bootstrap;
    private final Supplier<NotificationSink> sinkSupplier;
    private final HostRequestBridge hostRequests;
    private final SessionTitleStore titles;
    private final EngineSessionModels models;
    private final SessionAgentStore agents;
    private final AntigravityChats antigravity;
    private final Map<String, EngineSession> sessions = new ConcurrentHashMap<>();
    private final SessionTitleResolver titleResolver;
    private final SessionApprovalMemory approvalMemory = new SessionApprovalMemory();
    private final SessionLifecycle lifecycle;
    private volatile String approvalPolicy = "ask";
    private volatile String clientType = "cli";
    final EngineQuiesce intake = new EngineQuiesce();
    private volatile EngineScheduler scheduler;
    private volatile LocalSdkBroker sdkBroker;

    public EngineSessionRegistry(EngineBootstrap bootstrap, Supplier<NotificationSink> sinkSupplier, HostRequestBridge hostRequests) {
        this.bootstrap = bootstrap;
        this.sinkSupplier = sinkSupplier;
        this.hostRequests = hostRequests;
        this.titles = new SessionTitleStore(bootstrap.sessionsDir);
        this.models = new EngineSessionModels(bootstrap.result.llmProviders, bootstrap.providerStore, bootstrap.sessionsDir);
        this.agents = new SessionAgentStore(bootstrap.sessionsDir);
        this.titleResolver = new SessionTitleResolver(titles, agents, bootstrap.sessionManager, sessions);
        this.antigravity = new AntigravityChats(bootstrap.workspace, bootstrap.sessionsDir, bootstrap.sessionPersistence);
        var sidecars = new SessionSidecars(titles, models, titleResolver, antigravity.sessions(), approvalMemory, agents);
        this.lifecycle = new SessionLifecycle(bootstrap, sessions, sidecars, () -> scheduler, sinkSupplier);
        if (bootstrap.memoryEnabled) {
            MemoryTriggerService.getInstance(bootstrap.workspace).addActivityListener(
                    new MemoryActivityReporter(sessions::values)::publish);
        }
        SessionRetention.retain(bootstrap, titles, models, antigravity.sessions(), agents);
    }

    public void setApprovalPolicy(String policy) {
        this.approvalPolicy = policy;
    }

    /** Trace origin declared by the connected client; sessions built afterwards upload under it. */
    public void setClientType(String clientType) {
        this.clientType = clientType;
    }

    void setScheduler(EngineScheduler scheduler) {
        this.scheduler = scheduler;
    }

    void setSdkBroker(LocalSdkBroker sdkBroker) {
        this.sdkBroker = sdkBroker;
    }

    long activeSessions() {
        return sessions.values().stream().filter(EngineSession::running).count();
    }

    public ObjectNode list(ObjectNode params) {
        return SessionListing.list(bootstrap, titleResolver, sessions, params);
    }

    public ObjectNode create(ObjectNode params) {
        intake.requireIdle("creating a session");
        var title = Params.optionalText(params, "title");
        var requestedConnection = Params.optionalText(params, "connectionId");
        if (requestedConnection == null) requestedConnection = Params.optionalText(params, "provider");
        var requestedModel = Params.optionalText(params, "model");
        var requestedAgent = Params.optionalText(params, "agent");
        if (requestedAgent != null && requestedAgent.isBlank()) requestedAgent = null;
        if (requestedAgent != null) SessionAgentRoles.resolve(requestedAgent);
        for (int attempt = 0; attempt < 3; attempt++) {
            var id = CliAppHelper.defaultSessionId("cli-");
            var acquire = SessionLock.tryAcquire(bootstrap.sessionsDir, id, "engine");
            if (!(acquire instanceof SessionLock.AcquireResult.Acquired acquired)) continue;
            var lock = acquired.lock();
            EngineSession session = null;
            var agentStored = false;
            try {
                if (models.isAntigravity(requestedConnection)) models.pin(id, requestedConnection, requestedModel);
                if (requestedAgent != null) {
                    agents.set(id, requestedAgent);
                    agentStored = true;
                }
                session = build(id, false, lock);
                if (!session.runsOwnAgent() && (requestedConnection != null || requestedModel != null)) {
                    models.pinInitialModel(session, id, requestedConnection, requestedModel);
                }
            } catch (RuntimeException e) {
                if (session != null) session.close();
                else lock.close();
                if (agentStored) agents.remove(id);
                throw e;
            }
            if (sessions.putIfAbsent(id, session) == null) {
                if (title != null) {
                    titles.set(id, title.strip());
                }
                var node = Params.object();
                node.put("sessionId", id);
                if (requestedAgent != null) node.put("agent", requestedAgent);
                return node;
            }
            session.close();
            if (agentStored) agents.remove(id);
        }
        throw RpcException.business("SESSION_ID_EXHAUSTED", "could not allocate a unique session id");
    }

    public ObjectNode resume(ObjectNode params) {
        var id = SessionIds.check(Params.requiredText(params, "sessionId"));
        return resumeSession(id).openState();
    }

    public ObjectNode close(ObjectNode params) {
        return lifecycle.close(params);
    }

    private EngineSession resumeSession(String id) {
        var existing = sessions.get(id);
        if (existing != null) {
            existing.touch();
            return existing;
        }
        if (!bootstrap.sessionPersistence.exists(id)) throw sessionNotFound(id);
        var session = open(id, true);
        var raced = sessions.putIfAbsent(id, session);
        if (raced == null) return session;
        session.close();
        raced.touch();
        return raced;
    }

    private EngineSession open(String id, boolean load) {
        var acquire = SessionLock.tryAcquire(bootstrap.sessionsDir, id, "engine");
        if (acquire instanceof SessionLock.AcquireResult.Busy busy) throw SessionLifecycle.sessionBusy(busy);
        var lock = ((SessionLock.AcquireResult.Acquired) acquire).lock();
        try {
            return build(id, load, lock);
        } catch (RuntimeException e) {
            lock.close();
            throw e;
        }
    }

    void evictIdle() {
        lifecycle.evictIdle();
    }

    public ObjectNode save(ObjectNode params) {
        var session = requireSession(params);
        var node = Params.object();
        node.put("sessionId", session.id());
        node.put("persisted", session.save());
        return node;
    }

    /** Used by the scheduler: rebuild a persisted session quietly, never create a new one. */
    EngineSession resumeQuietly(String sessionId) {
        if (!sessionFileExists(sessionId)) return null;
        try {
            return resumeSession(sessionId);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to resume session quietly, sessionId={}, error={}", sessionId, e.getMessage());
            return null;
        }
    }

    public ObjectNode records(ObjectNode params) {
        return requireSession(params).records(params);
    }

    public ObjectNode recordPayload(ObjectNode params) {
        return requireSession(params).recordPayload(params);
    }

    public ObjectNode history(ObjectNode params) {
        return requireSession(params).history(params);
    }

    public ObjectNode cancel(ObjectNode params) {
        var session = requireSession(params);
        boolean running = session.running();
        session.inProcess().cancelTurn();
        var node = Params.object();
        node.put("cancelled", running);
        return node;
    }

    public ObjectNode approve(ObjectNode params) {
        var session = requireSession(params);
        var callId = Params.requiredText(params, "callId");
        var decisionText = Params.requiredText(params, "decision");
        ApprovalDecision decision;
        try {
            decision = ApprovalDecision.valueOf(decisionText);
        } catch (IllegalArgumentException e) {
            throw RpcException.invalidParams("invalid decision: " + decisionText, e);
        }
        var approvalId = Params.optionalText(params, "approvalId");
        session.approve(callId, decision, approvalId);
        return Params.object();
    }

    public ObjectNode rename(ObjectNode params) {
        var id = SessionIds.check(Params.requiredText(params, "sessionId"));
        if (!sessions.containsKey(id) && !bootstrap.sessionPersistence.exists(id)) {
            throw sessionNotFound(id);
        }
        titles.set(id, Params.requiredText(params, "title").strip());
        titleResolver.invalidate(id);
        var node = Params.object();
        node.put("sessionId", id);
        return node;
    }

    public ObjectNode delete(ObjectNode params) {
        return lifecycle.delete(params);
    }

    public ObjectNode export(ObjectNode params) {
        return requireSession(params).exportMarkdown();
    }

    public ObjectNode stats(ObjectNode params) {
        return requireSession(params).stats();
    }

    public ObjectNode compact(ObjectNode params) {
        bootstrap.requireTrusted("compacting a session");
        return requireSession(params).compact();
    }

    public ObjectNode undo(ObjectNode params) {
        bootstrap.requireTrusted("undoing a turn");
        var undone = requireSession(params).undo();
        antigravity.sessions().remove(Params.requiredText(params, "sessionId"));
        return undone;
    }

    public EngineSession find(String sessionId) {
        return sessionId == null ? null : sessions.get(sessionId);
    }

    HostRequestBridge hostRequests() {
        return hostRequests;
    }

    public EngineSession any() {
        return sessions.values().stream().findFirst().orElse(null);
    }

    /** Applies a model switch to one session (or all unpinned live sessions) and returns the affected ids. */
    public List<String> applyModel(String model, LLMProviderType type, String sessionId) {
        var targets = SessionLifecycle.resolveModelTargets(sessionId, sessions, bootstrap.sessionPersistence::exists);
        return models.applyModel(targets, model, type, sessionId);
    }

    /** Applies a model switch by connection id to one session (or all unpinned live sessions). */
    public List<String> applyModel(String model, String connectionId, String sessionId) {
        var targets = SessionLifecycle.resolveModelTargets(sessionId, sessions, bootstrap.sessionPersistence::exists);
        if (sessionId != null && models.usesAntigravity(sessionId) != models.isAntigravity(connectionId)) {
            return changeAgent(targets, model, connectionId, sessionId);
        }
        return models.applyModel(targets, model, connectionId, sessionId);
    }

    /** Antigravity and core-ai's own agent are built differently, so the chat is closed and read back with the other one. */
    private List<String> changeAgent(List<EngineSession> targets, String model, String connectionId, String sessionId) {
        for (var session : targets) session.prepareAgentChange();
        models.applyModel(List.of(), model, connectionId, sessionId);
        for (var session : targets) {
            sessions.remove(sessionId);
            session.close();
            sessions.put(sessionId, open(sessionId, session.started()));
        }
        return List.of(sessionId);
    }

    /** The per-session model sidecar entry, if the user picked a model for this session. */
    public SessionModelStore.Entry storedModel(String sessionId) {
        return models.stored(sessionId);
    }

    EngineSessionModels.ResolvedConnection resolveStoredConnection(SessionModelStore.Entry entry) {
        return models.resolveStoredConnection(entry);
    }

    public void closeAll() {
        lifecycle.closeAll();
    }

    private EngineSession build(String sessionId, boolean load, SessionLock lock) {
        if (bootstrap.result.llmProviders.isEmpty()) {
            throw RpcException.business("NO_PROVIDER_CONFIGURED",
                    "no LLM provider is configured; add a direct provider in Settings → Model providers "
                            + "(or sign in to core-ai-server) and retry");
        }
        var connection = models.resolveStoredConnection(models.stored(sessionId));
        var runner = connection != null && AntigravityChats.isAntigravity(connection.provider()) ? antigravity.open(sessionId) : null;
        var agent = runner == null ? CliAgent.of(agentConfig(sessionId)) : antigravity.agent(sessionId, runner, connection.provider());
        if (load && agent.hasPersistenceProvider()) {
            switch (SessionLoads.load(bootstrap.sessionPersistence, sessionId)) {
                case SessionLoad.Ok ok -> agent.restore(sessionId, ok.domain());
                case SessionLoad.Missing ignored -> throw sessionNotFound(sessionId);
                case SessionLoad.Corrupt corrupt -> throw RpcException.business("SESSION_CORRUPT",
                        "session file is corrupted: " + sessionId, "reason", corrupt.reason());
                case SessionLoad.NewerVersion newer -> throw RpcException.business("SESSION_NEWER_VERSION",
                        "session was written by a newer core-ai version: " + sessionId,
                        "version", String.valueOf(newer.version()));
                case SessionLoad.IoError error -> throw new RpcException(RpcException.INTERNAL_ERROR,
                        "failed to read session: " + sessionId, null, error.cause());
            }
        }
        var recovered = load && InterruptedTurnRecovery.recover(bootstrap.sessionsDir, sessionId, agent);
        models.applyStored(sessionId, agent);
        var notification = Objects.requireNonNullElse(sinkSupplier.get(), NOOP_SINK);
        var store = TranscriptStore.open(bootstrap.sessionsDir, sessionId);
        var metadata = new TranscriptMetadata(bootstrap.workspace.toString(), VersionUtil.getCurrentVersion(), clientType,
            agent::getModel, null);
        var recorder = new TranscriptRecorder(store, metadata, () -> agent.getMessages().size(),
            record -> SessionNotifications.notifyRecord(notification, sessionId, record));
        var contextLog = load ? CommittedContextLog.read(bootstrap.sessionsDir, sessionId) : CommittedContextLog.NONE;
        var seed = recorder.sessionStart(agent.getMessages(), contextLog);
        agent.seedTokenUsage(seed.toUsage(), seed.costUsd());
        var inProcess = new InProcessAgentSession(sessionId, agent, "full".equals(approvalPolicy), permissionStore(), false, recorder);
        approvalMemory.attach(sessionId, inProcess);
        var approval = PendingApproval.attach(inProcess);
        inProcess.onEvent(new EventBridge(sessionId, notification));
        inProcess.onEvent(recorder);
        antigravity.attach(sessionId, inProcess, runner);
        if (runner == null) {
            DesktopSessionTools.install(bootstrap.workspace, inProcess, this);
            if (sdkBroker != null) sdkBroker.bindTo(agent, sessionId, bootstrap.props);
        }
        var engineSession = new EngineSession(sessionId, agent, inProcess, lock, recorder, approval);
        engineSession.setOwnAgent(runner);
        engineSession.setLlmContextLogRecorder(LlmContextLogRecorder.attach(bootstrap.sessionsDir, sessionId, inProcess, recorder, load));
        engineSession.setLifecycle(new SessionLifecycleSource(sessionId, inProcess, bootstrap.sessionsDir, sinkSupplier));
        if (recovered) engineSession.save();
        return engineSession;
    }

    private CliAgent.Config agentConfig(String sessionId) {
        // Helpers are re-read per session, not from the bootstrap snapshot: on a live engine a
        // helper change in helpers.json must apply to the next session (design-agent-helpers §4.1).
        var helpers = HelperConfigStore.defaultStore().list();
        var profile = agents.agent(sessionId).map(SessionAgentRoles::resolve).orElse(null);
        var maxTurn = profile != null && profile.maxTurnNumber() != null ? profile.maxTurnNumber() : bootstrap.maxTurn;
        return new CliAgent.Config(bootstrap.result.llmProviders, null, maxTurn,
                bootstrap.sessionPersistence, bootstrap.workspace, NO_INTERACTIVE_USER,
                bootstrap.memoryEnabled, bootstrap.dailyLogsEnabled, bootstrap.coding, bootstrap.todoV2Enabled,
                sessionId, bootstrap.remoteAgents, bootstrap.remoteServers, bootstrap.subAgentConfigs,
                bootstrap.a2aAutoDiscover, bootstrap.mediaProvider,
                CliAppHelper.sessionMediaProvider(bootstrap.imageMediaProvider, sessionId),
                CliAppHelper.sessionMediaProvider(bootstrap.videoMediaProvider, sessionId),
                bootstrap.defaultImageModel, bootstrap.defaultVideoModel,
                bootstrap.props.property("media.image.edit.model").orElse(null),
                bootstrap.scheduledTaskStore, bootstrap.compressionConfig, clientType, helpers,
                bootstrap.mediaModelCatalog, null, bootstrap.disabledTools, bootstrap.subagentModelResolver, profile);
    }

    private ToolPermissionStore permissionStore() {
        return ProtectedWorkspacePermissionStore.forPolicy(approvalPolicy, bootstrap.permissionStore, bootstrap.workspace);
    }

    EngineSession requireSession(ObjectNode params) {
        var id = SessionIds.check(Params.requiredText(params, "sessionId"));
        var session = sessions.get(id);
        if (session == null) {
            if (!bootstrap.sessionPersistence.exists(id)) throw sessionNotFound(id);
            session = resumeSession(id);
        }
        session.touch();
        return session;
    }

    String sessionTitle(String sessionId) {
        return titleResolver.sessionTitle(sessionId);
    }

    void setTitle(String sessionId, String title) {
        if (title == null || title.isBlank()) return;
        titles.set(sessionId, title.strip());
        titleResolver.invalidate(sessionId);
    }

    private boolean sessionFileExists(String id) {
        return bootstrap.sessionPersistence.exists(id);
    }
    public boolean sessionExists(String id) {
        return bootstrap.sessionPersistence.exists(id);
    }
}
