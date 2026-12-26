/**
 * View state that belongs to one conversation rather than to the window: the unsent composer text,
 * which right-dock tab is open, and the artifact selection/unread marker. The artifact list itself is
 * also per conversation (the engine attributes each file to the session that produced it); only the
 * bytes served through the artifact protocol stay a single workspace-level resource.
 *
 * @author stephen
 */

/** Built-in docks keep their stable keys; plugin docks use `plugin:<pluginId>:<contributionId>`, terminals `terminal:<id>`. */
export type DockKind = 'none' | 'launcher' | 'browser' | 'artifacts' | 'changes' | 'files' | `terminal:${string}` | `plugin:${string}`;

/** Tabs currently pinned/open in the right side pane's single-row Agy-style tab bar. */
export type DockTabEntry =
  | { kind: 'browser' }
  | { kind: 'changes' }
  | { kind: 'files' }
  | { kind: 'terminal'; id: string }
  | { kind: 'artifact'; path: string }
  | { kind: 'plugin'; key: `plugin:${string}` };

/** Whether the artifact pane shows the conversation's own files or the whole workspace. */
export type ArtifactScope = 'session' | 'workspace';


/** What the session area shows: the conversation, or the step-by-step record of how it was produced. */
export type ChatTab = 'chat' | 'trajectory';

export interface SessionSurface {
  /** Composer text not sent yet. */
  draft: string;
  tab: ChatTab;
  dock: DockKind;
  /** Most recent non-none dock tab chosen in this session, used when reopening via the single ◨ toggle. */
  lastDock: Exclude<DockKind, 'none'> | null;
  /** Open tabs displayed in the right side pane's unified top tab strip. */
  openDockTabs: DockTabEntry[];
  dockFullscreen: boolean;
  /** Session-scoped artifact list and what it shows; `session` is the default. */
  artifactScope: ArtifactScope;
  /** Selection inside the session's artifact list. */
  activeArtifactPath: string | null;
  artifactSource: boolean;
  artifactUnread: boolean;
  /** The user closed the artifact pane during this turn; auto-expand stays off until the next one. */
  artifactDismissedForTurn: boolean;
  /** The user closed the browser pane during this turn; auto-open stays off until the next one. */
  browserDismissedForTurn: boolean;
}

export function createSurface(): SessionSurface {
  return {
    draft: '',
    tab: 'chat',
    dock: 'none',
    lastDock: null,
    openDockTabs: [],
    dockFullscreen: false,
    artifactScope: 'session',
    activeArtifactPath: null,
    artifactSource: false,
    artifactUnread: false,
    artifactDismissedForTurn: false,
    browserDismissedForTurn: false,
  };
}

export function sameDockTab(a: DockTabEntry, b: DockTabEntry): boolean {
  return dockEntryId(a) === dockEntryId(b);
}

export function ensureDockTab(tabs: DockTabEntry[], entry: DockTabEntry): DockTabEntry[] {
  if (tabs.some((item) => sameDockTab(item, entry))) return tabs;
  return [...tabs, entry];
}

export function removeDockTab(tabs: DockTabEntry[], entry: DockTabEntry): { tabs: DockTabEntry[]; removedIndex: number } {
  const removedIndex = tabs.findIndex((item) => sameDockTab(item, entry));
  if (removedIndex < 0) return { tabs, removedIndex: -1 };
  return {
    tabs: [...tabs.slice(0, removedIndex), ...tabs.slice(removedIndex + 1)],
    removedIndex,
  };
}

/** Identity of a tab, for keyed rendering. */
export function dockEntryId(entry: DockTabEntry): string {
  if (entry.kind === 'artifact') return `artifact:${entry.path}`;
  if (entry.kind === 'plugin') return entry.key;
  return entry.kind === 'terminal' ? `terminal:${entry.id}` : entry.kind;
}

/** The shell a dock shows, or null for every other dock. */
export function terminalIdOf(dock: DockKind): string | null {
  return dock.startsWith('terminal:') ? dock.slice('terminal:'.length) : null;
}

export function terminalIds(surface: SessionSurface): string[] {
  return surface.openDockTabs.flatMap((tab) => (tab.kind === 'terminal' ? [tab.id] : []));
}

/**
 * Sessions keep their surface for as long as the app runs (a view may be swept and rebuilt while
 * its surface stays). The +New window has no session id yet: it owns a transient surface that moves
 * onto the session its first message creates.
 */
export class SessionSurfaces {
  private readonly bySession = new Map<string, SessionSurface>();
  private draft: SessionSurface = createSurface();

  /** `onDropped` releases what a discarded surface was holding, such as its running terminals. */
  constructor(private readonly onDropped: (surface: SessionSurface) => void = () => undefined) {}

  /** `null` is the blank +New window; creating an entry for a real session is cheap. */
  get(sessionId: string | null): SessionSurface {
    if (sessionId == null) return this.draft;
    let surface = this.bySession.get(sessionId);
    if (!surface) {
      surface = createSurface();
      this.bySession.set(sessionId, surface);
    }
    return surface;
  }

  /** Read-only lookup for UI that must not create state (session list badges). */
  peek(sessionId: string): SessionSurface | undefined {
    return this.bySession.get(sessionId);
  }

  /** The previous blank window's surface is discarded, with everything that was open in it. */
  resetDraft(): SessionSurface {
    const dropped = this.draft;
    this.draft = createSurface();
    this.onDropped(dropped);
    return this.draft;
  }

  /** +New in the same folder: a fresh window, but a command still running in a terminal is not killed for it. */
  renewDraft(): SessionSurface {
    const terminals = this.draft.openDockTabs.filter((tab) => tab.kind === 'terminal');
    this.draft = createSurface();
    this.draft.openDockTabs = terminals;
    return this.draft;
  }

  /** The blank window becomes a session: its dock/selection/draft move onto the new id. */
  adopt(sessionId: string): SessionSurface {
    const adopted = this.draft;
    this.bySession.set(sessionId, adopted);
    this.draft = createSurface();
    return adopted;
  }

  delete(sessionId: string): void {
    const dropped = this.bySession.get(sessionId);
    this.bySession.delete(sessionId);
    if (dropped) this.onDropped(dropped);
  }
}

export interface ConnectionModelOption {
  model: string;
  displayName?: string;
  connectionId: string;
  providerType?: string;
  provider?: string;
  upstreamProvider?: string;
  source?: string;
  reasoningEfforts?: string[];
}

export interface ConnectionOption {
  connectionId: string;
  kind: 'server' | 'direct';
  label: string;
  endpointHost?: string | null;
  status: string;
  defaultModel?: string | null;
  error?: string | null;
  models: ConnectionModelOption[];
}

export interface PendingBinding {
  connectionId: string;
  model: string;
}

export interface EffectiveConnectionSummary {
  connectionId: string | null;
  kind: 'server' | 'direct' | null;
  label: string | null;
  endpointHost: string | null;
  defaultModel: string | null;
}

export function normalizeConnectionId(raw: string | null | undefined): string | null {
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  if (!trimmed) return null;
  if (trimmed.toLowerCase() === 'litellm' || trimmed.toLowerCase() === 'server') return 'server';
  return trimmed;
}

export function legacyProviderForConnection(connectionId: string | null | undefined): string | undefined {
  const normalized = normalizeConnectionId(connectionId);
  if (!normalized) return undefined;
  return normalized === 'server' ? 'litellm' : normalized;
}

interface RawModelRow {
  model?: string;
  displayName?: string;
  connectionId?: string;
  providerType?: string;
  provider?: string;
  upstreamProvider?: string;
  source?: string;
  reasoningEfforts?: string[];
}

interface RawConnectionRow {
  connectionId?: string;
  kind?: string;
  label?: string;
  endpointHost?: string | null;
  status?: string;
  defaultModel?: string | null;
  error?: string | null;
  models?: RawModelRow[];
}

export interface RawModelListResponse {
  source?: string;
  defaultConnectionId?: string | null;
  connections?: RawConnectionRow[];
  models?: RawModelRow[];
}

function dedupeModels(rows: RawModelRow[] | undefined, connectionId: string, defaultSource: string): ConnectionModelOption[] {
  const seen = new Set<string>();
  const out: ConnectionModelOption[] = [];
  for (const row of rows ?? []) {
    if (!row?.model || typeof row.model !== 'string' || !row.model.trim()) continue;
    const model = row.model.trim();
    if (seen.has(model)) continue;
    seen.add(model);
    out.push({
      model,
      displayName: typeof row.displayName === 'string' && row.displayName.trim() ? row.displayName.trim() : undefined,
      connectionId,
      providerType: typeof row.providerType === 'string' ? row.providerType : undefined,
      provider: typeof row.provider === 'string' ? row.provider : undefined,
      upstreamProvider: typeof row.upstreamProvider === 'string' && row.upstreamProvider.trim() ? row.upstreamProvider.trim() : undefined,
      source: typeof row.source === 'string' ? row.source : defaultSource,
      reasoningEfforts: Array.isArray(row.reasoningEfforts)
        ? row.reasoningEfforts.filter((item): item is string => typeof item === 'string' && item.trim().length > 0)
        : undefined,
    });
  }
  return out;
}

function orderConnectionsWithDefaultFirst(connections: ConnectionOption[], defaultConnectionId: string | null): ConnectionOption[] {
  if (!defaultConnectionId) return connections;
  const target = defaultConnectionId.toLowerCase();
  const index = connections.findIndex((conn) => conn.connectionId.toLowerCase() === target);
  if (index <= 0) return connections;
  return [connections[index], ...connections.slice(0, index), ...connections.slice(index + 1)];
}

/**
 * Normalizes a `model/list` RPC payload into grouped connections. Supports both v2 engines
 * (native `connections[]`) and legacy engines (flat `models[]` grouped by `source`/`providerType`).
 */
export function normalizeConnectionsFromModelList(
  listed: RawModelListResponse | null | undefined,
  activeServerHost: string | null = null,
): ConnectionOption[] {
  if (!listed || typeof listed !== 'object') return [];
  const defaultConnId = normalizeConnectionId(listed.defaultConnectionId);
  if (Array.isArray(listed.connections)) {
    const out: ConnectionOption[] = [];
    const seen = new Set<string>();
    for (const raw of listed.connections) {
      const connId = normalizeConnectionId(raw?.connectionId);
      if (!connId || seen.has(connId.toLowerCase())) continue;
      seen.add(connId.toLowerCase());
      const kind: 'server' | 'direct' = raw.kind === 'server' || connId === 'server' ? 'server' : 'direct';
      const models = dedupeModels(raw.models, connId, kind);
      out.push({
        connectionId: connId,
        kind,
        label: typeof raw.label === 'string' && raw.label.trim() ? raw.label.trim() : (kind === 'server' ? 'core-ai server' : connId),
        endpointHost: typeof raw.endpointHost === 'string' && raw.endpointHost.trim()
          ? raw.endpointHost.trim()
          : (kind === 'server' ? activeServerHost : null),
        status: typeof raw.status === 'string' && raw.status.trim() ? raw.status.trim() : 'ready',
        defaultModel: typeof raw.defaultModel === 'string' && raw.defaultModel.trim() ? raw.defaultModel.trim() : (models[0]?.model ?? null),
        error: typeof raw.error === 'string' && raw.error.trim() ? raw.error.trim() : null,
        models,
      });
    }
    return orderConnectionsWithDefaultFirst(out, defaultConnId);
  }

  const byId = new Map<string, ConnectionOption>();
  for (const entry of listed.models ?? []) {
    if (!entry?.model || typeof entry.model !== 'string' || !entry.model.trim()) continue;
    const isServer = entry.source === 'server'
      || normalizeConnectionId(entry.connectionId) === 'server'
      || normalizeConnectionId(entry.providerType) === 'server';
    const connId = isServer
      ? 'server'
      : normalizeConnectionId(entry.connectionId)
        ?? normalizeConnectionId(entry.providerType)
        ?? normalizeConnectionId(entry.provider)
        ?? 'local';
    const key = connId.toLowerCase();
    let group = byId.get(key);
    if (!group) {
      group = {
        connectionId: connId,
        kind: isServer ? 'server' : 'direct',
        label: isServer ? 'core-ai server' : (entry.provider?.trim() || connId),
        endpointHost: isServer ? activeServerHost : null,
        status: 'ready',
        defaultModel: entry.model.trim(),
        error: null,
        models: [],
      };
      byId.set(key, group);
    }
    const model = entry.model.trim();
    if (!group.models.some((item) => item.model === model)) {
      group.models.push({
        model,
        displayName: typeof entry.displayName === 'string' && entry.displayName.trim() ? entry.displayName.trim() : undefined,
        connectionId: connId,
        providerType: entry.providerType,
        provider: entry.provider,
        upstreamProvider: isServer ? (entry.upstreamProvider ?? entry.provider) : undefined,
        source: entry.source ?? group.kind,
        reasoningEfforts: Array.isArray(entry.reasoningEfforts) ? entry.reasoningEfforts : undefined,
      });
    }
  }
  return orderConnectionsWithDefaultFirst([...byId.values()], defaultConnId);
}

/** The provider-store slice the renderer needs when no engine can answer `model/list`. */
export interface ProviderStoreProfileSource {
  id: string;
  label?: string | null;
  endpointHost?: string | null;
  models?: string[] | null;
  defaultModel?: string | null;
  reasoningLevels?: string[] | null;
  modelReasoningLevels?: Record<string, string[]> | null;
}

function modelRowsForProfile(profile: ProviderStoreProfileSource, connectionId: string): ConnectionModelOption[] {
  const seen = new Set<string>();
  const out: ConnectionModelOption[] = [];
  // Without named levels nothing is known about the model, which is not the same as leaving no choice.
  const efforts = profile.reasoningLevels?.length ? profile.reasoningLevels : undefined;
  const add = (raw: string | null | undefined): void => {
    const model = typeof raw === 'string' ? raw.trim() : '';
    if (!model || seen.has(model)) return;
    seen.add(model);
    out.push({ model, connectionId, source: 'direct', reasoningEfforts: profile.modelReasoningLevels?.[model] ?? efforts });
  };
  for (const model of profile.models ?? []) add(model);
  add(profile.defaultModel);
  return out;
}

/**
 * Builds connection options from the desktop provider store. This is the fallback when the
 * engine cannot answer `model/list` (no live engine yet) and the live source of truth while a
 * provider change still waits for its engine reload.
 */
export function connectionsFromProviderStore(input: {
  profiles?: ProviderStoreProfileSource[] | null;
  signedIn?: boolean;
  serverHost?: string | null;
  serverModel?: string | null;
}): ConnectionOption[] {
  const out: ConnectionOption[] = [];
  const seen = new Set<string>();
  for (const profile of input.profiles ?? []) {
    const connectionId = normalizeConnectionId(profile?.id);
    if (!connectionId || seen.has(connectionId.toLowerCase())) continue;
    seen.add(connectionId.toLowerCase());
    const models = modelRowsForProfile(profile, connectionId);
    out.push({
      connectionId,
      kind: 'direct',
      label: profile.label?.trim() || connectionId,
      endpointHost: profile.endpointHost?.trim() || null,
      status: 'ready',
      defaultModel: profile.defaultModel?.trim() || models[0]?.model || null,
      models,
    });
  }
  if (input.signedIn === true && !seen.has('server')) {
    const serverModel = input.serverModel?.trim() || null;
    out.push({
      connectionId: 'server',
      kind: 'server',
      label: 'core-ai server',
      endpointHost: input.serverHost?.trim() || null,
      status: 'ready',
      defaultModel: serverModel,
      models: serverModel ? [{ model: serverModel, connectionId: 'server', source: 'server' }] : [],
    });
  }
  return out;
}

/**
 * Combines the engine's model directory with the provider store. The store wins for direct
 * connections because it is what the user just edited; engine-only entries (hub models, local
 * registry models) are kept as-is.
 */
export function mergeConnectionsWithProviderStore(
  engineConnections: ConnectionOption[],
  storeConnections: ConnectionOption[],
  defaultConnectionId: string | null = null,
): ConnectionOption[] {
  const merged = engineConnections.map((connection) => ({ ...connection, models: [...connection.models] }));
  const byId = new Map<string, number>();
  merged.forEach((connection, index) => byId.set(connection.connectionId.toLowerCase(), index));
  for (const source of storeConnections) {
    const key = source.connectionId.toLowerCase();
    const index = byId.get(key);
    if (index === undefined) {
      byId.set(key, merged.length);
      merged.push(source);
      continue;
    }
    const existing = merged[index];
    const preferStoreModels = source.kind === 'direct' && source.models.length > 0;
    merged[index] = {
      ...existing,
      label: source.label || existing.label,
      endpointHost: source.endpointHost ?? existing.endpointHost,
      defaultModel: source.kind === 'direct'
        ? source.defaultModel ?? existing.defaultModel
        // What was just picked wins over an engine that has not read it yet; it knows the model under this name.
        : existing.models.some((entry) => entry.model === source.defaultModel) ? source.defaultModel : existing.defaultModel ?? source.defaultModel,
      models: preferStoreModels ? source.models : existing.models,
    };
  }
  return orderConnectionsWithDefaultFirst(merged, defaultConnectionId);
}

export function pickModelForConnectionSwitch(connection: Pick<ConnectionOption, 'defaultModel' | 'models'> | null | undefined): string | null {
  if (!connection) return null;
  if (connection.defaultModel && connection.defaultModel.trim()) return connection.defaultModel.trim();
  return connection.models[0]?.model ?? null;
}

export function scopedModelsForConnection(
  connections: ConnectionOption[],
  connectionId: string | null | undefined,
  currentModel: string | null | undefined,
): { connection: ConnectionOption | null; models: ConnectionModelOption[]; unlisted: boolean } {
  const normalized = normalizeConnectionId(connectionId);
  const connection = normalized
    ? connections.find((item) => item.connectionId.toLowerCase() === normalized.toLowerCase()) ?? null
    : null;
  if (!connection) {
    return { connection: null, models: [], unlisted: false };
  }
  const models = [...connection.models];
  const trimmedModel = typeof currentModel === 'string' ? currentModel.trim() : '';
  if (trimmedModel && !models.some((entry) => entry.model === trimmedModel)) {
    models.unshift({
      model: trimmedModel,
      displayName: `${trimmedModel} (unlisted)`,
      connectionId: connection.connectionId,
      source: connection.kind,
    });
    return { connection, models, unlisted: true };
  }
  return { connection, models, unlisted: false };
}

export function resolveActiveBinding(input: {
  sessionId: string | null;
  pendingBinding: PendingBinding | null;
  currentConnectionId: string | null;
  currentModel: string | null;
  connections: ConnectionOption[];
  defaultConnectionId: string | null;
  providerEffectiveDefault?: EffectiveConnectionSummary | null;
}): { connectionId: string | null; model: string | null } {
  const findConn = (id: string | null | undefined): ConnectionOption | null => {
    const norm = normalizeConnectionId(id);
    if (!norm) return null;
    return input.connections.find((item) => item.connectionId.toLowerCase() === norm.toLowerCase()) ?? null;
  };

  if (!input.sessionId && input.pendingBinding) {
    const pendingConn = findConn(input.pendingBinding.connectionId);
    if (pendingConn || input.connections.length === 0) {
      return {
        connectionId: pendingConn?.connectionId ?? normalizeConnectionId(input.pendingBinding.connectionId),
        model: input.pendingBinding.model,
      };
    }
  }

  if (input.sessionId) {
    const connId = normalizeConnectionId(input.currentConnectionId)
      ?? normalizeConnectionId(input.defaultConnectionId)
      ?? input.connections[0]?.connectionId
      ?? input.providerEffectiveDefault?.connectionId
      ?? null;
    const conn = findConn(connId);
    const model = input.currentModel
      ?? pickModelForConnectionSwitch(conn)
      ?? input.providerEffectiveDefault?.defaultModel
      ?? null;
    return { connectionId: conn?.connectionId ?? connId, model };
  }

  const defaultConn = findConn(input.defaultConnectionId)
    ?? findConn(input.providerEffectiveDefault?.connectionId)
    ?? findConn(input.currentConnectionId)
    ?? input.connections[0]
    ?? null;
  if (defaultConn) {
    // The same choice as resolveInitialSessionBinding, or the chat would start on another model than shown.
    const matchesCurrent = normalizeConnectionId(input.currentConnectionId)?.toLowerCase() === defaultConn.connectionId.toLowerCase();
    return { connectionId: defaultConn.connectionId, model: pickModelForConnectionSwitch(defaultConn) ?? (matchesCurrent ? input.currentModel : null) };
  }
  return {
    connectionId: normalizeConnectionId(input.providerEffectiveDefault?.connectionId ?? input.currentConnectionId),
    model: input.providerEffectiveDefault?.defaultModel ?? input.currentModel ?? null,
  };
}

/**
 * A global default change only redirects a blank window that pinned itself on the previous
 * default. A conversation with its own session keeps its sidecar binding.
 */
export function shouldClearPendingBindingOnDefaultChange(input: {
  sessionId: string | null;
  pendingConnectionId: string | null;
  pendingModel?: string | null;
  previousDefault: string | null;
  previousModel?: string | null;
  nextDefault: string | null;
  nextModel?: string | null;
}): boolean {
  if (input.sessionId || !input.pendingConnectionId) return false;
  const next = normalizeConnectionId(input.nextDefault);
  const pending = normalizeConnectionId(input.pendingConnectionId);
  if (!next || !pending) return false;
  const nextModel = input.nextModel ?? null;
  if (normalizeConnectionId(input.previousDefault)?.toLowerCase() === next.toLowerCase() && (input.previousModel ?? null) === nextModel) return false;
  return pending.toLowerCase() !== next.toLowerCase() || (nextModel !== null && input.pendingModel !== nextModel);
}

/**
 * Resolves the binding that must be unconditionally pinned via `model/set` right after `session/create` (R2).
 */
export function resolveInitialSessionBinding(input: {
  pendingBinding: PendingBinding | null;
  currentConnectionId: string | null;
  currentModel: string | null;
  connections: ConnectionOption[];
  providerEffectiveDefault?: EffectiveConnectionSummary | null;
}): PendingBinding | null {
  const pendingId = normalizeConnectionId(input.pendingBinding?.connectionId)?.toLowerCase();
  // As in resolveActiveBinding: a pick whose connection is gone is not shown, so it must not be used either.
  const offered = input.connections.length === 0 || input.connections.some((item) => item.connectionId.toLowerCase() === pendingId);
  if (input.pendingBinding && pendingId && input.pendingBinding.model && offered) {
    return {
      connectionId: normalizeConnectionId(input.pendingBinding.connectionId) ?? input.pendingBinding.connectionId,
      model: input.pendingBinding.model,
    };
  }
  const effectiveId = normalizeConnectionId(input.providerEffectiveDefault?.connectionId)
    ?? normalizeConnectionId(input.currentConnectionId)
    ?? input.connections[0]?.connectionId
    ?? null;
  if (!effectiveId) return null;
  const conn = input.connections.find((item) => item.connectionId.toLowerCase() === effectiveId.toLowerCase()) ?? null;
  const model = pickModelForConnectionSwitch(conn)
    ?? (input.providerEffectiveDefault?.connectionId?.toLowerCase() === effectiveId.toLowerCase()
      ? input.providerEffectiveDefault?.defaultModel
      : null)
    ?? (normalizeConnectionId(input.currentConnectionId)?.toLowerCase() === effectiveId.toLowerCase()
      ? input.currentModel
      : null)
    ?? null;
  if (!model) return null;
  return { connectionId: conn?.connectionId ?? effectiveId, model };
}
