// Desktop renderer: session-first UI over the local app-server engine. All engine access goes
// through window.coreai (IPC -> main -> engine); this file only renders and routes events.
//
// Layout note: the session list lives in the sidebar under the "Sessions" entry (10 per page,
// collapsible), so the content area stays free for the conversation and the upcoming side-by-side
// browser panel.
import DOMPurify from 'dompurify';
import hljs from 'highlight.js/lib/common';
import { marked } from 'marked';
import { mergeArtifactEntries, unscannedArtifactPaths } from './artifactList';
import { addAssistantChips, addTranscriptToggle, createAssistToggle, fillPlanBlock, formatSpan, liveToolEntryView, planBlockEl, planState, prettyJson, reasoningBlockView, recordToolUse as recordToolUseChip, transcriptPre, type AssistToggle, type ToolUseChip } from './chat/transcriptView';
import { attachComposerCollapse, fitComposerInput, type ComposerCollapseController } from './composerCollapse';
import { handleComposerKeyDown } from './composerKeyboard';
import {
  closeImageContextMenu,
  copyImageAsset,
  createImageViewer,
  openImageContextMenu,
  openImageLightbox,
  saveImageAsset,
  type ImageAsset,
  type ImageViewerCallbacks,
  type ImageViewerHandle,
} from './imageViewer';
import {
  dedupeInlineArtifacts,
  extractImageArtifactCandidate,
  isPreviewableImageArtifact,
  isPreviewableVideoArtifact,
  parseArtifactCustomData,
} from './inlineArtifacts';
import { pastedFiles, type PastedFiles } from './pastedFiles';
import { decodePathRef, localFileLinkPath, protectDestinationBackslashes, workspaceRelativePath } from './localPaths';
import {
  defaultNotifyTarget,
  maskNotifyTarget,
  normalizeNotifySessionsMap,
  normalizeNotifyTargetView,
  notifyChannelLabel,
  notifySessionKey,
  notifyTargetChannels,
  notifyTargetDisplayLabel,
  notifyTargetFromOcg,
  notifyTargetKey,
  notifyTargetOptionLabel,
  notifyTargetsForChannel,
  notifyVerifyFailureHint,
  type NotifyTargetView,
  type OcgTargetView,
} from './notifications';
import { createRichCard, parseRichCard } from './richCard';
import { refreshToolUsage, refreshUsagePanel, renderUsagePanel, type UsageBridge, type UsageHost } from './usage/usageView';
import { appendFollowing } from './scrollFollow';
import { artifactRenderers, composerActions, dockTabs, isPluginDockKey, normalizePlugins, pluginCapabilityLabel, pluginNeedsConsent, pluginSummary, settingsSections, slotActions, type PluginSlotAction } from './pluginView';
import { chatBackgroundImageValue, chatBackgroundUrl, DEFAULT_CHAT_BACKGROUND_OPACITY, DEFAULT_CHAT_MESSAGE_OPACITY, normalizeChatBackgroundOpacity, normalizeChatMessageOpacity } from '../shared/chatBackground';
import type { PluginOperationResult, PluginView } from '../shared/pluginManifest';
import type { WorkspaceTrustState } from '../shared/workspaceTrust';
import {
  activeRemoteServerUrl,
  activeRemoteSessionId,
  cancelActiveRemoteTurn,
  configureRemoteChat,
  getCachedRemoteSessions,
  handleRemotePush,
  mountRemoteContent,
  mountRemoteHome,
  openRemoteConversation,
  refreshRemoteSessions,
  remoteSessionActive,
  renderRemoteSidebar,
  resetRemoteChatCache,
  startRemoteConversation,
  type RemoteAttachmentPayload,
  type RemoteTranscriptHandle,
} from './remoteChat';
import {
  STUDIO_THEMES,
  getActiveTheme,
  initThemeRuntime,
  renderAppearanceGallery,
  selectStudioTheme,
  syncThemeFromSettings,
  type ThemeId,
} from './themes';
import {
  hasChristmasKeyword,
  initChristmasRuntime,
  isChristmasEnabled,
  onChristmasChange,
  setChristmasTheme,
  syncChristmasFromSettings,
  triggerChristmasBurst,
} from './christmas';
import { archivedRows, sessionPageLimit, visibleProjects, type ArchivedRow, type ListedProject } from './projectTree';
import { resolveSidebarLayout } from './sidebarPolicy';
import { isRemoteVideoLink, resolveRemoteUrl } from './remoteMedia';
import { createUpdateUi, type UpdateUiController } from './updateCard';
import { renderReleaseHistory, renderReleaseNotes } from './releaseNotesView';
import { unseenReleases, type ReleaseNotes } from '../shared/releaseNotes';
import {
  closeCommandPalette,
  isCommandPaletteOpen,
  openCommandPalette,
  type CommandPaletteItem,
} from './commandPalette';
import type { RemoteMessage, RemoteEventRecord } from './remoteProtocol';
import {
  connectionsFromProviderStore,
  legacyProviderForConnection,
  mergeConnectionsWithProviderStore,
  normalizeConnectionId,
  normalizeConnectionsFromModelList,
  pickModelForConnectionSwitch,
  resolveActiveBinding,
  resolveInitialSessionBinding,
  scopedModelsForConnection,
  shouldClearPendingBindingOnDefaultChange,
  dockEntryId,
  ensureDockTab,
  removeDockTab,
  sameDockTab,
  SessionSurfaces,
  terminalIdOf,
  terminalIds,
  type ConnectionOption,
  type PendingBinding,
  type RawModelListResponse,
  type SessionSurface,
  type ChatTab,
  type DockKind,
  type DockTabEntry,
  type ArtifactScope,
} from './sessionSurfaces';
import { parseContinuationNotice, parseScheduledTaskPrompt, toolUseKind, toolUseLabel, type ScheduledTaskPrompt, type ToolUseKind } from './transcript/classify';
import type { TranscriptPage, TranscriptRecord, RecordAttachment, TurnInput } from './transcript/records';
import {
  emptyModel,
  reduce,
  reduceAll,
  type CompressionItem,
  type CustomItem,
  type InputItem,
  type NoticeItem,
  type TaskItem,
  type ToolItem,
  type TranscriptModel,
  type Turn,
} from './transcript/reducer';
import { cancelHeadline, reasoningItems, summaryText, textItems } from './transcript/selectors';
import { formatElapsed, messageTimeLabel } from './transcript/time';
import { TracePane } from './trace/tracePane';
import { choiceKey, modelSources, type ModelChoice } from './modelMenu';
import { ModelPicker, recentModels } from './modelPicker';
import { chatGptPlanCard, planUsageLine, type ChatGptPlanBridge } from './chatgpt/chatGptPlanView';
import { CHATGPT_PLAN_PROTOCOL, CHATGPT_USAGE_URL } from '../shared/chatGptPlan';
import { modelDefaultsSection } from './modelDefaults';
import { savedThinkingLevel, thinkingLabel, thinkingLevels } from './thinkingMenu';
import { antigravityCard, antigravityLine, type AntigravityBridge } from './antigravity/antigravityView';
import { ANTIGRAVITY_PROTOCOL } from '../shared/antigravity';
import { chatLinkTargetFor, normalizeLinkTarget, type LinkTarget } from '../shared/linkTarget';
import { PanelDock } from './panels/panelDock';
import type { PanelBridge } from './panels/panelHost';
import { isAppChord, matchPanelTool, PANEL_TOOLS, toolShortcut, type PanelTool } from './panels/panelTools';
import { VoiceRecorder, bytesToBase64 } from './voice';

marked.setOptions({ gfm: true, breaks: true });

/** Streaming markdown repaints at most this often; one whole-body render per chunk is wasteful. */
const STREAM_RENDER_INTERVAL_MS = 50;

/**
 * Assistant output is markdown; sanitize before it touches innerHTML. Unknown protocols are allowed only
 * because tool results link generated images/videos by absolute path (`C:\…`, `/home/…`), which DOMPurify
 * would otherwise drop; it still strips script tags and event handlers, and the main window refuses any
 * top-level navigation that is not the app itself (main.ts `will-navigate`), so a custom-protocol link
 * cannot replace the app or reach the OS handler from an artifact/memory preview.
 */
function sanitizeMarkdown(text: string): string {
  const html = marked.parse(protectDestinationBackslashes(text), { async: false }) as string;
  return DOMPurify.sanitize(html, { ALLOW_UNKNOWN_PROTOCOLS: true });
}

/** Sanitized markdown without the chat extras (copy buttons, highlighted code, inline media). */
function renderPlainMarkdown(host: HTMLElement, text: string): void {
  host.innerHTML = sanitizeMarkdown(text);
}

/** Table cells up to this many half-width columns (14 CJK characters) stay on one line. */
const SHORT_CELL_COLUMNS = 28;

/** Lets a path wrap after "/", or a dotted key after "." or "_", so it does not push the other columns out. */
function addBreakPoints(node: Element): void {
  const text = node.textContent ?? '';
  const pieces = text.split(text.includes('/') ? /(?<=[^/]\/)(?=[^/])/ : /(?<=\w[._])(?=\w)/);
  if (node.childElementCount || pieces.length < 2) return;
  node.replaceChildren(...pieces.flatMap((piece, index) => (index ? [el('wbr'), piece] : [piece])));
}

/** Puts tables in a scroll container and marks the cells that must not wrap when the column is narrow. */
function wrapTables(body: HTMLElement): void {
  for (const table of body.querySelectorAll('table')) {
    const scroller = el('div', 'md-table');
    table.replaceWith(scroller);
    scroller.append(table);
    for (const cell of table.querySelectorAll('th, td')) {
      let columns = 0;
      for (const char of cell.textContent ?? '') columns += char >= '\u2e80' ? 2 : 1;
      cell.classList.toggle('is-short', columns <= SHORT_CELL_COLUMNS);
      if (columns > SHORT_CELL_COLUMNS) for (const node of [cell, ...cell.querySelectorAll('code')]) addBreakPoints(node);
    }
  }
}

/** Renders sanitized markdown, syntax-highlights fenced code blocks, and adds copy controls. */
function renderMarkdownInto(body: HTMLElement, text: string, options: { streaming?: boolean } = {}): void {
  body.innerHTML = sanitizeMarkdown(text);
  wrapTables(body);
  for (const block of body.querySelectorAll('pre code')) {
    const match = /language-([\w-]+)/.exec(block.className);
    const lang = match?.[1] ?? '';
    if (lang && hljs.getLanguage(lang)) {
      hljs.highlightElement(block as HTMLElement);
    }
    const pre = block.parentElement;
    if (pre && pre.tagName === 'PRE' && !pre.parentElement?.classList.contains('code-card')) {
      const card = document.createElement('div');
      card.className = 'code-card';
      const head = document.createElement('div');
      head.className = 'code-card-head';
      if (lang) head.append(el('span', undefined, lang));
      const copyBtn = document.createElement('button');
      copyBtn.type = 'button';
      copyBtn.className = 'code-copy-btn';
      copyBtn.textContent = 'Copy';
      copyBtn.onclick = async () => {
        try {
          await navigator.clipboard.writeText(block.textContent ?? '');
          copyBtn.textContent = '✓ Copied';
          copyBtn.classList.add('copied');
          window.setTimeout(() => {
            copyBtn.textContent = 'Copy';
            copyBtn.classList.remove('copied');
          }, 1500);
        } catch {
          toast('Could not copy code', 'error');
        }
      };
      head.append(copyBtn);
      pre.replaceWith(card);
      card.append(head, pre);
    }
  }
  rewriteLocalImageSources(body);
  rewriteLocalImageReferences(body);
  rewriteLocalVideoLinks(body);
  rewriteRemoteMedia(body, Boolean(options.streaming));
}

interface Envelope {
  ok: boolean;
  result?: any;
  error?: { code: number; message: string; data?: Record<string, unknown> };
}

type ActionResult = { ok: true } | { ok: false; error: string };

interface WorkspaceSummary extends ListedProject {
  latestSessionId: string | null;
  latestTitle: string | null;
  latestUpdatedAt: number;
  recentSessions?: Array<{ sessionId: string; title: string | null; updatedAt: number }>;
  /** Scheduled tasks of the project that are on. */
  scheduledTasks?: number;
  /** Chat channels whose messages go to this project. */
  channels?: string[];
}

interface AuthStatus {
  loggedIn: boolean;
  name: string | null;
  userId: string | null;
  role: string | null;
  serverUrl: string | null;
  loginAt: string | null;
  insecure: boolean;
}

interface AuthServerEntry {
  serverUrl: string;
  name: string | null;
  userId: string | null;
  active: boolean;
  loginAt: string | null;
  insecure: boolean;
}

interface BrowserTabInfo {
  id: string;
  title: string;
  url: string;
  active: boolean;
}

interface BrowserStatus {
  running: boolean;
  port: number;
  tabs: BrowserTabInfo[];
  activeId: string | null;
  url: string | null;
  title: string | null;
  loading: boolean;
  canGoBack: boolean;
  canGoForward: boolean;
}

interface BrowserBounds {
  x: number;
  y: number;
  width: number;
  height: number;
}

interface ComputerStep {
  step: string;
  ok: boolean;
  detail: string;
}

interface ComputerStatus {
  enabled: boolean;
  ready: boolean;
  problems: string[];
  cli: { present: boolean; path: string | null; version: string | null; latest?: string | null; updateAvailable?: boolean };
  consent: boolean;
  host: { configured: boolean; installed: boolean; running: boolean; mode: string | null; directUrl: string | null };
  target: { host: boolean };
  token: boolean;
  skill: { installed: boolean; managed: boolean; upToDate: boolean; detail: string; targetDir: string };
}

interface RuntimeStatus {
  present: boolean;
  version: string | null;
  path: string | null;
  detail: string;
  daemon?: string | null;
  latest?: string | null;
  updateAvailable?: boolean;
}

interface ChannelBridgeState {
  enabled: boolean;
  running: boolean;
  consumer: string;
  lastMessageAt: number | null;
  lastReplyAt: number | null;
  lastError: string | null;
  lastPeer: string | null;
  activeSessionId: string | null;
}

interface ChannelSessionEvent {
  kind: 'created' | 'replied' | 'renamed';
  sessionId: string;
  workspace: string;
  title: string;
  sessionKey: string;
}

interface OcgChannelAccount {
  accountId: string;
  running: boolean;
}

interface OcgChannel {
  channelId: string;
  enabled: boolean;
  agentType: string;
  accounts: OcgChannelAccount[];
}

interface OcgMailboxStatus {
  enabled?: boolean;
  pending?: number;
  leased?: number;
  done?: number;
  oldestPendingAt?: number | null;
}

interface OcgAdminOverview {
  ok: boolean;
  version?: string;
  agentType?: string;
  mailbox?: OcgMailboxStatus;
  channels?: OcgChannel[];
  /** Rows came from `ocg status` because OCG's v1 channel-admin API needs mailbox mode. */
  statusOnly?: boolean;
  warning?: string;
  error?: string;
}

interface OcgLoginStart {
  ok: boolean;
  loginId?: string;
  qrDataUrl?: string;
  qrImage?: string;
  expiresAt?: number;
  error?: string;
}

interface OcgLoginStatus {
  ok: boolean;
  status?: string;
  accountId?: string;
  message?: string;
  error?: string;
}

interface BuiltinSkillEntry {
  name: string;
  title: string;
  description: string;
  capability: 'hub' | 'browser' | 'computer' | 'channels';
  default: 'always' | 'when-enabled' | 'auto-detect';
  runtime: 'none' | 'browser-use' | 'cua' | 'ocg';
  version: string;
  source: string;
  license: string;
  docsUrl: string;
  installed: boolean;
  managed: boolean;
  upToDate: boolean;
  detail: string;
  coveredBy: string | null;
  targetDir: string;
  sourceDir: string;
}

interface BuiltinSkillsEnvelope {
  error: string | null;
  skills: BuiltinSkillEntry[];
}

interface UpdateState {
  phase: 'idle' | 'checking' | 'up-to-date' | 'available' | 'downloading' | 'downloaded' | 'installing' | 'ready' | 'error';
  currentVersion: string;
  latestVersion: string | null;
  releaseUrl: string | null;
  installMode: 'install' | 'download' | 'manual';
  assetName: string | null;
  transferred: number;
  total: number;
  error: string | null;
  devMode: boolean;
  releaseNotes: ReleaseNotes[];
}

interface PendingAttachment {
  path: string;
  name: string;
  kind: 'image' | 'file' | 'pdf';
  size: number;
  /** Its copy belongs to an earlier message as well. */
  reused?: boolean;
  preview?: string | null;
}

interface StagedAttachmentResult {
  attachments: PendingAttachment[];
  skipped: Array<{ name: string; reason: string }>;
}

/** One local artifact in the right dock: generated media (event live) or a scanned workspace file (baseline). */
interface ArtifactEntry {
  path: string;
  name: string;
  kind: string;
  size: number;
  contentType: string | null;
  createdAt: string | null;
  tool: string | null;
}

const ARTIFACT_CONTENT_TYPES: Record<string, string> = {
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.gif': 'image/gif',
  '.webp': 'image/webp',
  '.bmp': 'image/bmp',
  '.svg': 'image/svg+xml',
  '.mp4': 'video/mp4',
  '.webm': 'video/webm',
  '.mov': 'video/quicktime',
  '.pdf': 'application/pdf',
  '.html': 'text/html',
  '.htm': 'text/html',
  '.md': 'text/markdown',
  '.json': 'application/json',
  '.txt': 'text/plain',
  '.log': 'text/plain',
  '.csv': 'text/csv',
  '.xml': 'application/xml',
};

function artifactContentType(entry: ArtifactEntry): string {
  if (entry.contentType) return entry.contentType;
  const dot = entry.name.lastIndexOf('.');
  const extension = dot >= 0 ? entry.name.slice(dot).toLowerCase() : '';
  return ARTIFACT_CONTENT_TYPES[extension] ?? 'application/octet-stream';
}

function baseName(path: string): string {
  const slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
  return slash >= 0 ? path.slice(slash + 1) : path;
}

type ProviderReloadState = 'reloaded' | 'pending' | 'no_engine';

interface EffectiveDefaultConnection {
  connectionId: string | null;
  kind: 'server' | 'direct' | null;
  label: string | null;
  endpointHost: string | null;
  defaultModel: string | null;
  reason: 'explicit' | 'legacy' | 'first_direct' | 'signed_in_server' | 'none';
}

interface ProviderProfileView {
  id: string;
  protocol: string;
  preset?: string | null;
  type?: string | null;
  label: string;
  baseUrl: string;
  models: string[];
  defaultModel?: string | null;
  reasoningLevels?: string[];
  modelReasoningLevels?: Record<string, string[]>;
  reasoningEffortMap?: Record<string, string>;
  reasoningEffort?: string | null;
  legacyAliases?: string[];
  hasApiKey: boolean;
  apiKeyHint: string | null;
  endpointHost?: string | null;
  presetMismatch?: boolean;
}

interface ProviderListResult {
  signedIn: boolean;
  defaultConnection: string | null;
  /** What chats from a phone and the CLI start with. */
  effectiveDefaultConnection?: EffectiveDefaultConnection;
  newChat?: EffectiveDefaultConnection;
  thinkingLevels?: Record<string, Record<string, string>>;
  defaultReason?: EffectiveDefaultConnection['reason'];
  activeServerHost?: string | null;
  pendingReloadWorkspaces?: string[];
  serverModel: string | null;
  profiles: ProviderProfileView[];
  storePath: string;
  error?: string;
}

interface ProviderSaveResult extends Partial<ProviderListResult> {
  ok: boolean;
  reloadState?: ProviderReloadState;
  profile?: ProviderProfileView;
  error?: string;
}

interface ProviderChangedEvent {
  reason?: string;
  reloadState?: ProviderReloadState;
}

interface ModelGetMeta {
  isOverride: boolean;
  stale: boolean;
  staleReason: string | null;
  requestedConnectionId: string | null;
  requestedModel: string | null;
  defaultConnectionId: string | null;
  label: string | null;
}

interface ProviderProbeResult {
  ok: boolean;
  status: number;
  latencyMs: number;
  models: string[];
  error?: string;
}

interface ObservationWatchView {
  watchId: string;
  sourceAlias: string | null;
  sourceSessionId: string;
  taskRunId: string;
  runGeneration: number;
  state: string;
  deliveryState: string | null;
  channel: string;
  targetMasked: string;
  createdAt: number;
  expiresAt: number;
  lastError: string | null;
}

interface McpServerView {
  id: string;
  name: string;
  enabled: boolean;
  config: Record<string, unknown>;
  createdAt: string;
  updatedAt: string;
  secretNames: string[];
}
interface McpListResult {
  ok: boolean;
  servers?: McpServerView[];
  hash?: string;
  supported?: boolean;
  pendingReload?: boolean;
  reloadState?: string;
  desiredRevision?: number;
  appliedRevision?: number;
  error?: string;
}
interface McpSaveRequest {
  server: {
    id?: string;
    name: string;
    enabled: boolean;
    config: Record<string, unknown>;
  };
  secrets?: Record<string, string | null>;
  expectedHash?: string | null;
}
interface McpMutationResult {
  ok: boolean;
  revision?: number;
  pending?: boolean;
  reloadState?: string;
  error?: string;
}
interface McpStatusResult {
  trusted?: boolean;
  configLoaded?: boolean;
  secretsLoaded?: boolean;
  finalized?: boolean;
  servers?: Array<{ name: string; state: string; transport?: string; toolCount: number }>;
  conflicts?: Array<{ tool: string; winner: string; skipped: string[] }>;
  invalidTools?: Record<string, string>;
  rejected?: Record<string, string>;
}
interface McpImportSource {
  id: string;
  label: string;
  file: string;
  kind: 'mcp-json' | 'agent-properties';
  servers: Array<{ name: string; config: Record<string, unknown> }>;
  warnings: string[];
}
interface McpProbeResult {
  ok?: boolean;
  probeId?: string;
  server?: string;
  tools?: Array<{ name: string; description?: string }>;
  error?: string;
  elapsedMs?: number;
}

interface ChatBackgroundPickResult {
  ok: boolean;
  canceled?: boolean;
  error?: string;
  settings?: any;
}

interface ChatBackgroundClearResult {
  ok: boolean;
  error?: string;
  settings?: any;
}

interface CoreAiBridge extends PanelBridge, ChatGptPlanBridge, AntigravityBridge {
  call(workspace: string, method: string, params: Record<string, unknown>): Promise<Envelope>;
  chooseWorkspace(): Promise<string | null>;
  workspaceTrust(workspace: string): Promise<WorkspaceTrustState | null>;
  workspaceSetTrust(workspace: string, trusted: boolean): Promise<{ ok: boolean; trust?: WorkspaceTrustState | null; error?: string }>;
  defaultWorkspace(): Promise<string>;
  workspaceSummaries(): Promise<WorkspaceSummary[]>;
  workspacePin(workspace: string, pinned: boolean): Promise<ActionResult>;
  workspaceRemove(workspace: string): Promise<ActionResult>;
  /** Puts a project removed since the app started back in the list. */
  workspaceUndoRemove(workspace: string): Promise<ActionResult>;
  sessionArchive(workspace: string, sessionId: string, archived: boolean): Promise<ActionResult>;
  sessionBusy(workspace: string, sessionId: string): Promise<boolean>;
  onSessionUnarchived(callback: (payload: { workspace: string; sessionId: string }) => void): () => void;
  mcpList(workspace: string): Promise<McpListResult>;
  mcpSave(workspace: string, request: McpSaveRequest): Promise<McpMutationResult>;
  mcpSetEnabled(workspace: string, id: string, enabled: boolean): Promise<McpMutationResult>;
  mcpRemove(workspace: string, id: string): Promise<McpMutationResult>;
  mcpStatus(workspace: string): Promise<{ ok: boolean; status?: McpStatusResult; error?: string }>;
  mcpTest(workspace: string, name: string, targetRevision?: number): Promise<{ ok: boolean; result?: McpProbeResult; error?: string }>;
  mcpImportPreview(workspace: string): Promise<{ ok: boolean; sources?: McpImportSource[]; error?: string }>;
  mcpImport(workspace: string, request: { servers: Array<{ name: string; config: Record<string, unknown> }>; mode: 'skip' | 'replace' | 'rename' }): Promise<{ ok: boolean; imported?: string[]; skipped?: string[]; renamed?: string[]; pending?: boolean; error?: string }>;
  authStatus(): Promise<AuthStatus>;
  authServers(): Promise<AuthServerEntry[]>;
  authSwitch(serverUrl: string): Promise<AuthStatus>;
  authLogin(serverUrl: string, insecure: boolean): Promise<AuthStatus>;
  authLoginWithKey(serverUrl: string, apiKey: string, insecure: boolean): Promise<AuthStatus>;
  authSetInsecure(serverUrl: string, insecure: boolean): Promise<AuthStatus>;
  authLogout(): Promise<AuthStatus>;
  providerList(): Promise<ProviderListResult>;
  providerSave(payload: Record<string, unknown>): Promise<ProviderSaveResult>;
  providerDelete(id: string): Promise<ProviderSaveResult>;
  providerSetDefault(connection: string): Promise<ProviderSaveResult>;
  providerRename(payload: Record<string, unknown>): Promise<ProviderSaveResult>;
  providerTest(payload: Record<string, unknown>): Promise<ProviderProbeResult>;
  providerDiscover(payload: Record<string, unknown>): Promise<ProviderProbeResult>;
  providerReset(): Promise<ProviderSaveResult>;
  onProvidersChanged(callback: (payload: ProviderChangedEvent) => void): () => void;
  providers: {
    list(): Promise<ProviderListResult>;
    save(payload: Record<string, unknown>): Promise<ProviderSaveResult>;
    delete(id: string): Promise<ProviderSaveResult>;
    setDefault(connectionId: string, model?: string | null): Promise<ProviderSaveResult>;
    setNewChat(connectionId: string, model?: string | null): Promise<ProviderSaveResult>;
    rename(payload: Record<string, unknown>): Promise<ProviderSaveResult>;
    test(payload: Record<string, unknown>): Promise<ProviderProbeResult>;
    discover(payload: Record<string, unknown>): Promise<ProviderProbeResult>;
    reset(): Promise<ProviderSaveResult>;
    onChanged(callback: (payload: ProviderChangedEvent) => void): () => void;
  };
  onEngineReloaded(callback: (payload: { workspace?: string; revision?: number }) => void): () => void;
  restartEngine(workspace: string): Promise<void>;
  engineCapabilities(workspace: string): Promise<string[]>;
  pickAttachments(): Promise<{ paths: string[] }>;
  checkAttachments(paths: string[]): Promise<{ paths: string[]; folders: string[]; skipped: Array<{ name: string; reason: string }> }>;
  stageAttachments(sessionId: string, paths: string[]): Promise<StagedAttachmentResult>;
stageAttachmentBuffers(sessionId: string, entries: Array<{ name: string; data: ArrayBuffer }>): Promise<StagedAttachmentResult>;
  removeAttachment(stagedPath: string): Promise<void>;
  /** Where a pasted file is on disk; '' for a picture that is only on the clipboard. */
  pathForFile(file: File): string;
  artifactBase(workspace: string): Promise<{ baseUrl: string }>;
  existingArtifacts(workspace: string, relativePaths: string[]): Promise<string[]>;
  transcriptOpenBlob(sessionId: string, path: string): Promise<{ ok: boolean; error?: string }>;
  browserStart(url?: string): Promise<BrowserStatus | null>;
  browserStop(): Promise<BrowserStatus | null>;
  browserStatus(): Promise<BrowserStatus | null>;
  browserSetBounds(bounds: BrowserBounds | null): Promise<void>;
  browserNavigate(url: string): Promise<BrowserStatus | null>;
  browserBack(): Promise<BrowserStatus | null>;
  browserForward(): Promise<BrowserStatus | null>;
  browserReload(): Promise<BrowserStatus | null>;
  browserStopLoading(): Promise<BrowserStatus | null>;
  browserNewTab(url?: string): Promise<BrowserStatus | null>;
  browserCloseTab(id: string): Promise<BrowserStatus | null>;
  browserSelectTab(id: string): Promise<BrowserStatus | null>;
  computerStatus(): Promise<ComputerStatus | null>;
  computerInstallCli(): Promise<{ ok: boolean; detail: string }>;
  computerUpdateCli(): Promise<{ ok: boolean; detail: string }>;
  computerEnable(): Promise<{ ok: boolean; steps: ComputerStep[] }>;
  computerDisable(): Promise<ComputerStatus | null>;
  computerRemoveService(): Promise<{ ok: boolean; detail: string }>;
  builtinSkills(): Promise<BuiltinSkillsEnvelope>;
  builtinInstall(name: string, force?: boolean): Promise<{ ok: boolean; changed: boolean; files: number; detail: string }>;
  builtinRemove(name: string): Promise<{ ok: boolean; changed: boolean; files: number; detail: string }>;
  browserToolStatus(): Promise<RuntimeStatus>;
  browserInstallTool(): Promise<{ ok: boolean; detail: string; status: RuntimeStatus }>;
  channelsStatus(): Promise<RuntimeStatus>;
  channelsSetEnabled(enabled: boolean): Promise<{ enabled: boolean; status: RuntimeStatus; skill: { ok: boolean; detail: string } | null }>;
  channelsInstallTool(): Promise<{ ok: boolean; detail: string; status: RuntimeStatus }>;
  channelsBridgeStatus(): Promise<ChannelBridgeState | null>;
  channelsBridgeSetEnabled(enabled: boolean): Promise<ChannelBridgeState | null>;
  channelsAdminOverview(): Promise<OcgAdminOverview>;
  channelsAdminOp(channelId: string, op: 'start' | 'stop' | 'restart', accountId?: string): Promise<{ ok: boolean; error?: string }>;
  channelsRouteToDesktop(channelId: string): Promise<{ ok: boolean; previous?: string; daemonRestarted?: boolean; warning?: string; error?: string }>;
  channelsLoginStart(channelId: string, accountId?: string): Promise<OcgLoginStart>;
  channelsLoginStatus(channelId: string, loginId: string): Promise<OcgLoginStatus>;
  channelsLoginCancel(channelId: string, loginId: string): Promise<OcgLoginStatus>;
  notificationsTargets(): Promise<{ ok: boolean; targets?: OcgTargetView[]; error?: string }>;
  notificationsSessionGet(workspace: string, sessionId: string): Promise<boolean>;
  notificationsSessionSet(workspace: string, sessionId: string, enabled: boolean): Promise<boolean>;
  notificationsTest(): Promise<{ ok: boolean; error?: string }>;
  notificationsVerify(workspace?: string, sessionId?: string): Promise<{ ok: boolean; error?: string }>;
  observationsList(): Promise<{ ok: boolean; watches?: ObservationWatchView[]; error?: string }>;
  observationsCancel(watchId: string): Promise<{ ok: boolean; watchId?: string; deliveryState?: string | null; error?: string }>;
  onNotificationDelivery(callback: (result: { ok: boolean; error?: string; targetLabel?: string }) => void): () => void;
  onOpenSession(callback: (payload: { workspace: string; sessionId: string }) => void): () => void;
  approvalsWaiting(): Promise<WaitingApproval[]>;
  onApprovalsWaiting(callback: (approvals: WaitingApproval[]) => void): () => void;
  onApprovalFocus(callback: (payload: { approvalId: number; workspace: string; sessionId: string }) => void): () => void;
  runsLastResumed(): Promise<ResumeReport | null>;
  onRunsResumed(callback: (report: ResumeReport) => void): () => void;
  updateStatus(): Promise<UpdateState | null>;
  updateCheck(): Promise<UpdateState | null>;
  updateDownload(): Promise<UpdateState | null>;
  updateInstall(): Promise<UpdateState | null>;
  updateRunningSessions(): Promise<number>;
  updateNotesSeen(): Promise<void>;
  onUpdateState(callback: (state: UpdateState) => void): () => void;
  pluginsList(): Promise<PluginView[]>;
  pluginsContributions(): Promise<Array<{ pluginId: string; name: string; contributions: { dock: any[]; settings: any[]; composer: any[]; pages: any[] } }>>;
  pluginsInstallFolder(): Promise<PluginOperationResult | null>;
  pluginsInstallZip(): Promise<PluginOperationResult | null>;
  pluginsEnable(pluginId: string): Promise<PluginOperationResult>;
  pluginsDisable(pluginId: string): Promise<PluginOperationResult>;
  pluginsGrant(pluginId: string, capabilities: string[]): Promise<PluginOperationResult>;
  pluginsAuthorizeServices(pluginId: string, input: { provides?: string[]; requires?: string[] }): Promise<PluginOperationResult>;
  pluginsRevoke(pluginId: string): Promise<PluginOperationResult>;
  pluginsRemove(pluginId: string): Promise<PluginOperationResult>;
  pluginsSetSetting(pluginId: string, key: string, value: string | number | boolean): Promise<PluginOperationResult>;
  pluginsRegistryInstall(pluginId: string): Promise<PluginOperationResult>;
  pluginPageOpen(request: { pluginId: string; pageId: string; workspace: string; bounds: { x: number; y: number; width: number; height: number }; artifactPath?: string }):
    Promise<{ ok: true; token: string; title: string } | { ok: false; code: string; message: string }>;
  pluginPageSetBounds(token: string, bounds: { x: number; y: number; width: number; height: number }): Promise<boolean>;
  pluginPageClose(token: string): Promise<boolean>;
  onPluginsChanged(callback: () => void): () => void;
  usageReport: UsageBridge['usageReport'];
  usageCloud: UsageBridge['usageCloud'];
  plansList: UsageBridge['plansList'];
  plansRead: UsageBridge['plansRead'];
  usageTools: UsageBridge['usageTools'];
  onUsageToolsUpdated(callback: () => void): () => void;
  onUsageChanged(callback: () => void): () => void;
  onBrowserState(callback: (status: BrowserStatus) => void): () => void;
  info(): Promise<any>;
  remoteServers(): Promise<Array<{ serverUrl: string; name: string | null; userId: string | null; active: boolean; insecure: boolean }>>;
  remoteCapabilities(serverUrl: string): Promise<Record<string, unknown>>;
  remoteAgents(serverUrl: string, query: string, limit?: number): Promise<Array<{ id: string; name: string; description: string | null }>>;
  remoteSessions(serverUrl: string, offset?: number, limit?: number): Promise<{ sessions: Array<{ id: string; agentId: string | null; agentName: string | null; title: string | null; source: string | null; messageCount: number | null; createdAt: string | null; lastMessageAt: string | null }>; total: number }>;
  remoteCreate(serverUrl: string, agentId: string): Promise<{ sessionId: string; created: boolean; agentName: string | null; model: string | null }>;
  remoteFork(serverUrl: string, sessionId: string, options?: { upToSeq?: number; prompt?: string; toolsMode?: string }): Promise<{ sessionId: string; status: string }>;
  remoteSnapshot(serverUrl: string, sessionId: string): Promise<Record<string, unknown>>;
  remoteHistory(serverUrl: string, sessionId: string, beforeSeq?: number | null, limit?: number): Promise<{ messages: Array<Record<string, unknown>>; hasMore: boolean; oldestSeq: number | null }>;
  remoteSend(serverUrl: string, sessionId: string, message: string, attachments?: RemoteAttachmentPayload[]): Promise<{ duplicate: boolean }>;
  remoteUploadAttachment(serverUrl: string, sessionId: string, filePath: string): Promise<RemoteAttachmentPayload & { size: number; preview?: string | null }>;
  remoteCancel(serverUrl: string, sessionId: string): Promise<{ cancelled: boolean }>;
  remoteRename(serverUrl: string, sessionId: string, title: string): Promise<string>;
  remoteSubscribe(serverUrl: string, sessionId: string): Promise<boolean>;
  remoteUnsubscribe(serverUrl: string, sessionId: string): Promise<boolean>;
  onRemotePush(callback: (payload: unknown) => void): () => void;
  getSettings(): Promise<any>;
  setSettings(patch: Record<string, unknown>): Promise<any>;
  chatBackgroundPick(): Promise<ChatBackgroundPickResult>;
  chatBackgroundClear(): Promise<ChatBackgroundClearResult>;
  openPath(workspace: string, relativePath: string): Promise<string | null>;
  copyImage(input: { workspace?: string; relativePath?: string; dataUrl?: string }): Promise<{ ok: boolean; unsupported?: boolean; error?: string }>;
  copyImageAt(x: number, y: number): Promise<boolean>;
  saveFile(input: { workspace?: string; relativePath?: string; dataUrl?: string; defaultName?: string }): Promise<{ ok: boolean; canceled?: boolean; path?: string; error?: string }>;
  openExternal(url: string): Promise<void>;
  onEvent(callback: (payload: any) => void): () => void;
  onLog(callback: (payload: any) => void): () => void;
  onChannelState(callback: (state: ChannelBridgeState) => void): () => void;
  onChannelSession(callback: (event: ChannelSessionEvent) => void): () => void;
}

declare global {
  interface Window {
    coreai: CoreAiBridge;
  }
}

interface WaitingApproval {
  id: number;
  workspace: string;
  workspaceKey?: string;
  sessionId: string;
  callId: string;
  approvalId?: string | null;
  toolName: string;
  arguments: string | null;
  suggestedPattern: string | null;
  /** The subagent that asks; null for the session's own agent. */
  taskId: string | null;
  taskName: string | null;
  title: string | null;
}

/** What the main process continued after a restart, across all workspaces. */
interface ResumeReport {
  id: number;
  continued: Array<{ workspace: string; sessionId: string; title: string | null }>;
  failed: Array<{ workspace: string; sessionId: string; title: string | null; error: string }>;
}

type NavKey = 'sessions' | 'hub' | 'skills' | 'memory' | 'schedules' | 'plugins' | 'usage' | 'settings';

interface SessionRow { sessionId: string; title?: string; updatedAt?: string; status?: string; state?: string; persistenceFailed?: boolean }
interface UiTool {
  callId: string;
  name: string;
  status: string;
  /** Local start time; drives the live duration while the call is still running. */
  startedAt?: number;
  durationMs?: number;
  /** Set when this call ran inside a subagent; names the `task` call that spawned it. */
  parentCallId?: string | null;
  node?: HTMLElement;
  statusNode?: HTMLElement;
  resultNode?: HTMLElement;
  durationNode?: HTMLElement;
  childrenNode?: HTMLElement;
  childCount?: number;
  setChildCount?: (count: number) => void;
}

/**
 * One row of the message's "Tasks" chip: a background task (launched through task / run_bash_command
 * with run_in_background) whose status outlives the turn, or a scheduled-task creation (a static
 * record — a schedule fires later or on another day, so it never "runs" in the conversation).
 */
interface UiTask {
  status: string;
  node: HTMLElement;
  statusNode: HTMLElement;
}

const SECTION_PAGE_SIZE = 10;
const COLLAPSE_KEY = 'coreai.sessionsCollapsed';
const SESSIONS_TAB_KEY = 'coreai.sessionsTab';
type SessionsTab = 'local' | 'server';

type SettingsTabKey = 'general' | 'appearance' | 'models' | 'tools' | 'channels' | 'about';

const NAV: Array<{ key: NavKey; label: string; icon: keyof typeof ICONS; keywords?: string }> = [
  { key: 'sessions', label: 'Sessions', icon: 'sessions' },
  { key: 'skills', label: 'Skills', icon: 'skills' },
  { key: 'memory', label: 'Memory', icon: 'memory' },
  { key: 'schedules', label: 'Scheduled tasks', icon: 'schedules' },
  { key: 'hub', label: 'Hub', icon: 'hub' },
  { key: 'plugins', label: 'Plugins', icon: 'plugins' },
  { key: 'usage', label: 'Usage', icon: 'usage', keywords: 'tokens cost requests statistics models quota' },
  { key: 'settings', label: 'Settings', icon: 'settings' },
];
/** Pages behind the sidebar's Library button, in menu order. */
const LIBRARY_KEYS: readonly NavKey[] = ['skills', 'memory', 'hub', 'plugins', 'schedules', 'usage'];

const state: {
  info: any;
  approvalPolicy: string;
  workspace: string | null;
  workspaces: string[];
  summaries: WorkspaceSummary[];
  auth: AuthStatus | null;
  defaultExists: boolean;
  nav: NavKey;
  sessions: SessionRow[];
  sessionCursor: string | null;
  hasMoreSessions: boolean;
  /** Sessions created here whose first turn has not saved yet — a listing must not drop them. */
  pendingSessionIds: Set<string>;
  sessionsCollapsed: boolean;
  sessionsTab: SessionsTab;
  sessionId: string | null;
  sessionTitle: string;
  status: string;
  models: Array<{ model: string; connectionId?: string; provider?: string; providerType?: string; upstreamProvider?: string; source?: string; displayName?: string; reasoningEfforts?: string[] }>;
  connections: ConnectionOption[];
  defaultConnectionId: string | null;
  modelSource: string | null;
  currentConnectionId: string | null;
  currentModel: string | null;
  currentProvider: string | null;
  /** Connection + model picked in a blank window (no session yet); applied when the first message creates the session. */
  pendingBinding: PendingBinding | null;
  modelGetMeta: ModelGetMeta | null;
  dismissedStaleKey: string | null;
  providers: ProviderListResult | null;
  thinkingLevel: string;
  pendingThinking: { connectionId: string; model: string; level: string } | null;
  pendingEngineRestart: boolean;
  browserStatus: BrowserStatus | null;
  browserStarting: boolean;
  artifactBase: string | null;
  artifacts: ArtifactEntry[];
  sidebarCollapsed: boolean;
  sidebarAutoCollapsed: boolean;
  colorScheme: string;
  chatBackgroundImage: string | null;
  chatBackgroundName: string | null;
  chatBackgroundOpacity: number;
  chatMessageOpacity: number;
  frostedGlass: boolean;
  update: UpdateState | null;
  capabilities: string[];
  voiceReady: boolean;
  voiceHint: string;
  notifyTarget: NotifyTargetView | null;
  notifySessions: Record<string, boolean>;
  notifyPending: boolean;
  plugins: PluginView[];
  pluginPage: { token: string; pluginId: string; pageId: string; title: string } | null;
  workspaceTrust: WorkspaceTrustState | null;
} = {
  info: null,
  approvalPolicy: 'ask',
  workspace: null,
  workspaces: [],
  summaries: [],
  auth: null,
  defaultExists: false,
  nav: 'sessions',
  sessions: [],
  sessionCursor: null,
  hasMoreSessions: false,
  pendingSessionIds: new Set(),
  sessionsCollapsed: localStorage.getItem(COLLAPSE_KEY) === '1',
  sessionsTab: localStorage.getItem(SESSIONS_TAB_KEY) === 'server' ? 'server' : 'local',
  sessionId: null,
  sessionTitle: '',
  status: 'idle',
  models: [],
  connections: [],
  defaultConnectionId: null,
  modelSource: null,
  currentConnectionId: null,
  currentModel: null,
  currentProvider: null,
  pendingBinding: null,
  modelGetMeta: null,
  dismissedStaleKey: null,
  providers: null,
  thinkingLevel: 'off',
  pendingThinking: null,
  pendingEngineRestart: false,
  browserStatus: null,
  browserStarting: false,
  artifactBase: null,
  artifacts: [],
  sidebarCollapsed: false,
  sidebarAutoCollapsed: false,
  colorScheme: 'system',
  chatBackgroundImage: null,
  chatBackgroundName: null,
  chatBackgroundOpacity: DEFAULT_CHAT_BACKGROUND_OPACITY,
  chatMessageOpacity: DEFAULT_CHAT_MESSAGE_OPACITY,
  frostedGlass: true,
  update: null,
  capabilities: [],
  voiceReady: false,
  voiceHint: 'Voice input',
  notifyTarget: null,
  notifySessions: {},
  notifyPending: false,
  plugins: [],
  pluginPage: null,
  workspaceTrust: null,
};

let chatView: HTMLElement | null = null;
let sessionItemsEl: HTMLElement | null = null;
let sessionStackEl: HTMLElement | null = null;
let chatTabsEl: HTMLElement | null = null;
let tracePane: TracePane | null = null;
/** Created with the first chat view and kept: running terminals outlive the view around them. */
let panelDock: PanelDock | null = null;
/** In-progress sidebar rename; the draft survives a list refresh so a running turn cannot eat it. */
let sessionRename: { workspace: string; sessionId: string; previous: string; value: string; select: boolean } | null = null;
let sessionMenu: HTMLElement | null = null;
let disposeSessionMenu: (() => void) | null = null;
let composerEl: HTMLElement | null = null;
let composerInput: HTMLTextAreaElement | null = null;
let composerCollapse: ComposerCollapseController | null = null;
let composerControlsEl: HTMLElement | null = null;
let composerAttachEl: HTMLElement | null = null;
let composerMicEl: HTMLButtonElement | null = null;
let voiceRecorder: VoiceRecorder | null = null;
let voiceStatus: 'idle' | 'recording' | 'transcribing' = 'idle';
let composerAutoGrow: (() => void) | null = null;
/** Per-session view state: composer draft, right-dock tab, artifact selection/unread/scope. */
const surfaces = new SessionSurfaces((dropped) => panelDock?.closeTerminals(terminalIds(dropped)));
/** Artifacts attributed to each session; the workspace-wide list in `state.artifacts` stays separate. */
const sessionArtifacts = new Map<string, ArtifactEntry[]>();
/** Guards the two artifact-list responses against a later refresh (session switch, retoggle). */
let artifactRefreshToken = 0;
/** The mounted session's surface; the blank +New window uses the store's draft surface. */
let surface: SessionSurface = surfaces.get(null);
/** Sessions whose background turn is driving the shared browser right now (sidebar badge). */
const browserBusy = new Set<string>();
/** browser-use tool call per session: CDP has no session id, so results are matched by callId. */
const browserCalls = new Map<string, string | null>();
/** Attachments staged for the open session and not yet sent; cleared when the session changes. */
let pendingAttachments: PendingAttachment[] = [];
let chatTitleEl: HTMLElement | null = null;
let chatWorkspaceEl: HTMLElement | null = null;
let chatBadgesEl: HTMLElement | null = null;
let statusChip: HTMLElement | null = null;
let stopButton: HTMLButtonElement | null = null;
let composerAttachBtn: HTMLButtonElement | null = null;
let composerSendBtn: HTMLButtonElement | null = null;
let composerStopBtn: HTMLButtonElement | null = null;
let chatNotifyBtn: HTMLButtonElement | null = null;
let browserToolbarEl: HTMLElement | null = null;
let lastNonSettingsNav: NavKey = 'sessions';
let libraryMenu: HTMLElement | null = null;
let disposeLibraryMenu: (() => void) | null = null;
let browserPanelEl: HTMLElement | null = null;
let browserBodyEl: HTMLElement | null = null;
let browserAddressEl: HTMLInputElement | null = null;
let browserTabsEl: HTMLElement | null = null;
let browserDotEl: HTMLElement | null = null;
let browserHintEl: HTMLElement | null = null;
let browserBackEl: HTMLButtonElement | null = null;
let browserForwardEl: HTMLButtonElement | null = null;
let browserReloadEl: HTMLButtonElement | null = null;
let browserOpenExternalEl: HTMLButtonElement | null = null;
let browserFullscreenEl: HTMLButtonElement | null = null;
let artifactFullscreenEl: HTMLButtonElement | null = null;
let browserToggleEl: HTMLButtonElement | null = null;
let browserBoundsTimer: number | null = null;
let browserBoundsValue: string | null = null;
let browserResizeObserver: ResizeObserver | null = null;
let sidebarToggleEl: HTMLButtonElement | null = null;
let settingsNavEl: HTMLButtonElement | null = null;
let settingsBadgeEl: HTMLElement | null = null;
let rightDockEl: HTMLElement | null = null;
let rightDockCloseEl: HTMLButtonElement | null = null;
let rightDockToggleEl: HTMLButtonElement | null = null;
let dockResizerEl: HTMLElement | null = null;
let sidebarUserPrefCollapsed = localStorage.getItem('coreai.sidebarCollapsed') === '1';
let sidebarDockOverride: 'expanded' | 'collapsed' | null = null;
let browserBoundsSeq = 0;
let dockSlideTimer: number | null = null;
let updateUi: UpdateUiController | null = null;
const navScrollByRealm: Record<SessionsTab, number> = { local: 0, server: 0 };
let lastRenderedNavRealm: SessionsTab | null = null;
let toastTimer: number | null = null;
/** The window-level fullscreen class follows the mounted surface but is applied once. */
let appliedDockFullscreen = false;
let rightDockTabsEl: HTMLElement | null = null;
let dockTabStripEl: HTMLElement | null = null;
let dockHeaderActionsEl: HTMLElement | null = null;
let dockLauncherEl: HTMLElement | null = null;
let dockLauncherInputEl: HTMLInputElement | null = null;
let dockLauncherResultsEl: HTMLElement | null = null;
let dockLauncherQuery = '';
let dockLauncherSelectedIdx = -1;
let dockLauncherShowAllArtifacts = false;
let dockTabBeforeLauncher: DockTabEntry | null = null;
let lastDockTabsKey = '';
let lastDockActionsKey = '';
let browserStartPromise: Promise<void> | null = null;
/** Mirrors the setting, so a click does not have to wait for it. */
let chatLinkTarget: LinkTarget = 'panel';
let artifactBodySeq = 0;
let pluginDockPanelsEl: HTMLElement | null = null;
let workspaceTrustBannerEl: HTMLElement | null = null;
/** Plugin dock panels rebuilt from the active contributions on every plugin refresh. */
let pluginDockNodes: Array<{ key: string; title: string; panel: HTMLElement }> = [];
let artifactsToggleEl: HTMLButtonElement | null = null;
let artifactPaneEl: HTMLElement | null = null;
let artifactBodyEl: HTMLElement | null = null;
let activeArtifactImageViewer: ImageViewerHandle | null = null;
/** Artifacts produced by a tool call, keyed by callId, so the tool card can show a thumbnail. */
const artifactByCallId = new Map<string, ArtifactEntry>();
/** Explicit turn artifacts emitted as `artifact` custom events, keyed by assistant bubble. */
const explicitArtifactsByBubble = new WeakMap<HTMLElement, ArtifactEntry[]>();

interface MemoryRun {
  runId: string;
  trigger: string;
  running: boolean;
  durationMs: number | null;
  cursor: number | null;
  added: string[];
  updated: string[];
  note: string | null;
}

interface MemoryUi {
  toggle: AssistToggle;
  list: HTMLElement;
  runs: MemoryRun[];
}

/** Memory chips live per message: extraction completes long after the turn that triggered it ended. */
const memoryUi = new WeakMap<HTMLElement, MemoryUi>();

interface StreamingState {
  view: SessionView;
  text: string;
  /** Text already handed to the markdown renderer; a flush only pays for what changed. */
  renderedText: string;
  /** Whether the last markdown paint ran in streaming mode (deferring remote `<video>` mount). */
  renderedStreaming?: boolean;
  /** Coalesces streaming renders on a timer, never a frame: occluded windows produce no frames. */
  renderTimer: ReturnType<typeof setTimeout> | null;
  bubble: HTMLElement;
  body: HTMLElement;
  /** One panel per turn; each model round adds a numbered section inside it. */
  reasoningToggle: AssistToggle | null;
  reasoningScroller: HTMLElement | null;
  reasoningBlocks: ReasoningBlock[];
  activeReasoning: ReasoningBlock | null;
  reasoningTotalMs: number;
  reasoningTick: ReturnType<typeof setInterval> | null;
  reasoningLiveStart: number | null;
  chips: HTMLElement | null;
  panels: HTMLElement | null;
  toolsPanel: HTMLElement | null;
  toolsToggle: AssistToggle | null;
  /** Tools started under this bubble: the chip's count and time total describe exactly these rows. */
  tools: UiTool[];
  compressionToggle: AssistToggle | null;
  compressionRows: number;
  taskToggle: AssistToggle | null;
  toolUses: Map<ToolUseKind, ToolUseChip> | null;
  /** Artifacts emitted during this turn, rendered inline in the chat bubble. */
  artifacts: ArtifactEntry[];
}

/**
 * One reasoning block inside the turn's thinking panel. Chunks append to `text`; `rendered`
 * tracks how much of it reached the DOM, so a long thought is not rewritten on every tick.
 */
interface ReasoningBlock {
  text: string;
  rendered: string;
  renderQueued: boolean;
  renderTimer: ReturnType<typeof setTimeout> | null;
  body: HTMLElement;
  scroller: HTMLElement;
  head: HTMLElement;
}

/**
 * One session window: its own transcript DOM plus every piece of live turn state (streaming
 * bubble, turn clock, tool map, approval bar). Views stay alive off-screen so a session that is
 * still working keeps updating while the user looks at another one — switching only mounts and
 * unmounts the DOM, it never rebuilds turn state.
 */
interface SessionView {
  sessionId: string | null;
  /** Remote views run the same transcript, but must never trigger local browser/approval/artifact side effects. */
  backend: 'local' | 'remote';
  agentLabel: string | null;
  root: HTMLElement;
  transcript: HTMLElement;
  stick: boolean;
  savedScrollTop: number | null;
  streaming: StreamingState | null;
  turnClock: TurnClock | null;
  toolMap: Map<string, UiTool>;
  taskMap: Map<string, UiTask>;
  pendingTaskStatus: Map<string, string>;
  /** The bar of the session's oldest waiting approval; the others follow once it is answered. */
  approvalBar: { id: number; root: HTMLElement; position: HTMLElement } | null;
  /** Offers to continue a run that a restart cut off and nothing has continued. */
  interruptedBar: HTMLElement | null;
  /** A message typed into the running turn is on screen; the next turn's records must not draw it again. */
  steeredHere: boolean;
  planBlock: HTMLElement | null;
  /** Quick replies and rich cards: both answer with the next user message and lock while a turn runs. */
  cards: Array<{ setBusy: (busy: boolean) => void }>;
  pendingMemoryRun: { wrapper: HTMLElement; ui: MemoryUi; run: MemoryRun } | null;
  status: string;
  historyLoaded: boolean;
  historyLoading: boolean;
  pendingEvents: any[];
  /** Record-backed history; null until a transcript-capable engine answers. */
  transcriptData: {
    records: TranscriptRecord[];
    seqs: Set<number>;
    model: TranscriptModel;
    nextBeforeSeq: number | null;
    partials: Array<{ turnId: string; side: 'head' | 'tail' }>;
    source: 'transcript' | 'projection' | 'mixed';
  } | null;
  pendingRecords: TranscriptRecord[];
}

/** The +New conversation has no engine session yet; its blank window is still a view. */
const DRAFT_VIEW_KEY = '';
const views = new Map<string, SessionView>();
/** Views whose send is still being placed (session creation / session/send) — not engine turns yet. */
const sendingViews = new Set<SessionView>();
const viewResizeObservers = new WeakMap<SessionView, ResizeObserver>();
let mountedView: SessionView | null = null;

function viewKey(sessionId: string | null): string {
  return sessionId ?? DRAFT_VIEW_KEY;
}

function findSessionView(sessionId: string | null): SessionView | null {
  return views.get(viewKey(sessionId)) ?? null;
}

function activeSessionView(): SessionView | null {
  return findSessionView(state.sessionId);
}

function createSessionView(sessionId: string | null, backend: 'local' | 'remote' = 'local', agentLabel: string | null = null): SessionView {
  const root = el('div', 'session-view');
  const transcript = el('div', 'transcript');
  root.append(transcript);
  const view: SessionView = {
    sessionId,
    backend,
    agentLabel,
    root,
    transcript,
    stick: true,
    savedScrollTop: null,
    streaming: null,
    turnClock: null,
    toolMap: new Map(),
    taskMap: new Map(),
    pendingTaskStatus: new Map(),
    approvalBar: null,
    interruptedBar: null,
    steeredHere: false,
    planBlock: null,
    cards: [],
    pendingMemoryRun: null,
    status: 'idle',
    // A draft window has nothing on disk; a real session loads its history before events apply.
    historyLoaded: sessionId == null,
    historyLoading: false,
    pendingEvents: [],
    transcriptData: null,
    pendingRecords: [],
  };
  transcript.addEventListener('scroll', () => {
    const distance = transcript.scrollHeight - transcript.scrollTop - transcript.clientHeight;
    view.stick = distance < 60;
    view.savedScrollTop = transcript.scrollTop;
  });
  transcript.addEventListener('click', (event) => {
    const anchor = (event.target as HTMLElement).closest('a');
    if (!anchor || event.defaultPrevented) return;
    event.preventDefault();
    const rawHref = anchor.getAttribute('href');
    const resolved = resolveRemoteUrl(rawHref, activeRemoteServerUrl() ?? state.auth?.serverUrl) ?? anchor.href;
    void openChatLink(resolved, event, rawHref);
  });
  // A message's line count depends on the transcript width (window or sidebar resize), and a view
  // can be built off-screen; re-fold long messages whenever the mounted box gets laid out.
  if (typeof ResizeObserver !== 'undefined') {
    const observer = new ResizeObserver(() => {
      refreshUserMessageCollapses(view);
      // The composer collapse/expand animates the transcript's height; a reader following the
      // newest output must stay pinned to the bottom through the resize instead of drifting up.
      if (view.stick) scrollTranscript(view);
    });
    observer.observe(transcript);
    viewResizeObservers.set(view, observer);
  }
  // Remote views are hosted by remoteChat, not by the local session router; keeping them out of
  // this map prevents idle-view sweeping from disposing a conversation that is still on screen.
  if (backend === 'local') views.set(viewKey(sessionId), view);
  return view;
}

function ensureSessionView(sessionId: string | null): SessionView {
  return findSessionView(sessionId) ?? createSessionView(sessionId);
}

/** Applies the mounted session's surface: composer draft, dock tab, fullscreen and artifact view. */
function applySurface(): void {
  dockLauncherQuery = '';
  dockLauncherSelectedIdx = -1;
  dockLauncherShowAllArtifacts = false;
  if (dockLauncherInputEl) dockLauncherInputEl.value = '';
  if (composerInput) {
    composerInput.value = surface.draft;
    composerAutoGrow?.();
  }
  setDockFullscreen(surface.dockFullscreen);
  renderChatTabs();
  renderDock();
  renderArtifactPanel();
  if (surface.dock === 'artifacts') void refreshArtifactBaseline();
}

/** Mounts a view (unmounting the previous one) and freezes idle off-screen views. */
function showSessionView(view: SessionView): void {
  renderApprovalNotice();
  const switched = mountedView !== view;
  if (switched) {
    if (mountedView) {
      mountedView.savedScrollTop = mountedView.transcript.scrollTop;
      mountedView.root.remove();
    }
    mountedView = view;
    surface = surfaces.get(view.sessionId);
  }
  if (sessionStackEl && view.root.parentElement !== sessionStackEl) sessionStackEl.append(view.root);
  renderApprovalBar(view);
  // A detached view measures as empty; mount is the first moment its long messages can fold.
  refreshUserMessageCollapses(view);
  if (switched) applySurface();
  applyComposerStatus(view.status);
  if (view.stick) view.transcript.scrollTop = view.transcript.scrollHeight;
  else if (view.savedScrollTop != null) view.transcript.scrollTop = view.savedScrollTop;
  sweepIdleViews(view);
}

function disposeSessionView(view: SessionView): void {
  if (view.streaming) stopReasoningTick(view.streaming);
  stopTurnClock(view);
  viewResizeObservers.get(view)?.disconnect();
  viewResizeObservers.delete(view);
  view.root.remove();
  if (views.get(viewKey(view.sessionId)) === view) views.delete(viewKey(view.sessionId));
  if (mountedView === view) mountedView = null;
}

/** Workspace switches drop every window: the engine behind them is gone with the workspace. */
function disposeAllSessionViews(): void {
  for (const view of [...views.values()]) disposeSessionView(view);
  mountedView = null;
}

/** Sessions without a turn in flight rebuild from history on reopen — only working ones are kept. */
function sweepIdleViews(keep: SessionView): void {
  for (const view of [...views.values()]) {
    if (view === keep || view === mountedView) continue;
    if (view.turnClock == null && view.status !== 'running' && !view.historyLoading) disposeSessionView(view);
  }
}

/** Live-only ticking while the model reasons; the final label is frozen from the engine duration. */
function startReasoningTick(current: StreamingState): void {
  if (current.reasoningTick != null) return;
  current.reasoningToggle?.chip.classList.add('busy');
  current.reasoningTick = setInterval(() => {
    if (current.reasoningLiveStart == null || !current.activeReasoning) return;
    current.reasoningToggle?.chip.classList.add('busy');
    current.reasoningToggle?.setLabel(`Thinking · ${formatSpan(Date.now() - current.reasoningLiveStart)}`);
  }, 1000);
}

function stopReasoningTick(current: StreamingState): void {
  if (current.reasoningTick != null) {
    clearInterval(current.reasoningTick);
    current.reasoningTick = null;
  }
  current.reasoningToggle?.chip.classList.remove('busy');
  current.reasoningLiveStart = null;
}

/** Seals the block the engine finished (or the turn ended before the complete event). */
function sealActiveReasoning(current: StreamingState, durationMs = 0): void {
  const block = current.activeReasoning;
  if (!block) return;
  flushReasoningRender(block);
  const index = current.reasoningBlocks.indexOf(block) + 1;
  block.head.textContent = durationMs > 0 ? `#${index} · ${formatSeconds(durationMs)}` : `#${index}`;
  if (durationMs > 0) current.reasoningTotalMs += durationMs;
  current.activeReasoning = null;
  updateReasoningLabel(current);
}

/** One chip per turn: the block count and total time describe the sections inside it. */
function updateReasoningLabel(current: StreamingState): void {
  const blocks = current.reasoningBlocks.length;
  if (!blocks) return;
  const total = current.reasoningTotalMs > 0 ? ` · ${formatSpan(current.reasoningTotalMs)}` : '';
  current.reasoningToggle?.setLabel(blocks > 1 ? `Thought · ${blocks} blocks${total}` : `Thought${total}`);
}

function resetStreaming(view: SessionView): void {
  const current = view.streaming;
  if (current) {
    stopReasoningTick(current);
    sealActiveReasoning(current);
    // The turn is over: paint whatever the last chunks added before the state is dropped. A frame may
    // never come for this window (occluded/backgrounded), so the final render cannot be left queued.
    flushStreamingMarkdown(current, true);
    if (current.reasoningToggle && !current.reasoningToggle.userToggled()) current.reasoningToggle.setOpen(false);
  }
  view.streaming = null;
}

/**
 * The turn's single thinking panel. Reasoning before a tool call and the reasoning after it both
 * land in here as numbered sections, so earlier thoughts survive without filling the chip row.
 */
function ensureReasoningPanel(current: StreamingState): HTMLElement {
  if (current.reasoningScroller) return current.reasoningScroller;
  const { chips, panels } = ensureAssistBlock(current);
  const toggle = createAssistToggle('Thinking…');
  toggle.chip.classList.add('reasoning-chip');
  // The panel body is the scroll container: one scroll budget for every expanded panel, and the
  // collapse footer stays visible outside it.
  const scroller = toggle.body;
  scroller.classList.add('reasoning');
  chips.prepend(toggle.chip);
  panels.append(toggle.panel);
  // Live thoughts are meant to be watched; the turn end folds the panel away.
  toggle.setOpen(true);
  toggle.onOpen(() => {
    // Reopening a finished turn starts at the first thought; a live block stays at the newest.
    if (!current.activeReasoning) scroller.scrollTop = 0;
  });
  current.reasoningToggle = toggle;
  current.reasoningScroller = scroller;
  return scroller;
}

function beginReasoningBlock(current: StreamingState): ReasoningBlock {
  const scroller = ensureReasoningPanel(current);
  const view = reasoningBlockView(current.reasoningBlocks.length + 1);
  // The header and divider of a new section are taller than the follow threshold on their own, so
  // following is judged before the section lands — otherwise #2, #3, … would never scroll into view.
  appendFollowing(scroller, () => scroller.append(view.section));
  const block: ReasoningBlock = { text: '', rendered: '', renderQueued: false, renderTimer: null, body: view.body, scroller, head: view.head };
  current.reasoningBlocks.push(block);
  return block;
}

/**
 * One text append per tick: rewriting the whole block per chunk is quadratic in its length. Timers,
 * not frames — a window Chromium considers occluded produces no animation frames, and the thought
 * would then stop updating until the window is focused again.
 */
function queueReasoningRender(block: ReasoningBlock): void {
  if (block.renderQueued) return;
  block.renderQueued = true;
  block.renderTimer = setTimeout(() => {
    block.renderQueued = false;
    block.renderTimer = null;
    flushReasoningRender(block);
  }, STREAM_RENDER_INTERVAL_MS);
}

function flushReasoningRender(block: ReasoningBlock): void {
  if (block.renderTimer != null) {
    clearTimeout(block.renderTimer);
    block.renderTimer = null;
  }
  block.renderQueued = false;
  if (block.rendered.length >= block.text.length) return;
  appendFollowing(block.scroller, () => {
    block.body.append(document.createTextNode(block.text.slice(block.rendered.length)));
    block.rendered = block.text;
  });
}

/**
 * True once the turn holds engine output: any chip beyond the turn status, a tool row, or text.
 * Text may still sit in the streaming buffers — it reaches the DOM on the next render tick, and the
 * turn-end flush repaints it before the state is dropped.
 */
function hasAssistantContent(wrapper: HTMLElement | null, current: StreamingState | null): boolean {
  if (!wrapper) return false;
  if (wrapper.querySelector('.assist-chips .assist-chip')) return true;
  if (wrapper.querySelector('.tool-entry')) return true;
  if (wrapper.querySelector('.turn-artifacts')) return true;
  if (current && (current.text.trim() || current.reasoningBlocks.length > 0 || current.artifacts.length > 0)) return true;
  const body = wrapper.querySelector('.md-body');
  return Boolean(body && (body.textContent ?? '').trim());
}

/** Drops a turn bubble that never received anything (send rejected / turn that ended empty). */
function discardEmptyTurnBubble(view: SessionView): void {
  const wrapper = view.streaming?.bubble.parentElement ?? null;
  if (wrapper && !hasAssistantContent(wrapper, view.streaming)) wrapper.remove();
}

interface TurnClock {
  startedAt: number;
  tick: ReturnType<typeof setInterval> | null;
  chip: HTMLElement | null;
  /** Sum of the first-token latencies measured for this turn's LLM calls. */
  waitingMs: number;
}

function activeTurnClock(view: SessionView): TurnClock {
  if (!view.turnClock) view.turnClock = { startedAt: Date.now(), tick: null, chip: null, waitingMs: 0 };
  return view.turnClock;
}

function startTurnTick(view: SessionView, clock: TurnClock): void {
  if (clock.tick != null) return;
  const render = () => {
    renderTurnStatus(view);
    updateToolsLabel(view);
  };
  render();
  clock.tick = setInterval(render, 1000);
}

function renderTurnStatus(view: SessionView): void {
  const clock = view.turnClock;
  if (!clock?.chip) return;
  const waiting = clock.waitingMs > 0 ? ` · Waiting · ${formatElapsed(clock.waitingMs)}` : '';
  clock.chip.textContent = `Running · ${formatElapsed(Date.now() - clock.startedAt)}${waiting}`;
}

function normalizeWorkspaceForMatch(workspace: string): string {
  const isWin = state.info?.platform === 'win32' || /^[a-zA-Z]:[\\/]/.test(workspace);
  const slashes = isWin ? workspace.replace(/\\/g, '/') : workspace;
  const normalized = slashes.replace(/\/+$/, '');
  const withRoot = isWin && /^[a-zA-Z]:$/.test(normalized) ? `${normalized}/` : normalized || '/';
  return isWin ? withRoot.toLowerCase() : withRoot;
}

function sameWorkspacePath(a: string | null | undefined, b: string | null | undefined): boolean {
  if (!a || !b) return a === b;
  if (a === b) return true;
  return normalizeWorkspaceForMatch(a) === normalizeWorkspaceForMatch(b);
}

/** Freezes the chip on the same total the turn summary reports. */
function finishTurnStatus(view: SessionView, event: any): void {
  const clock = view.turnClock;
  stopTurnClock(view);
  if (!clock?.chip) return;
  const elapsed = typeof event?.duration_ms === 'number' ? event.duration_ms : Date.now() - clock.startedAt;
  const reported = typeof event?.waiting_ms === 'number' && event.waiting_ms > 0 ? event.waiting_ms : clock.waitingMs;
  const waiting = reported > 0 ? ` · Waiting · ${formatElapsed(reported)}` : '';
  const cancelled = Boolean(event?.cancelled);
  const cancelReason = typeof event?.cancel_reason === 'string' ? event.cancel_reason : '';
  const label = event?.interrupted
    ? 'Interrupted'
    : cancelReason === 'approval_timeout'
      ? 'Timed out'
      : cancelReason === 'approval_denied' || cancelReason === 'permission_denied'
        ? 'Denied'
        : cancelled
          ? 'Cancelled'
          : 'Done';
  clock.chip.textContent = `${label} · ${formatElapsed(elapsed)}${waiting}`;
  clock.chip.classList.remove('busy');
  clock.chip.classList.add(cancelled ? 'cancelled' : 'done');
}

/** The engine reports a failed turn as an error event instead of a turn_complete (no duration payload). */
function failTurnStatus(view: SessionView): void {
  const clock = view.turnClock;
  stopTurnClock(view);
  if (!clock?.chip) return;
  clock.chip.textContent = `Failed · ${formatElapsed(Date.now() - clock.startedAt)}`;
  clock.chip.classList.remove('busy');
  clock.chip.classList.add('failed');
}

function stopTurnClock(view: SessionView): void {
  if (view.turnClock?.tick != null) clearInterval(view.turnClock.tick);
  view.turnClock = null;
}

/**
 * The engine no longer runs this view's turn (engine restart/crash): freeze the UI where it was
 * instead of leaving a chip that ticks forever and tools stuck "running".
 */
function finalizeInterruptedTurn(view: SessionView): void {
  const clock = view.turnClock;
  clearBrowserUse(view);
  resolveStaleToolStatuses(view.streaming?.bubble.parentElement ?? null);
  resolveStaleTaskStatuses(view);
  stopTurnClock(view);
  if (clock?.chip) {
    clock.chip.textContent = `Interrupted · ${formatElapsed(Date.now() - clock.startedAt)}`;
    clock.chip.classList.remove('busy');
    clock.chip.classList.add('failed');
  }
  resetStreaming(view);
  setViewStatus(view, 'idle');
}

/** A fresh engine process serves no live turns: every previously running one died with the old one. */
function finalizeTurnsForEngineRestart(): void {
  browserBusy.clear();
  browserCalls.clear();
  sessionStatus.clear();
  for (const row of state.sessions) {
    if (row.status === 'running') row.status = 'idle';
  }
  for (const view of [...views.values()]) {
    // Background tasks die with the engine and they outlive their turn, so the view holding one is
    // usually idle — sweep every view, not only the ones with a live turn (an idle view's Tasks
    // chip would otherwise spin forever: the new engine will never send that task_status).
    resolveStaleTaskStatuses(view);
    // A send that is still being placed belongs to a turn the engine has not seen yet; the fresh
    // engine is exactly the one it will be delivered to.
    if (sendingViews.has(view)) continue;
    if (view.turnClock || view.streaming || view.status === 'running') finalizeInterruptedTurn(view);
  }
  renderSessionItems();
}

// ---------- small helpers ----------

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function builtinStatusLabel(skill: BuiltinSkillEntry): string {
  if (skill.coveredBy) return `Provided by ${skill.coveredBy}`;
  if (!skill.installed) return 'Not installed';
  if (!skill.managed) return 'Unmanaged copy';
  if (skill.upToDate) return 'Installed';
  return skill.detail.includes('modified') ? 'Modified locally' : 'Update available';
}

const SVG_NS = 'http://www.w3.org/2000/svg';

/** Inline SVG set (feather-style, 24px grid, stroke = currentColor) for the nav and sidebar chrome. */
const ICONS = {
  sessions: '<path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/>',
  hub: '<circle cx="18" cy="5" r="3"/><circle cx="6" cy="12" r="3"/><circle cx="18" cy="19" r="3"/><line x1="8.59" y1="13.51" x2="15.42" y2="17.49"/><line x1="15.41" y1="6.51" x2="8.59" y2="10.49"/>',
  artifacts: '<path d="M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16z"/><polyline points="3.27 6.96 12 12.01 20.73 6.96"/><line x1="12" y1="22.08" x2="12" y2="12"/>',
  skills: '<path d="M12 3l1.8 4.9L18.7 9.7l-4.9 1.8L12 16.4l-1.8-4.9-4.9-1.8 4.9-1.8L12 3z"/><path d="M19 16l.7 1.8 1.8.7-1.8.7-.7 1.8-.7-1.8-1.8-.7 1.8-.7.7-1.8z"/>',
  schedules: '<circle cx="12" cy="12" r="9"/><polyline points="12 7 12 12 15.5 14"/>',
  usage: '<line x1="5" y1="20" x2="5" y2="13"/><line x1="12" y1="20" x2="12" y2="4"/><line x1="19" y1="20" x2="19" y2="9"/>',
  plugins: '<path d="M19.4 7.9a1.1 1.1 0 0 0 .3.9l1.5 1.5a2.4 2.4 0 0 1 0 3.4l-1.5 1.5a1 1 0 0 1-.9.3c-.5-.1-.8-.5-1-.9a2.4 2.4 0 1 0-3.2 3.2c.4.2.8.5.9 1a1 1 0 0 1-.3.9l-1.5 1.5a2.4 2.4 0 0 1-3.4 0l-1.5-1.5a1 1 0 0 0-.9-.3c-.5.1-.8.5-1 .9a2.4 2.4 0 1 1-3.2-3.2c.5-.2.9-.5 1-1a1 1 0 0 0-.3-.9L2.8 13.7a2.4 2.4 0 0 1 0-3.4l1.5-1.5a1 1 0 0 1 .9-.3c.5.1.8.5 1 1a2.4 2.4 0 1 0 3.2-3.2c-.5-.2-.9-.5-1-1a1 1 0 0 1 .3-.9L10.3 2.8a2.4 2.4 0 0 1 3.4 0l1.5 1.5a1 1 0 0 0 .9.3c.5-.1.8-.5 1-.9a2.4 2.4 0 1 1 3.2 3.2c-.5.2-.9.5-1 1z"/>',
  search: '<circle cx="11" cy="11" r="7"/><line x1="20" y1="20" x2="16.5" y2="16.5"/>',
  compose: '<path d="M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"/><path d="M18.5 2.5a2.121 2.121 0 0 1 3 3L12 15l-4 1 1-4 9.5-9.5z"/>',
  filter: '<line x1="4" y1="6" x2="20" y2="6"/><line x1="7" y1="12" x2="17" y2="12"/><line x1="10" y1="18" x2="14" y2="18"/>',
  grid: '<circle cx="8" cy="8" r="2.2"/><circle cx="16" cy="8" r="2.2"/><circle cx="8" cy="16" r="2.2"/><circle cx="16" cy="16" r="2.2"/>',
  pin: '<line x1="12" y1="17" x2="12" y2="22"/><path d="M5 17h14v-1.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V6h1a2 2 0 0 0 0-4H8a2 2 0 0 0 0 4h1v4.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24Z"/>',
  'panel-left': '<rect x="3" y="4" width="18" height="16" rx="2"/><line x1="9" y1="4" x2="9" y2="20"/>',
  'panel-right': '<rect x="3" y="4" width="18" height="16" rx="2"/><line x1="15" y1="4" x2="15" y2="20"/>',
  memory: '<path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"/><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"/>',
  settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1 0 2.83 2 2 0 0 1-2.83 0l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-2 2 2 2 0 0 1-2-2v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83 0 2 2 0 0 1 0-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1-2-2 2 2 0 0 1 2-2h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 0-2.83 2 2 0 0 1 2.83 0l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 2-2 2 2 0 0 1 2 2v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 0 2 2 0 0 1 0 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 0 1 2 2 2 2 0 0 1-2 2h-.09a1.65 1.65 0 0 0-1.51 1z"/>',
  plus: '<line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>',
  mic: '<path d="M12 1a3 3 0 0 0-3 3v8a3 3 0 0 0 6 0V4a3 3 0 0 0-3-3z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><line x1="12" y1="19" x2="12" y2="23"/><line x1="8" y1="23" x2="16" y2="23"/>',
  'chevron-left': '<polyline points="15 18 9 12 15 6"/>',
  'chevron-right': '<polyline points="9 18 15 12 9 6"/>',
  'chevron-down': '<polyline points="6 9 12 15 18 9"/>',
  'arrow-left': '<line x1="19" y1="12" x2="5" y2="12"/><polyline points="12 19 5 12 12 5"/>',
  'arrow-right': '<line x1="5" y1="12" x2="19" y2="12"/><polyline points="12 5 19 12 12 19"/>',
  'arrow-up': '<line x1="12" y1="19" x2="12" y2="5"/><polyline points="5 12 12 5 19 12"/>',
  'stop-square': '<rect x="6" y="6" width="12" height="12" rx="2.5" fill="currentColor" stroke="none"/>',
  power: '<path d="M18.36 6.64a9 9 0 1 1-12.73 0"/><line x1="12" y1="2" x2="12" y2="12"/>',
  bell: '<path d="M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9"/><path d="M13.73 21a2 2 0 0 1-3.46 0"/>',
  library: '<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/>',
  refresh: '<polyline points="23 4 23 10 17 10"/><path d="M20.49 15a9 9 0 1 1-2.12-9.36L23 10"/>',
  'arrow-up-right': '<line x1="7" y1="17" x2="17" y2="7"/><polyline points="7 7 17 7 17 17"/>',
  maximize: '<polyline points="15 3 21 3 21 9"/><polyline points="9 21 3 21 3 15"/><line x1="21" y1="3" x2="14" y2="10"/><line x1="3" y1="21" x2="10" y2="14"/>',
  minimize: '<polyline points="4 14 10 14 10 20"/><polyline points="20 10 14 10 14 4"/><line x1="14" y1="10" x2="21" y2="3"/><line x1="3" y1="21" x2="10" y2="14"/>',
  x: '<line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>',
  'more-horizontal': '<circle cx="12" cy="12" r="1"/><circle cx="19" cy="12" r="1"/><circle cx="5" cy="12" r="1"/>',
  pencil: '<path d="M12 20h9"/><path d="M16.5 3.5a2.121 2.121 0 0 1 3 3L7 19l-4 1 1-4L16.5 3.5z"/>',
  archive: '<rect x="2" y="4" width="20" height="5" rx="1"/><path d="M4 9v9a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9"/><line x1="10" y1="13" x2="14" y2="13"/>',
  restore: '<polyline points="1 4 1 10 7 10"/><path d="M3.51 15a9 9 0 1 0 2.13-9.36L1 10"/>',
  trash: '<polyline points="3 6 5 6 21 6"/><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"/>',
  changes: '<rect x="3" y="3" width="18" height="18" rx="3"/><line x1="12" y1="7" x2="12" y2="13"/><line x1="9" y1="10" x2="15" y2="10"/><line x1="9" y1="17" x2="15" y2="17"/>',
  terminal: '<polyline points="5 7 10 12 5 17"/><line x1="13" y1="17" x2="19" y2="17"/>',
  folder: '<path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/>',
  cpu: '<rect x="4" y="4" width="16" height="16" rx="2" ry="2"/><rect x="9" y="9" width="6" height="6"/><line x1="9" y1="1" x2="9" y2="4"/><line x1="15" y1="1" x2="15" y2="4"/><line x1="9" y1="20" x2="9" y2="23"/><line x1="15" y1="20" x2="15" y2="23"/><line x1="20" y1="9" x2="23" y2="9"/><line x1="20" y1="14" x2="23" y2="14"/><line x1="1" y1="9" x2="4" y2="9"/><line x1="1" y1="14" x2="4" y2="14"/>',
  lightbulb: '<circle cx="12" cy="9.5" r="5"/><path d="M9.8 15h4.4"/><path d="M10.3 18h3.4"/>',
  shield: '<path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/>',
  file: '<path d="M13 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9z"/><polyline points="13 2 13 9 20 9"/>',
  globe: '<circle cx="12" cy="12" r="9"/><line x1="3.6" y1="9" x2="20.4" y2="9"/><line x1="3.6" y1="15" x2="20.4" y2="15"/><path d="M12 3a14 14 0 0 1 0 18"/><path d="M12 3a14 14 0 0 0 0 18"/>',
  image: '<rect x="3" y="3" width="18" height="18" rx="2" ry="2"/><circle cx="8.5" cy="8.5" r="1.5"/><polyline points="21 15 16 10 5 21"/>',
  download: '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="7 10 12 15 17 10"/><line x1="12" y1="15" x2="12" y2="3"/>',
  copy: '<rect x="9" y="9" width="13" height="13" rx="2" ry="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
  check: '<polyline points="20 6 9 17 4 12"/>',
  laptop: '<rect x="3" y="4" width="18" height="12" rx="2"/><line x1="2" y1="20" x2="22" y2="20"/>',
  cloud: '<path d="M18 10h-1.26A8 8 0 1 0 9 20h9a5 5 0 0 0 0-10z"/>',
  tree: '<path d="M12 2L5 12h4l-3 7h12l-3-7h4L12 2z"/><line x1="12" y1="19" x2="12" y2="22"/>',
};

function shortcutHint(key: string): string {
  return isMacPlatform() ? `⌘${key}` : `Ctrl+${key}`;
}

function icon(name: keyof typeof ICONS): SVGElement {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '2');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  svg.setAttribute('aria-hidden', 'true');
  svg.classList.add('ic');
  svg.innerHTML = ICONS[name];
  return svg;
}

function fmtBytes(size: number): string {
  if (!size && size !== 0) return '';
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`;
  return `${(size / 1024 / 1024).toFixed(1)} MB`;
}

function fmtTime(iso?: string): string {
  if (!iso) return '';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleString();
}

function displayPath(path: string): string {
  const home: string | undefined = state.info?.homedir;
  return home && path.startsWith(home) ? `~${path.slice(home.length)}` : path;
}

function todayIso(): string {
  const now = new Date();
  const month = String(now.getMonth() + 1).padStart(2, '0');
  const day = String(now.getDate()).padStart(2, '0');
  return `${now.getFullYear()}-${month}-${day}`;
}

function isDatedDefaultWorkspace(workspace: string | null): boolean {
  return Boolean(workspace && /[\\/]workspaces[\\/]\d{4}-\d{2}-\d{2}$/.test(workspace));
}

/** The dated default workspace reads as plain "default"; older ones keep their date. */
function workspaceLabel(workspace: string | null): string {
  if (!workspace) return 'default';
  if (isDatedDefaultWorkspace(workspace)) {
    const date = workspace.replace(/.*[\\/]/, '');
    return date === todayIso() ? 'default' : `default (${date})`;
  }
  return displayPath(workspace);
}

// ---------- engine access ----------

async function call(method: string, params: Record<string, unknown> = {}): Promise<any | null> {
  if (!state.workspace) {
    toast('The default workspace is not created yet — it appears on first use, or pick a folder below');
    return null;
  }
  return callIn(state.workspace, method, params);
}

/** Like `call`, for a project that is not the open one; its engine starts when it has to. */
async function callIn(workspace: string, method: string, params: Record<string, unknown> = {}): Promise<any | null> {
  const envelope = await window.coreai.call(workspace, method, params);
  if (envelope.ok) return envelope.result ?? {};
  const message = envelope.error?.message ?? 'engine call failed';
  toast(`✗ ${method}: ${message}`, 'error');
  return null;
}

/** Raw envelope for panels that render their own failure states (e.g. the Hub's not-connected view). */
async function callEnvelope(method: string, params: Record<string, unknown> = {}): Promise<Envelope> {
  if (!state.workspace) return { ok: false, error: { code: 0, message: 'no workspace connected' } };
  return window.coreai.call(state.workspace, method, params);
}

function toast(text: string, kind = '', action?: { label: string; run: () => void }): void {
  const box = document.getElementById('toast') ?? (() => {
    const node = el('div', 'toast');
    node.id = 'toast';
    document.body.append(node);
    return node;
  })();
  box.textContent = text;
  box.className = `toast ${kind} show`;
  keepClearOfNativeView(box);
  const hide = (): void => {
    toastTimer = null;
    box.classList.remove('show');
    box.querySelector('.toast-action')?.remove();
  };
  if (action) {
    const button = el('button', 'toast-action', action.label) as HTMLButtonElement;
    button.type = 'button';
    button.onclick = () => {
      hide();
      action.run();
    };
    box.append(button);
  }
  if (toastTimer !== null) window.clearTimeout(toastTimer);
  toastTimer = window.setTimeout(hide, action ? 10_000 : 2600);
}

/** The browser panel and plugin pages are native views that paint above the page and take its clicks. */
function keepClearOfNativeView(box: HTMLElement): void {
  const plugin = state.pluginPage?.token ? document.querySelector('.plugin-page-panel') : null;
  const rect = (state.pluginPage ? plugin : browserBoundsValue ? browserBodyEl : null)?.getBoundingClientRect();
  // A panel that is just being closed has no size any more, and one across the window leaves no room beside it.
  const left = rect && rect.width > 1 && rect.height > 1 && rect.left >= 200 ? rect.left : null;
  box.style.right = left === null ? '' : `${Math.round(window.innerWidth - left + 18)}px`;
  box.style.maxWidth = left === null ? '' : `${Math.min(460, Math.round(left - 36))}px`;
}

// ---------- shell ----------

interface PinnedEntry {
  kind: 'local' | 'cloud';
  id: string;
  title: string;
  workspace?: string;
  serverUrl?: string;
  agentName?: string;
}

const PINNED_KEY = 'coreai.pinnedSessions';
let sidebarSearchQuery = '';
let sidebarFilterOpen = false;
let sidebarMoreOpen = false;
let activeSettingsTab: SettingsTabKey = 'general';
const collapsedProjects = new Set<string>();
const expandedProjects = new Set<string>();
const ARCHIVED_PAGE_SIZE = 10;
let archivedOpen = false;
let archivedShown = ARCHIVED_PAGE_SIZE;

function loadPinnedSessions(): PinnedEntry[] {
  try {
    const parsed = JSON.parse(localStorage.getItem(PINNED_KEY) ?? '[]');
    return Array.isArray(parsed) ? parsed.filter((e): e is PinnedEntry => e && typeof e.id === 'string' && (e.kind === 'local' || e.kind === 'cloud')) : [];
  } catch {
    return [];
  }
}

let pinnedSessions: PinnedEntry[] = loadPinnedSessions();

function savePinnedSessions(): void {
  try {
    localStorage.setItem(PINNED_KEY, JSON.stringify(pinnedSessions.slice(0, 20)));
  } catch {
    // ignore storage failures
  }
}

function isPinnedSession(kind: 'local' | 'cloud', id: string): boolean {
  return pinnedSessions.some((entry) => entry.kind === kind && entry.id === id);
}

function togglePinSession(entry: PinnedEntry): void {
  const exists = isPinnedSession(entry.kind, entry.id);
  if (exists) {
    pinnedSessions = pinnedSessions.filter((item) => !(item.kind === entry.kind && item.id === entry.id));
    toast('Unpinned conversation');
  } else {
    pinnedSessions = [entry, ...pinnedSessions.filter((item) => !(item.kind === entry.kind && item.id === entry.id))].slice(0, 20);
    toast('Pinned to top of sidebar');
  }
  savePinnedSessions();
  renderSidebar();
}

function renameSessionPin(sessionId: string, title: string): void {
  if (!isPinnedSession('local', sessionId)) return;
  pinnedSessions = pinnedSessions.map((entry) => entry.kind === 'local' && entry.id === sessionId ? { ...entry, title } : entry);
  savePinnedSessions();
  renderSidebar();
}

/** A conversation that was archived or deleted has no place at the top of the sidebar. */
function dropSessionPin(sessionId: string): void {
  if (!isPinnedSession('local', sessionId)) return;
  pinnedSessions = pinnedSessions.filter((entry) => entry.kind !== 'local' || entry.id !== sessionId);
  savePinnedSessions();
  renderSidebar();
}

/** Pins of a project that left the list wait for it to come back: they could not be opened meanwhile. */
function isListedProject(workspace: string | undefined): boolean {
  if (!workspace || workspace === state.workspace || !state.summaries.length) return true;
  return state.summaries.some((summary) => summary.path === workspace);
}

function projectDisplayName(workspace: string): string {
  if (isDatedDefaultWorkspace(workspace)) return workspaceLabel(workspace);
  const trimmed = workspace.replace(/[\\/]+$/, '');
  const parts = trimmed.split(/[\\/]/);
  return parts[parts.length - 1] || workspaceLabel(workspace);
}

function ensureBrandActions(): void {
  const brand = document.querySelector('#sidebar .brand');
  if (!(brand instanceof HTMLElement)) return;
  let actions = brand.querySelector('.brand-actions') as HTMLElement | null;
  if (!actions) {
    actions = el('div', 'brand-actions');
    const searchBtn = el('button', 'brand-icon-btn') as HTMLButtonElement;
    searchBtn.type = 'button';
    searchBtn.dataset.role = 'cmdk';
    searchBtn.title = `Search & Command palette (${shortcutHint('K')})`;
    searchBtn.setAttribute('aria-label', 'Command palette');
    searchBtn.append(icon('search'));
    searchBtn.onclick = () => openAppCommandPalette();

    actions.append(searchBtn);
    brand.append(actions);
  }
}

function closeLibraryMenu(): void {
  libraryMenu?.remove();
  libraryMenu = null;
  disposeLibraryMenu?.();
  disposeLibraryMenu = null;
}

function openLibraryMenu(anchor: HTMLElement): void {
  if (libraryMenu) {
    closeLibraryMenu();
    return;
  }
  closeProfileMenu();
  closeConnectionPopover();
  const menu = el('div', 'profile-menu library-menu');
  if (state.sessionsTab === 'server') {
    menu.append(el('div', 'library-menu-note', 'For Local chats on this computer. Cloud agents are configured on the server.'));
  }
  for (const key of LIBRARY_KEYS) {
    const item = NAV.find((n) => n.key === key);
    if (!item) continue;
    const isActive = state.nav === item.key && !(item.key === 'plugins' && state.pluginPage);
    const btn = el('button', `library-menu-item${isActive ? ' active' : ''}`) as HTMLButtonElement;
    btn.type = 'button';
    btn.dataset.nav = item.key;
    btn.append(icon(item.icon), el('span', undefined, item.label));
    btn.onclick = () => {
      closeLibraryMenu();
      dismissPluginPage();
      state.nav = item.key;
      renderSidebar();
      void renderContent();
    };
    menu.append(btn);
  }
  const pluginPages = pluginPageRows();
  if (pluginPages.length > 0) {
    menu.append(el('div', 'profile-menu-sep'));
    for (const row of pluginPages) {
      const active = state.pluginPage?.pluginId === row.pluginId && state.pluginPage?.pageId === row.page.id;
      const pBtn = el('button', `library-menu-item${active ? ' active' : ''}`) as HTMLButtonElement;
      pBtn.type = 'button';
      pBtn.append(icon('artifacts'), el('span', undefined, row.page.title));
      pBtn.title = `${row.pluginName}: ${row.page.title}`;
      pBtn.onclick = () => {
        closeLibraryMenu();
        void openPluginPage(row.pluginId, row.page.id, row.page.title);
      };
      menu.append(pBtn);
    }
  }
  document.body.append(menu);
  const rect = anchor.getBoundingClientRect();
  menu.style.left = `${Math.max(8, rect.left)}px`;
  menu.style.bottom = `${Math.max(8, window.innerHeight - rect.top + 6)}px`;
  menu.style.minWidth = `${Math.max(216, Math.round(rect.width))}px`;
  libraryMenu = menu;

  const onDown = (event: MouseEvent) => {
    if (!menu.contains(event.target as Node) && !anchor.contains(event.target as Node)) closeLibraryMenu();
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') closeLibraryMenu();
  };
  document.addEventListener('mousedown', onDown);
  document.addEventListener('keydown', onKey);
  disposeLibraryMenu = () => {
    document.removeEventListener('mousedown', onDown);
    document.removeEventListener('keydown', onKey);
  };
}

function ensureSidebarScope(): void {
  const scope = document.getElementById('sidebar-scope');
  if (!scope || scope.dataset.ready === '1') return;
  scope.dataset.ready = '1';
  scope.append(buildSessionsTabs(false));

  const newChatBtn = el('button', 'nav-item nav-item-new') as HTMLButtonElement;
  newChatBtn.type = 'button';
  newChatBtn.dataset.role = 'scope-new-chat';
  newChatBtn.append(
    icon('compose'),
    el('span', 'nav-text', 'New chat'),
    el('span', 'nav-kbd', shortcutHint('N')),
  );
  newChatBtn.onclick = () => {
    if (state.sessionsTab === 'server') void startRemoteConversation();
    else {
      selectSessionsTab('local');
      void startNewConversation();
    }
  };
  scope.append(newChatBtn);
}

function syncSidebarScope(): void {
  const isCloud = state.sessionsTab === 'server';
  const newHint = isCloud
    ? `Chat with a cloud agent (${shortcutHint('N')})`
    : `New local chat (${shortcutHint('N')})`;

  for (const btn of document.querySelectorAll<HTMLButtonElement>('.sessions-tab[data-realm]')) {
    const tab = btn.dataset.realm as SessionsTab;
    const active = state.sessionsTab === tab;
    btn.classList.toggle('active', active);
    btn.setAttribute('aria-pressed', active ? 'true' : 'false');
  }
  const scopeNew = document.querySelector<HTMLButtonElement>('[data-role="scope-new-chat"]');
  if (scopeNew) {
    scopeNew.title = newHint;
    const kbd = scopeNew.querySelector('.nav-kbd');
    if (kbd) kbd.textContent = shortcutHint('N');
  }
  const collapsedNew = document.querySelector<HTMLButtonElement>('[data-role="collapsed-new-chat"]');
  if (collapsedNew) {
    collapsedNew.title = newHint;
    collapsedNew.setAttribute('aria-label', isCloud ? 'New cloud chat' : 'New local chat');
  }
}

function renderSidebar(): void {
  const nav = document.getElementById('nav') as HTMLElement;
  if (lastRenderedNavRealm !== null && nav.offsetParent !== null) {
    navScrollByRealm[lastRenderedNavRealm] = nav.scrollTop;
  }
  const focusedSearch = document.activeElement instanceof HTMLInputElement
    && document.activeElement.classList.contains('sidebar-search-input');
  const searchSelStart = focusedSearch ? (document.activeElement as HTMLInputElement).selectionStart : null;
  const searchSelEnd = focusedSearch ? (document.activeElement as HTMLInputElement).selectionEnd : null;

  ensureSidebarScope();
  nav.replaceChildren();
  sessionItemsEl = null;

  if (sidebarFilterOpen || sidebarSearchQuery) {
    nav.append(buildSessionsSearch());
  }

  const modePinned = pinnedSessions.filter((entry) =>
    (state.sessionsTab === 'server' ? entry.kind === 'cloud' : entry.kind === 'local' && isListedProject(entry.workspace))
    && (!sidebarSearchQuery.trim() || entry.title.toLowerCase().includes(sidebarSearchQuery.trim().toLowerCase())),
  );
  if (modePinned.length > 0) {
    const pinBlock = el('div', 'sidebar-section-block');
    pinBlock.append(el('div', 'sidebar-section-title', 'Pinned'));
    for (const entry of modePinned) {
      const active = state.nav === 'sessions'
        && (entry.kind === 'local'
          ? state.sessionsTab === 'local' && state.sessionId === entry.id
          : state.sessionsTab === 'server' && activeRemoteSessionId() === entry.id);
      const wrap = el('div', `project-session-row pinned-row${active ? ' active' : ''}`);
      const btn = el('button', 'project-session-btn') as HTMLButtonElement;
      btn.type = 'button';
      btn.append(el('span', 'project-session-title', entry.title));
      btn.title = entry.workspace ? `${entry.title} · ${projectDisplayName(entry.workspace)}` : entry.title;
      btn.onclick = () => {
        if (entry.kind === 'cloud' && entry.serverUrl) {
          openRemoteConversation(entry.serverUrl, entry.id, entry.agentName ?? null, entry.title);
        } else if (entry.workspace && entry.workspace !== state.workspace) {
          void openWorkspaceSession(entry.workspace, entry.id);
        } else {
          selectSessionsTab('local');
          if (entry.id !== state.sessionId) void openSession(entry.id);
          else void showConversationView();
        }
      };
      const unpin = el('button', 'project-row-action pinned') as HTMLButtonElement;
      unpin.type = 'button';
      unpin.title = 'Unpin';
      unpin.append(icon('pin'));
      unpin.onclick = (event) => {
        event.stopPropagation();
        togglePinSession(entry);
      };
      wrap.append(btn, unpin);
      pinBlock.append(wrap);
    }
    nav.append(pinBlock);
  }

  const buildFilterToggleBtn = (): HTMLButtonElement => {
    const filterBtn = el('button', `section-icon-btn${sidebarFilterOpen || sidebarSearchQuery ? ' active' : ''}`) as HTMLButtonElement;
    filterBtn.type = 'button';
    filterBtn.title = 'Filter conversations';
    filterBtn.setAttribute('aria-label', 'Filter conversations');
    filterBtn.append(icon('filter'));
    filterBtn.onclick = () => {
      sidebarFilterOpen = !sidebarFilterOpen;
      if (!sidebarFilterOpen && sidebarSearchQuery) sidebarSearchQuery = '';
      renderSidebar();
      if (sidebarFilterOpen) {
        document.querySelector<HTMLInputElement>('.sidebar-search-input')?.focus();
      }
    };
    return filterBtn;
  };

  if (state.sessionsTab === 'server') {
    const cloudHeader = el('div', 'sidebar-section-head');
    cloudHeader.append(el('span', 'sidebar-section-title', 'Agents'));
    if (state.auth?.loggedIn) {
      const cloudActs = el('div', 'sidebar-section-actions');
      const newCloud = el('button', 'section-icon-btn') as HTMLButtonElement;
      newCloud.type = 'button';
      newCloud.title = 'Chat with a cloud agent';
      newCloud.append(icon('plus'));
      newCloud.onclick = () => void startRemoteConversation();
      const reloadCloud = el('button', 'section-icon-btn') as HTMLButtonElement;
      reloadCloud.type = 'button';
      reloadCloud.title = 'Reload cloud conversations';
      reloadCloud.setAttribute('aria-label', 'Reload cloud conversations');
      reloadCloud.append(icon('refresh'));
      reloadCloud.onclick = () => void refreshRemoteSessions();
      cloudActs.append(buildFilterToggleBtn(), newCloud, reloadCloud);
      cloudHeader.append(cloudActs);
    }
    nav.append(cloudHeader);
    renderRemoteSidebar(nav, state.nav === 'sessions', sidebarSearchQuery);
  } else {
    const projHeader = el('div', 'sidebar-section-head');
    projHeader.append(el('span', 'sidebar-section-title', 'Projects'));
    const projActs = el('div', 'sidebar-section-actions');
    const addWs = el('button', 'section-icon-btn') as HTMLButtonElement;
    addWs.type = 'button';
    addWs.title = 'Open workspace folder…';
    addWs.append(icon('plus'));
    addWs.onclick = async () => {
      const picked = await window.coreai.chooseWorkspace();
      if (picked) {
        await connect(picked);
        await loadSummaries();
        renderSidebar();
      }
    };
    const reloadLocal = el('button', 'section-icon-btn') as HTMLButtonElement;
    reloadLocal.type = 'button';
    reloadLocal.title = 'Reload session list';
    reloadLocal.setAttribute('aria-label', 'Reload session list');
    reloadLocal.append(icon('refresh'));
    reloadLocal.onclick = () => void reloadSessionList(reloadLocal);
    projActs.append(buildFilterToggleBtn(), addWs, reloadLocal);
    projHeader.append(projActs);
    nav.append(projHeader);

    const sub = el('div', 'projects-tree');
    sessionItemsEl = sub;
    nav.append(sub);
    renderSessionItems();
  }

  ensureBrandActions();
  ensureSidebarToggle();
  ensureSidebarResizer();
  syncSidebarScope();
  renderSidebarFooter();
  paintUpdateBadge();
  lastRenderedNavRealm = state.sessionsTab;
  nav.scrollTop = navScrollByRealm[state.sessionsTab] ?? 0;

  if (focusedSearch) {
    const input = nav.querySelector<HTMLInputElement>('.sidebar-search-input');
    if (input) {
      input.focus();
      if (searchSelStart != null && searchSelEnd != null) input.setSelectionRange(searchSelStart, searchSelEnd);
    }
  }
}

function buildSessionsSearch(): HTMLElement {
  const wrap = el('div', 'sidebar-search-wrap');
  wrap.append(icon('search'));
  const input = el('input', 'sidebar-search-input') as HTMLInputElement;
  input.type = 'text';
  input.placeholder = 'Filter conversations…';
  input.value = sidebarSearchQuery;
  input.oninput = () => {
    sidebarSearchQuery = input.value;
    if (state.sessionsTab === 'server') renderSidebar();
    else renderSessionItems();
  };
  input.onkeydown = (event) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      sidebarSearchQuery = '';
      sidebarFilterOpen = false;
      renderSidebar();
    }
  };
  wrap.append(input);
  return wrap;
}

function ensureSidebarResizer(): void {
  const sidebar = document.getElementById('sidebar');
  if (!sidebar || sidebar.querySelector('.sidebar-resizer')) return;
  const handle = el('div', 'sidebar-resizer');
  handle.title = 'Drag to resize sidebar';
  handle.addEventListener('mousedown', (event) => {
    event.preventDefault();
    handle.classList.add('dragging');
    const appEl = document.getElementById('app');
    appEl?.classList.add('resizing');
    const onMove = (moveEvent: MouseEvent) => {
      const width = Math.max(228, Math.min(360, Math.round(moveEvent.clientX)));
      document.documentElement.style.setProperty('--sidebar-width', `${width}px`);
      scheduleBrowserBounds();
    };
    const onUp = () => {
      handle.classList.remove('dragging');
      appEl?.classList.remove('resizing');
      const currentWidth = document.documentElement.style.getPropertyValue('--sidebar-width').trim();
      if (currentWidth) localStorage.setItem('coreai.sidebarWidth', currentWidth);
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
      recomputeSidebarLayout();
      scheduleBrowserBounds();
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  });
  sidebar.append(handle);
}

let connectionPopover: HTMLElement | null = null;
let disposeConnectionPopover: (() => void) | null = null;

function closeConnectionPopover(): void {
  connectionPopover?.remove();
  connectionPopover = null;
  disposeConnectionPopover?.();
  disposeConnectionPopover = null;
}

function openSettingsView(tab?: SettingsTabKey): void {
  closeLibraryMenu();
  closeProfileMenu();
  closeConnectionPopover();
  dismissPluginPage();
  if (state.nav !== 'settings') lastNonSettingsNav = state.nav;
  if (tab) activeSettingsTab = tab;
  state.nav = 'settings';
  renderSidebar();
  void renderContent();
}

function openProviderSettings(): void {
  openSettingsView('models');
}

function reloadToastSuffix(reloadState: ProviderReloadState | undefined): string {
  if (reloadState === 'reloaded') return ' — engine reloaded';
  if (reloadState === 'pending') return ' — reload pending until current turn ends';
  return '';
}

/** What a new chat in this window starts with. */
function newChatConnection(): EffectiveDefaultConnection {
  const cached = state.providers?.newChat ?? state.providers?.effectiveDefaultConnection;
  if (cached) {
    // Only an engine knows which model the server starts with and what it calls it.
    const listed = cached.kind === 'server' ? state.connections.find((connection) => connection.kind === 'server')?.defaultModel : null;
    return listed ? { ...cached, defaultModel: listed } : cached;
  }
  const profiles = state.providers?.profiles ?? [];
  const signedIn = Boolean(state.providers?.signedIn ?? state.auth?.loggedIn);
  if (profiles.length > 0) {
    const first = profiles[0];
    return {
      connectionId: first.id,
      kind: 'direct',
      label: first.label || first.id,
      endpointHost: first.endpointHost ?? hostOf(first.baseUrl),
      defaultModel: first.defaultModel ?? first.models[0] ?? null,
      reason: 'first_direct',
    };
  }
  if (signedIn) {
    return {
      connectionId: 'server',
      kind: 'server',
      label: 'core-ai server',
      endpointHost: state.providers?.activeServerHost ?? hostOf(state.auth?.serverUrl),
      defaultModel: state.providers?.serverModel ?? null,
      reason: 'signed_in_server',
    };
  }
  return { connectionId: null, kind: null, label: null, endpointHost: null, defaultModel: null, reason: 'none' };
}

/** Connection options derived from the provider store alone (no engine round-trip). */
function providerStoreConnections(providers: ProviderListResult | null = state.providers): ConnectionOption[] {
  if (!providers) return [];
  return connectionsFromProviderStore({
    profiles: (providers.profiles ?? []).map((profile) => ({
      id: profile.id,
      label: profile.label || profile.id,
      endpointHost: profile.endpointHost ?? hostOf(profile.baseUrl),
      models: profile.models,
      defaultModel: profile.defaultModel ?? null,
      reasoningLevels: profile.reasoningLevels,
      modelReasoningLevels: profile.modelReasoningLevels,
    })),
    signedIn: providers.signedIn,
    serverHost: providers.activeServerHost || hostOf(state.auth?.serverUrl) || null,
    serverModel: providers.serverModel,
  });
}

/** An engine goes on listing a connection that was removed until it has reloaded. */
function stillConnected(connections: ConnectionOption[]): ConnectionOption[] {
  const { providers } = state;
  if (!providers) return connections;
  return connections.filter((connection) => (connection.kind === 'server'
    ? providers.signedIn !== false
    : providers.profiles.some((profile) => profile.id.toLowerCase() === connection.connectionId.toLowerCase())));
}

function applyProviderStoreConnections(): void {
  const effective = newChatConnection();
  state.connections = mergeConnectionsWithProviderStore(stillConnected(state.connections), providerStoreConnections(), effective.connectionId);
  state.models = state.connections.flatMap((connection) => connection.models);
  if (state.workspace) {
    state.defaultConnectionId = normalizeConnectionId(effective.connectionId) ?? state.defaultConnectionId;
  }
}

function hasNoProvidersConfigured(): boolean {
  const effective = newChatConnection();
  if (effective.connectionId) return false;
  if (state.connections.length > 0 || state.models.length > 0) return false;
  if (state.auth?.loggedIn) return false;
  return (state.providers?.profiles?.length ?? 0) === 0;
}

function connectionProtocol(connectionId: string | null | undefined): string | null {
  const target = normalizeConnectionId(connectionId)?.toLowerCase();
  return state.providers?.profiles.find((profile) => profile.id.toLowerCase() === target)?.protocol ?? null;
}

function usesChatGptPlan(connectionId: string | null | undefined): boolean {
  return connectionProtocol(connectionId) === CHATGPT_PLAN_PROTOCOL;
}

function usesAntigravity(connectionId: string | null | undefined): boolean {
  return connectionProtocol(connectionId) === ANTIGRAVITY_PROTOCOL;
}

function agentConnections(): Set<string> {
  return new Set((state.providers?.profiles ?? []).filter((profile) => profile.protocol === ANTIGRAVITY_PROTOCOL).map((profile) => profile.id.toLowerCase()));
}

function connectionDisplayName(connectionId: string | null | undefined): string {
  const normalized = normalizeConnectionId(connectionId);
  if (!normalized) return 'unknown';
  if (normalized === 'server') {
    const serverHost = state.providers?.activeServerHost || hostOf(state.auth?.serverUrl);
    return serverHost ? `Server (${serverHost})` : 'Server';
  }
  const fromList = state.connections.find((item) => item.connectionId.toLowerCase() === normalized.toLowerCase());
  if (fromList && (usesChatGptPlan(normalized) || usesAntigravity(normalized))) return fromList.label;
  if (fromList) return `Direct · ${fromList.label}`;
  const fromStore = state.providers?.profiles.find((item) => item.id.toLowerCase() === normalized.toLowerCase());
  if (fromStore) return `Direct · ${fromStore.label}`;
  return `Direct · ${normalized}`;
}

async function refreshProviderState(previousDefault: EffectiveDefaultConnection | null = null): Promise<void> {
  const host = state.providers?.activeServerHost ?? null;
  try {
    state.providers = await window.coreai.providers.list();
  } catch {
    // Keep last known snapshot when IPC is unavailable.
  }
  // Another server has other models.
  if ((state.providers?.activeServerHost ?? null) !== host) state.connections = state.connections.filter((connection) => connection.kind !== 'server');
  if (!state.workspace) {
    const effective = newChatConnection();
    state.defaultConnectionId = effective.connectionId;
  }
  applyProviderStoreConnections();
  followDefaultConnectionChange(previousDefault, newChatConnection());
  renderSidebarFooter();
  renderComposerControls();
  updateChatHeader();
}

/**
 * A global default change redirects only windows without a session. A blank window that had
 * pinned a model on the previous connection follows the new default instead of keeping a
 * now-stale pending binding, and one whose picked connection is gone falls back to the default.
 */
function followDefaultConnectionChange(previous: EffectiveDefaultConnection | null, next: EffectiveDefaultConnection): boolean {
  const pending = state.sessionId ? null : state.pendingBinding;
  const gone = pending !== null && !state.connections.some((connection) => connection.connectionId.toLowerCase() === pending.connectionId.toLowerCase());
  if (!gone && !shouldClearPendingBindingOnDefaultChange({
    sessionId: state.sessionId,
    pendingConnectionId: pending?.connectionId ?? null,
    pendingModel: pending?.model ?? null,
    previousDefault: previous?.connectionId ?? next.connectionId,
    previousModel: previous ? previous.defaultModel : next.defaultModel,
    nextDefault: next.connectionId,
    nextModel: next.defaultModel,
  })) return false;
  state.pendingBinding = null;
  state.currentConnectionId = null;
  state.currentModel = null;
  state.currentProvider = null;
  return true;
}

/** Without a model, the one the connection starts with by itself. */
async function chooseNewChatModel(connectionId: string, model: string | null = null): Promise<void> {
  const result = await window.coreai.providers.setNewChat(connectionId, model);
  if (result.ok) toast(`New chats start with ${result.newChat?.defaultModel ?? result.newChat?.label ?? 'it'}`);
  else toast(`Could not change it: ${result.error ?? 'unknown error'}`, 'error');
}

function openConnectionPopover(anchor: HTMLElement): void {
  closeConnectionPopover();
  closeProfileMenu();
  const providers = state.providers;
  const effective = newChatConnection();
  const menu = el('div', 'profile-menu connection-popover');
  menu.append(el('div', 'profile-menu-title', 'New chats start with'));
  menu.append(el('div', 'profile-menu-sub', 'For Local chats. Cloud agents use the server’s models.'));
  menu.append(el('div', 'profile-menu-sep'));

  const signedIn = Boolean(providers?.signedIn ?? state.auth?.loggedIn);
  const serverHost = providers?.activeServerHost || hostOf(state.auth?.serverUrl);
  const serverActive = effective.connectionId === 'server';
  if (signedIn) {
    const item = el('button', `profile-menu-item conn-choice${serverActive ? ' active' : ''}`) as HTMLButtonElement;
    item.type = 'button';
    item.append(el('span', 'conn-choice-mark', serverActive ? '●' : '○'));
    const body = el('span', 'conn-choice-body');
    body.append(el('span', 'conn-choice-name', 'core-ai server'));
    body.append(el('span', 'conn-choice-meta', [providers?.serverModel, serverHost || 'Gateway'].filter(Boolean).join(' · ')));
    item.append(body);
    item.onclick = async () => {
      closeConnectionPopover();
      await chooseNewChatModel('server');
    };
    menu.append(item);
  } else {
    const row = el('div', 'conn-choice-disabled');
    const body = el('span', 'conn-choice-body');
    body.append(el('span', 'conn-choice-name', 'core-ai server'));
    body.append(el('span', 'conn-choice-meta', 'Not signed in'));
    const signIn = el('button', 'btn small', 'Sign in') as HTMLButtonElement;
    signIn.type = 'button';
    signIn.onclick = () => {
      closeConnectionPopover();
      openLoginDialog();
    };
    row.append(body, signIn);
    menu.append(row);
  }

  for (const profile of providers?.profiles ?? []) {
    const active = effective.connectionId?.toLowerCase() === profile.id.toLowerCase();
    const item = el('button', `profile-menu-item conn-choice${active ? ' active' : ''}`) as HTMLButtonElement;
    item.type = 'button';
    item.append(el('span', 'conn-choice-mark', active ? '●' : '○'));
    const body = el('span', 'conn-choice-body');
    body.append(el('span', 'conn-choice-name', profile.label));
    const host = profile.endpointHost || hostOf(profile.baseUrl);
    const count = `${profile.models.length} model${profile.models.length === 1 ? '' : 's'}`;
    body.append(el('span', 'conn-choice-meta', `${profile.defaultModel ?? profile.models[0] ?? host} · ${count}`));
    item.append(body);
    item.title = profile.baseUrl;
    item.onclick = async () => {
      closeConnectionPopover();
      await chooseNewChatModel(profile.id);
    };
    menu.append(item);
  }

  menu.append(el('div', 'profile-menu-sep'));
  const manage = el('button', 'profile-menu-item', 'Choose a model, manage connections…') as HTMLButtonElement;
  manage.type = 'button';
  manage.onclick = () => openProviderSettings();
  menu.append(manage);

  document.body.append(menu);
  const rect = anchor.getBoundingClientRect();
  menu.style.left = `${Math.max(8, rect.left)}px`;
  menu.style.bottom = `${Math.max(8, window.innerHeight - rect.top + 6)}px`;
  connectionPopover = menu;

  const onDown = (event: MouseEvent) => {
    if (!menu.contains(event.target as Node) && !anchor.contains(event.target as Node)) closeConnectionPopover();
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') closeConnectionPopover();
  };
  document.addEventListener('mousedown', onDown);
  document.addEventListener('keydown', onKey);
  disposeConnectionPopover = () => {
    document.removeEventListener('mousedown', onDown);
    document.removeEventListener('keydown', onKey);
  };
}

function renderSidebarFooter(): void {
  const footer = document.getElementById('sidebar-footer') as HTMLElement;
  const existingPill = footer.querySelector(':scope > .sidebar-update-pill');
  for (const child of Array.from(footer.children)) {
    if (child !== existingPill) child.remove();
  }

  updateUi?.mountPill(footer);

  if (isChristmasEnabled()) {
    const compactXmas = Boolean(updateUi?.hasPendingUpdate());
    const pill = el('div', `christmas-sidebar-pill${compactXmas ? ' compact' : ''}`);
    const celebrate = el('button', 'christmas-sidebar-trigger') as HTMLButtonElement;
    celebrate.type = 'button';
    celebrate.title = 'Click for holiday snow & sparkles';
    celebrate.setAttribute('aria-label', 'Celebrate Christmas');
    const iconBadge = el('span', 'christmas-sidebar-icon');
    iconBadge.append(icon('tree'));
    const textCol = el('span', 'christmas-sidebar-text');
    textCol.append(
      el('span', 'christmas-sidebar-title', 'Merry Christmas'),
      el('span', 'christmas-sidebar-sub', 'Click for snow'),
    );
    celebrate.append(iconBadge, textCol);
    celebrate.onclick = () => triggerChristmasBurst();

    const offBtn = el('button', 'christmas-sidebar-off', 'Off') as HTMLButtonElement;
    offBtn.type = 'button';
    offBtn.title = 'Turn off Christmas theme';
    offBtn.setAttribute('aria-label', 'Turn off Christmas theme');
    offBtn.onclick = () => {
      void setChristmasTheme(false, (patch) => window.coreai.setSettings(patch));
      renderSidebarFooter();
      if (state.nav === 'settings') void renderContent();
    };
    pill.append(celebrate, offBtn);
    footer.append(pill);
  }

  for (const action of slotActions(state.plugins, 'sidebar.footer.action')) {
    const button = el('button', 'footer-plugin-action') as HTMLButtonElement;
    button.type = 'button';
    button.title = `${action.title} — ${action.pluginId}`;
    button.append(icon('artifacts'), el('span', 'nav-text', action.title));
    button.onclick = () => runPluginSlot(action);
    footer.append(button);
  }

  const inCloud = state.sessionsTab === 'server';
  const inLibrary = LIBRARY_KEYS.includes(state.nav) || Boolean(state.pluginPage);
  const activeLibLabel = state.pluginPage
    ? state.pluginPage.title
    : (inLibrary ? (NAV.find((n) => n.key === state.nav)?.label ?? 'Library') : null);
  const libRow = el('button', `nav-item library-trigger${inLibrary ? ' active' : ''}`) as HTMLButtonElement;
  libRow.type = 'button';
  libRow.dataset.role = 'library';
  libRow.title = 'Skills, Memory, Hub, Plugins, Scheduled tasks & Usage (Local)';
  libRow.append(
    icon('library'),
    el('span', 'nav-text', activeLibLabel ? `Library · ${activeLibLabel}` : 'Library'),
  );
  if (inCloud) {
    libRow.append(el('span', 'library-scope-pill', 'Local'));
  }
  libRow.append(icon('chevron-right'));
  libRow.onclick = (event) => {
    event.stopPropagation();
    openLibraryMenu(libRow);
  };
  footer.append(libRow);

  const effective = newChatConnection();
  const pendingReload = (state.providers?.pendingReloadWorkspaces?.length ?? 0) > 0;
  if (!inCloud && !effective.connectionId) {
    const warnRow = el('button', 'connection-row warn') as HTMLButtonElement;
    warnRow.type = 'button';
    warnRow.append(el('span', 'conn-dot warn'));
    const connBox = el('span', 'connection-box');
    connBox.append(el('span', 'connection-name', 'Add model provider'));
    connBox.append(el('span', 'connection-sub', 'API key or sign in'));
    warnRow.append(connBox);
    warnRow.title = 'No chat provider configured — click to add a direct provider or sign in';
    warnRow.onclick = () => openProviderSettings();
    footer.append(warnRow);
  }

  const auth = state.auth;
  const loggedIn = Boolean(auth?.loggedIn);
  const directDefault = effective.kind === 'direct';
  const display = loggedIn ? (auth?.name ?? auth?.userId ?? '?') : (!inCloud && directDefault ? (effective.label ?? 'D') : '?');

  const accountBar = el('div', 'footer-account-bar');
  const row = el('button', 'profile-row') as HTMLButtonElement;
  row.type = 'button';
  row.append(el('span', loggedIn ? 'avatar' : 'avatar off', display.trim().charAt(0).toUpperCase() || '?'));
  const box = el('span', 'profile-box');
  const nameText = loggedIn
    ? (auth?.name ?? auth?.userId ?? 'Account')
    : (!inCloud && directDefault ? (effective.label ?? 'Direct') : 'Sign in');
  box.append(el('span', 'profile-name', nameText));

  const subEl = el('span', 'profile-server');
  let rowTitle = 'Sign in to core-ai-server';
  if (inCloud) {
    if (loggedIn) {
      const host = hostOf(auth?.serverUrl) || 'core-ai';
      subEl.append(el('span', 'inline-conn-dot server'), document.createTextNode(`Signed in · ${host}`));
      rowTitle = `${nameText} · Signed in to ${host}`;
    } else {
      subEl.append(document.createTextNode('Connect a core-ai server'));
      rowTitle = 'Sign in to use Cloud agents';
    }
  } else {
    const connLabel = !effective.connectionId
      ? 'Not connected'
      : directDefault
        ? `Models · ${effective.label || effective.endpointHost || 'Direct'}`
        : `Models · ${effective.endpointHost || hostOf(auth?.serverUrl) || 'core-ai'}`;
    if (effective.connectionId) {
      subEl.append(el('span', `inline-conn-dot ${directDefault ? 'direct' : 'server'}`));
    }
    subEl.append(document.createTextNode(pendingReload ? `${connLabel} · reload` : connLabel));
    rowTitle = loggedIn
      ? `${nameText} · ${connLabel}`
      : (effective.connectionId ? `${connLabel} — click to switch Local model connection or sign in` : 'Sign in to core-ai-server');
  }
  box.append(subEl);
  row.append(box);
  row.title = rowTitle;
  row.onclick = (event) => {
    event.stopPropagation();
    closeLibraryMenu();
    closeConnectionPopover();
    if (inCloud) {
      if (state.auth?.loggedIn) openProfileMenu(row);
      else openLoginDialog();
    } else if (state.auth?.loggedIn) {
      openProfileMenu(row);
    } else if (effective.connectionId) {
      openConnectionPopover(row);
    } else {
      openLoginDialog();
    }
  };

  const settingsBtn = el('button', `footer-settings-btn${state.nav === 'settings' ? ' active' : ''}`) as HTMLButtonElement;
  settingsBtn.type = 'button';
  settingsBtn.title = `Settings (${shortcutHint(',')})`;
  settingsBtn.setAttribute('aria-label', 'Settings');
  settingsBtn.dataset.nav = 'settings';
  settingsBtn.append(icon('settings'));
  settingsNavEl = settingsBtn;
  settingsBtn.onclick = () => openSettingsView();

  accountBar.append(row, settingsBtn);
  footer.append(accountBar);
}

function hostOf(url: string | null | undefined): string {
  if (!url) return '';
  try {
    return new URL(url).host;
  } catch {
    return url;
  }
}

/** Loopback hosts default the self-signed checkbox on: a local server cannot hold a public certificate. */
function isLoopbackUrl(value: string): boolean {
  try {
    const host = new URL(value.trim()).hostname.toLowerCase();
    return host === 'localhost' || host === '127.0.0.1' || host === '::1' || host === '[::1]';
  } catch {
    return false;
  }
}

// ---------- profile & server auth ----------

async function refreshAuth(): Promise<void> {
  let next: AuthStatus | null = null;
  try {
    next = await window.coreai.authStatus();
  } catch {
    next = null;
  }
  if (JSON.stringify(next) !== JSON.stringify(state.auth)) {
    applyAuth(next);
  }
}

function applyAuth(next: AuthStatus | null): void {
  state.auth = next;
  hubSnapshot = null;
  resetRemoteChatCache();
  renderSidebar();
  if (state.nav === 'hub' || (state.nav === 'sessions' && state.sessionsTab === 'server')) {
    void renderContent();
  }
}

function cleanIpcError(error: unknown): string {
  const message = error instanceof Error ? error.message : String((error as any)?.message ?? error);
  return message.replace(/^Error invoking remote method '[^']*':\s*(Error:\s*)?/, '');
}

function formatWhen(iso: string): string {
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? iso : date.toLocaleString();
}

let profileMenu: HTMLElement | null = null;
let disposeProfileMenu: (() => void) | null = null;
let profileMenuToken = 0;

function closeProfileMenu(): void {
  profileMenuToken += 1;
  profileMenu?.remove();
  profileMenu = null;
  disposeProfileMenu?.();
  disposeProfileMenu = null;
}

interface SchemeItem {
  value: string;
  dot: HTMLElement;
  item: HTMLElement;
}

const COLOR_SCHEMES: Array<[string, string]> = [
  ['system', 'System'],
  ['light', 'Light'],
  ['dark', 'Dark'],
];

function normalizeColorScheme(value: unknown): string {
  return value === 'light' || value === 'dark' ? value : 'system';
}

function applyFrostedGlassStyles(): void {
  document.documentElement.classList.toggle('glass-off', !state.frostedGlass);
}

function applyChatBackgroundStyles(): void {
  const root = document.documentElement;
  root.style.setProperty('--chat-bg-image', chatBackgroundImageValue(state.chatBackgroundImage));
  root.style.setProperty('--chat-bg-opacity', String(state.chatBackgroundOpacity / 100));
  root.style.setProperty('--chat-msg-opacity', String(state.chatMessageOpacity / 100));
  root.classList.toggle('chat-bg-on', chatBackgroundUrl(state.chatBackgroundImage) !== null);
  applyFrostedGlassStyles();
}

function syncChatBackgroundFromSettings(settings: any): void {
  state.chatBackgroundImage = typeof settings?.chatBackgroundImage === 'string' ? settings.chatBackgroundImage : null;
  state.chatBackgroundName = typeof settings?.chatBackgroundName === 'string' ? settings.chatBackgroundName : null;
  state.chatBackgroundOpacity = normalizeChatBackgroundOpacity(settings?.chatBackgroundOpacity);
  state.chatMessageOpacity = normalizeChatMessageOpacity(settings?.chatMessageOpacity);
  if (typeof settings?.frostedGlass === 'boolean') state.frostedGlass = settings.frostedGlass;
  else if (settings && !('frostedGlass' in settings)) state.frostedGlass = true;
  applyChatBackgroundStyles();
}

async function pickChatBackground(): Promise<boolean> {
  const result = await window.coreai.chatBackgroundPick().catch((error: unknown): ChatBackgroundPickResult => ({
    ok: false,
    error: error instanceof Error ? error.message : String(error),
  }));
  if (!result?.ok) {
    toast(`Chat background: ${result?.error ?? 'could not choose image'}`, 'error');
    return false;
  }
  if (result.canceled) return false;
  syncChatBackgroundFromSettings(result.settings);
  toast('Chat background updated');
  return true;
}

async function clearChatBackground(): Promise<boolean> {
  const result = await window.coreai.chatBackgroundClear().catch((error: unknown): ChatBackgroundClearResult => ({
    ok: false,
    error: error instanceof Error ? error.message : String(error),
  }));
  if (!result?.ok) {
    toast(`Chat background: ${result?.error ?? 'could not remove image'}`, 'error');
    return false;
  }
  syncChatBackgroundFromSettings(result.settings);
  toast('Chat background removed');
  return true;
}

/** The main process pins the palette via nativeTheme; the renderer only records and reflects it. */
async function pickColorScheme(value: string, items: SchemeItem[]): Promise<void> {
  if (value === state.colorScheme) return;
  try {
    await window.coreai.setSettings({ colorScheme: value });
  } catch (error) {
    toast(`Appearance switch failed: ${cleanIpcError(error)}`);
    return;
  }
  state.colorScheme = value;
  for (const entry of items) {
    const active = entry.value === value;
    entry.dot.textContent = active ? '●' : '○';
    entry.item.classList.toggle('active', active);
  }
}

async function openProfileMenu(anchor: HTMLElement): Promise<void> {
  if (profileMenu) {
    closeProfileMenu();
    return;
  }
  closeProfileMenu();
  const token = ++profileMenuToken;
  const auth = state.auth;
  const menu = el('div', 'profile-menu');
  menu.append(el('div', 'profile-menu-title', auth?.name ?? auth?.userId ?? '(authenticated)'));
  if (auth?.name && auth?.userId) menu.append(el('div', 'profile-menu-sub', auth.userId));
  if (auth?.serverUrl) {
    menu.append(el('div', 'profile-menu-sub', auth.insecure ? `${auth.serverUrl} · self-signed (TLS verification off)` : auth.serverUrl));
  }
  if (auth?.loginAt) menu.append(el('div', 'profile-menu-sub', `Signed in ${formatWhen(auth.loginAt)}`));
  menu.append(el('div', 'profile-menu-sep'));

  const envSlot = el('div', 'profile-env-slot');
  menu.append(envSlot);

  menu.append(el('div', 'profile-menu-sub', 'Studio Themes'));
  const swatchRow = el('div', 'profile-theme-swatches');
  const activeThemeId = getActiveTheme().id;
  for (const spec of STUDIO_THEMES) {
    const btn = el('button', `profile-swatch${spec.id === activeThemeId ? ' active' : ''}`) as HTMLButtonElement;
    btn.type = 'button';
    btn.title = `${spec.name} (${spec.mode})`;
    btn.style.background = `linear-gradient(135deg, ${spec.windowBg} 52%, ${spec.accent} 52%)`;
    btn.onclick = async () => {
      try {
        await selectStudioTheme(spec.id, (patch) => window.coreai.setSettings(patch));
        state.colorScheme = spec.mode;
        closeProfileMenu();
        if (state.nav === 'settings') void renderContent();
        toast(`Theme: ${spec.name}`);
      } catch (error) {
        toast(`Theme switch failed: ${cleanIpcError(error)}`, 'error');
      }
    };
    swatchRow.append(btn);
  }
  menu.append(swatchRow);
  const switchConn = el('button', 'profile-menu-item', '⇄ What new chats start with…');
  switchConn.onclick = (event) => {
    event.stopPropagation();
    closeProfileMenu();
    openConnectionPopover(anchor);
  };
  menu.append(switchConn);
  const moreThemes = el('button', 'profile-menu-item', 'Appearance & themes…');
  moreThemes.onclick = () => openSettingsView('appearance');
  menu.append(moreThemes);
  const usage = el('button', 'profile-menu-item', 'Usage');
  usage.onclick = () => {
    closeProfileMenu();
    dismissPluginPage();
    state.nav = 'usage';
    renderSidebar();
    void renderContent();
  };
  menu.append(usage);
  menu.append(el('div', 'profile-menu-sep'));

  const relogin = el('button', 'profile-menu-item', '⇄ Sign in again');
  relogin.onclick = () => {
    closeProfileMenu();
    openLoginDialog();
  };
  const logout = el('button', 'profile-menu-item danger', '⏻ Sign out');
  logout.onclick = async () => {
    closeProfileMenu();
    try {
      const result = await window.coreai.authLogout() as AuthStatus & { canceled?: boolean };
      if (result?.canceled) return;
      applyAuth(result);
      toast('Signed out');
    } catch (error) {
      toast(`Sign-out failed: ${cleanIpcError(error)}`);
    }
  };
  menu.append(relogin, logout);

  document.body.append(menu);
  const rect = anchor.getBoundingClientRect();
  menu.style.left = `${Math.max(8, rect.left)}px`;
  menu.style.bottom = `${Math.max(8, window.innerHeight - rect.top + 6)}px`;
  profileMenu = menu;

  const onDown = (event: MouseEvent) => {
    if (!menu.contains(event.target as Node) && !anchor.contains(event.target as Node)) closeProfileMenu();
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') closeProfileMenu();
  };
  document.addEventListener('mousedown', onDown);
  document.addEventListener('keydown', onKey);
  disposeProfileMenu = () => {
    document.removeEventListener('mousedown', onDown);
    document.removeEventListener('keydown', onKey);
  };

  void window.coreai.authServers().catch(() => [] as AuthServerEntry[]).then((servers) => {
    if (token !== profileMenuToken || !envSlot.isConnected || servers.length <= 1) return;
    envSlot.append(el('div', 'profile-menu-sub', 'Environments'));
    for (const entry of servers) {
      const item = el('button', `profile-menu-item env${entry.active ? ' active' : ''}`);
      item.append(el('span', undefined, entry.active ? '●' : '○'));
      item.append(el('span', undefined, entry.name && entry.name !== auth?.name ? `${hostOf(entry.serverUrl)} · ${entry.name}` : hostOf(entry.serverUrl)));
      item.title = entry.serverUrl;
      if (!entry.active) {
        item.onclick = () => void switchEnvironment(entry.serverUrl);
      }
      envSlot.append(item);
    }
    const add = el('button', 'profile-menu-item', '＋ Add environment…');
    add.onclick = () => {
      closeProfileMenu();
      openLoginDialog();
    };
    envSlot.append(add, el('div', 'profile-menu-sep'));
  });
}

/** Environments share the local workspace/sessions; hub, models, proxy and identity follow the active one. */
async function switchEnvironment(serverUrl: string): Promise<void> {
  closeProfileMenu();
  try {
    const next = await window.coreai.authSwitch(serverUrl);
    applyAuth(next);
    toast(`Switched to ${hostOf(serverUrl)}`);
    const sessionId = state.sessionId;
    if (sessionId && state.workspace) {
      const resumed = await call('session/resume', { sessionId });
      const view = findSessionView(sessionId);
      if (resumed && view) applyResumeStatus(view, resumed);
    }
    void refreshModelState();
  } catch (error) {
    toast(`Switch failed: ${cleanIpcError(error)}`);
  }
}

function openLoginDialog(onSuccess?: () => void): void {
  closeProfileMenu();
  const overlay = el('div', 'overlay');
  const dialog = el('div', 'login-dialog');
  dialog.append(el('div', 'login-title', 'Sign in to core-ai-server'));
  dialog.append(el('div', 'login-hint', 'Use your identity for hub tools, remote agents and trace uploads. The CLI shares this sign-in.'));

  dialog.append(el('div', 'login-label', 'Server URL'));
  const serverInput = el('input', 'login-input') as HTMLInputElement;
  serverInput.value = state.auth?.serverUrl ?? 'https://core-ai-server.connexup-uat.net';
  dialog.append(serverInput);

  // Local servers serve core-ng's self-signed certificate; the checkbox is the explicit
  // opt-in the engine reads from auth.json. Pre-ticked for loopback hosts, never hidden.
  const insecureRow = el('label', 'login-insecure');
  const insecureCheck = el('input') as HTMLInputElement;
  insecureCheck.type = 'checkbox';
  insecureRow.append(insecureCheck, el('span', undefined, ' Self-signed certificate — skip TLS verification'));
  dialog.append(insecureRow);
  let insecureTouched = false;
  insecureCheck.onchange = () => { insecureTouched = true; };
  const syncInsecureDefault = (): void => {
    if (!insecureTouched) insecureCheck.checked = isLoopbackUrl(serverInput.value);
  };
  serverInput.addEventListener('input', syncInsecureDefault);
  syncInsecureDefault();

  const status = el('div', 'login-status');
  const setStatus = (text: string, isError = false) => {
    status.textContent = text;
    status.className = isError ? 'login-status error' : 'login-status';
  };

  const browserButton = el('button', 'btn primary', 'Continue in browser');
  const keyLink = el('button', 'linkish', 'or paste an API key');
  const keyRow = el('div', 'login-key-row');
  const keyInput = el('input', 'login-input') as HTMLInputElement;
  keyInput.type = 'password';
  keyInput.placeholder = 'API Key';
  const keyButton = el('button', 'btn', 'Sign in with key');
  keyRow.append(keyInput, keyButton);
  keyRow.style.display = 'none';
  keyLink.onclick = () => {
    const show = keyRow.style.display === 'none';
    keyRow.style.display = show ? 'flex' : 'none';
    if (show) keyInput.focus();
  };

  const actions = el('div', 'login-actions');
  const closeButton = el('button', 'btn', 'Close');
  actions.append(closeButton);
  dialog.append(browserButton, keyLink, keyRow, status, actions);

  overlay.append(dialog);
  document.body.append(overlay);

  const close = () => {
    overlay.remove();
    document.removeEventListener('keydown', onKey);
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') close();
  };
  document.addEventListener('keydown', onKey);
  overlay.addEventListener('mousedown', (event) => {
    if (event.target === overlay) close();
  });
  closeButton.onclick = close;

  const runLogin = async (kind: 'browser' | 'key') => {
    const serverUrl = serverInput.value.trim().replace(/\/+$/, '');
    if (!/^https?:\/\//.test(serverUrl)) {
      setStatus('Server URL must start with http:// or https://', true);
      return;
    }
    browserButton.disabled = true;
    keyButton.disabled = true;
    setStatus(kind === 'browser' ? 'Browser opened — finish signing in there (times out in 120s)…' : 'Validating the API key…');
    try {
      const insecure = insecureCheck.checked;
      const next = kind === 'browser'
        ? await window.coreai.authLogin(serverUrl, insecure)
        : await window.coreai.authLoginWithKey(serverUrl, keyInput.value.trim(), insecure);
      applyAuth(next);
      toast(`Signed in as ${next?.name ?? next?.userId ?? serverUrl}`);
      close();
      onSuccess?.();
    } catch (error) {
      browserButton.disabled = false;
      keyButton.disabled = false;
      setStatus(`Sign-in failed: ${cleanIpcError(error)}`, true);
    }
  };
  browserButton.onclick = () => void runLogin('browser');
  keyButton.onclick = () => void runLogin('key');
  serverInput.onkeydown = (event) => {
    if (event.key === 'Enter') void runLogin('browser');
  };
  serverInput.focus();
}

function buildSessionsTabs(compact = false): HTMLElement {
  const tabs = el('div', `sessions-tabs segmented${compact ? ' compact' : ''}`);
  tabs.setAttribute('role', 'group');
  tabs.setAttribute('aria-label', 'Execution environment');
  const entries: Array<[SessionsTab, string, 'laptop' | 'cloud', string]> = [
    ['local', 'Local', 'laptop', `Local chats on this computer (${shortcutHint('1')})`],
    ['server', 'Cloud', 'cloud', `Cloud agents on core-ai server (${shortcutHint('2')})`],
  ];
  for (const [tab, label, iconName, tip] of entries) {
    const active = state.sessionsTab === tab;
    const button = el('button', `sessions-tab${active ? ' active' : ''}`) as HTMLButtonElement;
    button.type = 'button';
    button.dataset.realm = tab;
    button.title = tip;
    button.setAttribute('aria-label', label);
    button.setAttribute('aria-pressed', active ? 'true' : 'false');
    if (compact) button.append(icon(iconName));
    else button.textContent = label;
    button.onclick = () => selectSessionsTab(tab);
    tabs.append(button);
  }
  return tabs;
}

function selectSessionsTab(tab: SessionsTab): void {
  if (state.nav === 'sessions' && state.sessionsTab === tab) return;
  dismissPluginPage();
  state.nav = 'sessions';
  state.sessionsTab = tab;
  localStorage.setItem(SESSIONS_TAB_KEY, tab);
  renderSidebar();
  void renderContent();
}

/**
 * Re-reads the workspace from the engine instead of the rows this window has cached, so a session
 * created outside it (another CLI process, the IM bridge, a scheduled task) appears.
 */
async function reloadSessionList(button: HTMLButtonElement): Promise<void> {
  if (button.classList.contains('busy')) return;
  button.classList.add('busy');
  try {
    await refreshSessionList();
    await loadSummaries();
  } finally {
    button.classList.remove('busy');
  }
}

/** The app may have been running since yesterday, when the default project was another folder. */
async function refreshDefaultProject(): Promise<void> {
  const info = await window.coreai.info().catch(() => null);
  if (!info || !state.info) return;
  state.info.defaultWorkspacePath = info.defaultWorkspacePath;
  state.defaultExists = info.defaultExists === true;
}

async function loadSummaries(): Promise<void> {
  await refreshDefaultProject();
  try {
    state.summaries = (await window.coreai.workspaceSummaries()) ?? [];
  } catch {
    state.summaries = [];
  }
  renderSessionItems();
}

function summaryCount(workspace: string): number {
  return state.summaries.find((summary) => summary.path === workspace)?.count ?? 0;
}

/** Model registry + current connection / model / thinking level, straight from the engine. */
async function savedThinking(connectionId: string | null, model: string | null, sessionId: string | null): Promise<string> {
  const normalized = normalizeConnectionId(connectionId);
  const thinking = state.workspace ? await call('thinking/get', {
    sessionId: sessionId ?? undefined,
    connectionId: normalized ?? undefined,
    provider: legacyProviderForConnection(normalized),
    model: model ?? undefined,
  }) : null;
  return thinking?.level ? String(thinking.level) : state.thinkingLevel;
}

/** A level that was picked before the first message, when no engine ran that could save it. */
async function applyPendingThinking(): Promise<void> {
  const pending = state.pendingThinking;
  state.pendingThinking = null;
  if (pending) await call('thinking/set', { ...pending, provider: legacyProviderForConnection(pending.connectionId) });
}

/** Guards overlapping refreshes: a slower `model/list` must not overwrite a newer answer. */
let modelStateToken = 0;

async function refreshModelState(): Promise<void> {
  const token = ++modelStateToken;
  if (!state.workspace) {
    renderComposerControls();
    updateChatHeader();
    return;
  }
  await applyPendingThinking();
  const sessionId = state.sessionId;
  const listed = await call('model/list', {}) as RawModelListResponse | null;
  if (token !== modelStateToken) return;
  const serverHost = state.providers?.activeServerHost || hostOf(state.auth?.serverUrl) || null;
  const effective = newChatConnection();
  const engineConnections = listed ? normalizeConnectionsFromModelList(listed, serverHost) : [];
  state.connections = mergeConnectionsWithProviderStore(stillConnected(engineConnections), providerStoreConnections(), effective.connectionId);
  // The provider store is authoritative for the global default: the engine may still serve the
  // previous connection while a reload is pending (or not run yet).
  state.defaultConnectionId = normalizeConnectionId(effective.connectionId)
    ?? normalizeConnectionId(listed?.defaultConnectionId)
    ?? state.connections[0]?.connectionId
    ?? null;
  if (Array.isArray(listed?.models)) {
    const seen = new Set<string>();
    const models: typeof state.models = [];
    for (const entry of listed.models) {
      if (!entry?.model) continue;
      const connId = normalizeConnectionId(entry.connectionId ?? entry.providerType ?? entry.provider) ?? '';
      const key = `${connId}\u0000${entry.model}`;
      if (seen.has(key)) continue;
      seen.add(key);
      models.push({
        model: entry.model,
        connectionId: connId || undefined,
        provider: entry.provider,
        providerType: entry.providerType,
        upstreamProvider: entry.upstreamProvider,
        source: entry.source,
        displayName: entry.displayName,
        reasoningEfforts: entry.reasoningEfforts,
      });
    }
    state.models = models;
  } else {
    state.models = state.connections.flatMap((conn) => conn.models);
  }
  state.modelSource = typeof listed?.source === 'string' ? listed.source : (state.providers?.profiles?.length ? 'local' : null);

  const current = await call('model/get', sessionId ? { sessionId } : {});
  if (token !== modelStateToken) return;
  const stillCurrent = state.sessionId === sessionId && (sessionId !== null || state.pendingBinding == null);
  if (current && stillCurrent) {
    const connId = normalizeConnectionId(current.connectionId ?? current.provider);
    if (connId) {
      state.currentConnectionId = connId;
      state.currentProvider = legacyProviderForConnection(connId) ?? null;
    }
    if (current.model) {
      state.currentModel = String(current.model);
    }
    state.modelGetMeta = sessionId ? {
      isOverride: current.isOverride === true,
      stale: current.stale === true,
      staleReason: typeof current.staleReason === 'string' ? current.staleReason : null,
      requestedConnectionId: typeof current.requestedConnectionId === 'string' ? current.requestedConnectionId : null,
      requestedModel: typeof current.requestedModel === 'string' ? current.requestedModel : null,
      defaultConnectionId: normalizeConnectionId(current.defaultConnectionId) ?? state.defaultConnectionId,
      label: typeof current.label === 'string' ? current.label : null,
    } : null;
  } else if (!sessionId) {
    state.modelGetMeta = null;
  }

  // The header capsule compares the session's binding with the live global default, not with the
  // engine's still-reloading copy of it.
  if (state.modelGetMeta && sessionId && !state.modelGetMeta.stale) {
    const globalDefault = normalizeConnectionId(effective.connectionId) ?? state.defaultConnectionId;
    const sessionConnection = normalizeConnectionId(state.currentConnectionId);
    if (globalDefault && sessionConnection) {
      state.modelGetMeta = {
        ...state.modelGetMeta,
        isOverride: sessionConnection.toLowerCase() !== globalDefault.toLowerCase(),
        defaultConnectionId: globalDefault,
      };
    }
  }

  const resolved = resolveActiveBinding({
    sessionId: state.sessionId,
    pendingBinding: state.pendingBinding,
    currentConnectionId: state.currentConnectionId,
    currentModel: state.currentModel,
    connections: state.connections,
    defaultConnectionId: state.defaultConnectionId,
    providerEffectiveDefault: newChatConnection(),
  });
  const level = await savedThinking(resolved.connectionId, resolved.model, state.sessionId);
  if (token !== modelStateToken) return;
  state.thinkingLevel = level;
  renderComposerControls();
  updateChatHeader();
}

/** For settings that only take effect in a fresh engine process: dispose + lazily respawn. */
async function restartWorkspaceEngine(): Promise<void> {
  const workspace = state.workspace;
  if (!workspace) return;
  const sessionId = state.sessionId;
  await window.coreai.restartEngine(workspace);
  if (sessionId && sessionId === state.sessionId) {
    const resumed = await call('session/resume', { sessionId });
    const view = findSessionView(sessionId);
    if (resumed && view) applyResumeStatus(view, resumed);
  }
}

/** Computer use enable/disable restart engines too; the open session must be resumed before it sends again. */
async function resumeOpenSession(): Promise<void> {
  const sessionId = state.sessionId;
  if (!sessionId || !state.workspace) return;
  const resumed = await call('session/resume', { sessionId });
  const view = findSessionView(sessionId);
  if (resumed && view && sessionId === state.sessionId) applyResumeStatus(view, resumed);
}

/**
 * Applies a resume result to its view. A session the engine reports as not-running while the view
 * still shows a live turn was lost outside this client (engine restart/crash): the stale turn is
 * finalized instead of ticking forever. The grace period keeps a just-sent message — whose driver
 * thread may not have started yet — from being mistaken for one.
 */
function applyResumeStatus(view: SessionView, resumed: any): void {
  const status = String(resumed?.status ?? 'idle').toLowerCase();
  const clock = view.turnClock;
  if (status !== 'running' && clock && Date.now() - clock.startedAt > 5_000) {
    finalizeInterruptedTurn(view);
  }
  setViewStatus(view, status);
  applyOpenState(view, resumed);
}

/** Puts back what was announced only once: a run left interrupted. */
function applyOpenState(view: SessionView, resumed: any): void {
  if (resumed?.interruptedRun?.taskRunId && view.status !== 'running') showInterruptedBar(view, String(resumed.interruptedRun.taskRunId));
  else removeInterruptedBar(view);
}

function withCount(label: string, workspace: string | null): string {
  const count = workspace ? summaryCount(workspace) : 0;
  return count > 0 ? `${label} · ${count}` : label;
}

function otherWorkspacesWithSessions(): WorkspaceSummary[] {
  return state.summaries
    .filter((summary) => summary.count > 0 && summary.path !== state.workspace)
    .sort((a, b) => b.latestUpdatedAt - a.latestUpdatedAt);
}

/** Most recently used session across the other workspaces — the "resume last" rescue. */
function resumeTarget(): WorkspaceSummary | null {
  let best: WorkspaceSummary | null = null;
  for (const summary of otherWorkspacesWithSessions()) {
    if (!summary.latestSessionId) continue;
    if (!best || summary.latestUpdatedAt > best.latestUpdatedAt) best = summary;
  }
  return best;
}

async function resumeLastSession(summary: WorkspaceSummary): Promise<void> {
  if (!summary.latestSessionId) return;
  await openWorkspaceSession(summary.path, summary.latestSessionId);
}

/** What installing an update does to sessions that are still running. */
function runningSessionsAfterUpdate(): string {
  return continueInterrupted ? 'continue after the restart' : 'are interrupted and wait for you to continue them';
}

/** Sessions of the open project outside the archive; the engine lists the archived ones as well. */
function listedSessions(): SessionRow[] {
  const archived = new Set(archivedOf(state.workspace).map((row) => row.sessionId));
  return state.sessions.filter((session) => !archived.has(session.sessionId)).map(withPendingTitle);
}

/** Names given to conversations whose engine has not confirmed them yet; every reload still brings the old ones. */
const pendingTitles = new Map<string, string>();
/** Conversations being deleted: another project's engine may have to start for it, which takes seconds. */
const deletingSessions = new Set<string>();

function withPendingTitle<T extends { sessionId: string }>(session: T): T {
  const title = pendingTitles.get(session.sessionId);
  return title === undefined ? session : { ...session, title };
}

function archivedOf(workspace: string | null): ArchivedRow[] {
  return state.summaries.find((summary) => summary.path === workspace)?.archivedSessions ?? [];
}

/**
 * Summaries are read again after a turn. A project left during its first one has a conversation its summary does
 * not know, and would be taken for empty.
 */
function keepFirstSessions(): void {
  const summary = state.summaries.find((entry) => entry.path === state.workspace);
  const rows = listedSessions();
  if (!summary || summary.count > 0 || !rows.length) return;
  summary.count = rows.length;
  summary.recentSessions = rows.map((row) => ({ sessionId: row.sessionId, title: row.title ?? null, updatedAt: Date.parse(row.updatedAt ?? '') || 0 }));
}

/** The rows of a project that is not open, as the main process read them from disk. */
function recentRows(summary: WorkspaceSummary | undefined): SessionRow[] {
  return (summary?.recentSessions ?? []).map((recent) => ({
    sessionId: recent.sessionId,
    title: recent.title ?? undefined,
    updatedAt: recent.updatedAt ? new Date(recent.updatedAt).toISOString() : undefined,
  }));
}

function renderSessionItems(): void {
  if (!sessionItemsEl) return;
  closeSessionMenu();
  sessionItemsEl.replaceChildren();

  const query = sidebarSearchQuery.trim().toLowerCase();
  const matches = (title: string, workspace: string): boolean =>
    !query || `${title} ${projectDisplayName(workspace)}`.toLowerCase().includes(query);

  let anyVisible = false;
  for (const wsPath of visibleProjects(state.summaries, state.workspace, state.info?.defaultWorkspacePath ?? null)) {
    const isActiveWs = wsPath === state.workspace;
    const summary = state.summaries.find((s) => s.path === wsPath);
    const rows = (isActiveWs ? listedSessions() : recentRows(summary).map(withPendingTitle))
      .filter((session) => matches(session.title || session.sessionId, wsPath));
    if (query && rows.length === 0) continue;
    anyVisible = true;
    sessionItemsEl.append(buildProjectGroup(wsPath, summary, rows, Boolean(query)));
  }
  const archived = archivedRows(state.summaries).map(withPendingTitle).filter((row) => matches(row.title || row.sessionId, row.workspace));
  if (archived.length) {
    anyVisible = true;
    sessionItemsEl.append(buildArchivedGroup(archived, Boolean(query)));
  }

  if (!anyVisible && query) {
    sessionItemsEl.append(el('div', 'session-sub-empty', 'No matching conversations'));
  }

  if (sessionRename) {
    const input = sessionItemsEl.querySelector<HTMLInputElement>('.session-rename-input');
    input?.focus();
    if (input && sessionRename.select) {
      input.select();
      sessionRename.select = false;
    }
  }
}

function buildProjectGroup(wsPath: string, summary: WorkspaceSummary | undefined, rows: SessionRow[], searching: boolean): HTMLElement {
  const isActiveWs = wsPath === state.workspace;
  const group = el('div', `project-group${isActiveWs ? ' current' : ''}`);
  group.append(buildProjectRow(wsPath, summary));
  if (!searching && collapsedProjects.has(wsPath)) return group;
  if (rows.length === 0) {
    group.append(el('div', 'project-empty-hint', summary?.archivedSessions?.length ? 'All conversations are archived' : 'No conversations yet'));
    return group;
  }
  const expanded = searching || expandedProjects.has(wsPath);
  const hasMore = isActiveWs && state.hasMoreSessions;
  for (const session of expanded ? rows : rows.slice(0, 5)) group.append(buildSessionRow(session, wsPath));
  if (!expanded && (rows.length > 5 || hasMore)) {
    group.append(showMoreButton('Show more', () => {
      expandedProjects.add(wsPath);
      renderSessionItems();
      if (rows.length <= 5) void loadMoreSessions();
    }));
  } else if (expanded && hasMore && !searching) {
    group.append(showMoreButton('Load more…', () => void loadMoreSessions()));
  }
  return group;
}

function showMoreButton(label: string, onClick: () => void): HTMLButtonElement {
  const button = el('button', 'project-show-more', label) as HTMLButtonElement;
  button.type = 'button';
  button.onclick = onClick;
  return button;
}

function buildProjectRow(wsPath: string, summary: WorkspaceSummary | undefined): HTMLElement {
  const pinned = summary?.pinned === true;
  const line = el('div', 'project-folder-line');
  const folderRow = el('button', `project-folder-row${wsPath === state.workspace ? ' current' : ''}`) as HTMLButtonElement;
  folderRow.type = 'button';
  folderRow.title = wsPath;
  folderRow.append(icon('folder'), el('span', 'project-folder-name', projectDisplayName(wsPath)));
  folderRow.onclick = () => {
    if (collapsedProjects.has(wsPath)) collapsedProjects.delete(wsPath);
    else collapsedProjects.add(wsPath);
    renderSessionItems();
  };
  line.append(folderRow);
  // Today's default project leaves the list by itself while it is empty, and tomorrow it is another folder: pinning it
  // would keep the wrong one.
  if (!isDatedDefaultWorkspace(wsPath) || workspaceLabel(wsPath) !== 'default') {
    line.append(moreButton('Project actions', () => [
      menuItem('pin', pinned ? 'Unpin project' : 'Pin project', () => void setProjectPinned(wsPath, !pinned)),
      menuItem('x', 'Remove from list', () => void removeProject(wsPath)),
    ]));
  }
  if (pinned) {
    const unpin = el('button', 'project-row-action pinned') as HTMLButtonElement;
    unpin.type = 'button';
    unpin.title = 'Unpin project';
    unpin.append(icon('pin'));
    unpin.onclick = () => void setProjectPinned(wsPath, false);
    line.append(unpin);
  }
  return line;
}

async function setProjectPinned(workspace: string, pinned: boolean): Promise<void> {
  const changed = await window.coreai.workspacePin(workspace, pinned);
  if (!changed.ok) {
    toast(`Could not ${pinned ? 'pin' : 'unpin'} “${projectDisplayName(workspace)}”: ${changed.error}`, 'error');
    return;
  }
  toast(pinned ? 'Project pinned to the top of the list' : 'Project unpinned');
  await loadSummaries();
}

async function removeProject(workspace: string): Promise<void> {
  const name = projectDisplayName(workspace);
  // Tasks and channels change on other pages, so the row may know less than the question has to say.
  await loadSummaries();
  const summary = state.summaries.find((entry) => entry.path === workspace);
  const question = [`Remove “${name}” from the list?`,
    `Nothing is deleted. To bring the project and its conversations back, open its folder again:\n${workspace}`];
  const tasks = summary?.scheduledTasks ?? 0;
  if (tasks === 1) question.push('Its scheduled task stays on. You can turn it off under Library → Scheduled tasks.');
  if (tasks > 1) question.push(`Its ${tasks} scheduled tasks stay on. You can turn them off under Library → Scheduled tasks.`);
  if (summary?.channels?.length) question.push(`Messages from ${summary.channels.join(', ')} still go to this project. You can change that under Settings → Channels.`);
  if (!window.confirm(question.join('\n\n'))) return;
  const removed = await window.coreai.workspaceRemove(workspace);
  if (!removed.ok) {
    toast(`Could not remove “${name}”: ${removed.error}`, 'error');
    return;
  }
  collapsedProjects.delete(workspace);
  expandedProjects.delete(workspace);
  state.workspaces = state.workspaces.filter((entry) => entry !== workspace);
  state.summaries = state.summaries.filter((entry) => entry.path !== workspace);
  const wasOpen = state.workspace === workspace;
  toast(`Removed “${name}” from the list`, '', { label: 'Undo', run: () => void undoRemoveProject(workspace, wasOpen) });
  await refreshDefaultProject();
  if (state.workspace === workspace) {
    if (state.defaultExists) await connect(state.info.defaultWorkspacePath);
    else await enterDefaultMode();
    return;
  }
  await showProjectListChange();
}

async function undoRemoveProject(workspace: string, reopen: boolean): Promise<void> {
  const restored = await window.coreai.workspaceUndoRemove(workspace);
  if (!restored.ok) {
    toast(`Could not bring “${projectDisplayName(workspace)}” back: ${restored.error}`, 'error');
    return;
  }
  if (reopen) await connect(workspace);
  else await showProjectListChange();
}

/** The project list changed without another project being opened: the sidebar and the composer's menu follow. */
async function showProjectListChange(): Promise<void> {
  state.workspaces = (await window.coreai.getSettings())?.workspaces ?? state.workspaces;
  await loadSummaries();
  renderSidebar();
  renderComposerControls();
}

/** Conversations the user put away, out of every listed project. */
function buildArchivedGroup(rows: Array<ArchivedRow & { workspace: string }>, searching: boolean): HTMLElement {
  const group = el('div', 'project-group archived-group');
  const open = searching || archivedOpen;
  const toggle = el('button', 'project-folder-row') as HTMLButtonElement;
  toggle.type = 'button';
  toggle.title = 'Archived conversations';
  toggle.setAttribute('aria-expanded', String(open));
  toggle.append(icon('archive'), el('span', 'project-folder-name', `Archived · ${rows.length}`));
  toggle.onclick = () => {
    archivedOpen = !archivedOpen;
    archivedShown = ARCHIVED_PAGE_SIZE;
    renderSessionItems();
  };
  group.append(toggle);
  if (!open) return group;
  for (const row of rows.slice(0, archivedShown)) group.append(buildArchivedRow(row));
  if (rows.length > archivedShown) {
    group.append(showMoreButton('Show more', () => {
      archivedShown += ARCHIVED_PAGE_SIZE;
      renderSessionItems();
    }));
  }
  return group;
}

function buildArchivedRow(archived: ArchivedRow & { workspace: string }): HTMLElement {
  const session: SessionRow = { sessionId: archived.sessionId, title: archived.title ?? undefined };
  const active = state.nav === 'sessions' && session.sessionId === state.sessionId;
  if (deletingSessions.has(session.sessionId)) return buildDeletingRow(session);
  const row = el('div', `session-sub-row${active ? ' active' : ''}`);
  const item = el('button', 'session-sub-item') as HTMLButtonElement;
  item.type = 'button';
  item.title = `${session.title || session.sessionId}\n${projectDisplayName(archived.workspace)} · archived ${fmtTime(new Date(archived.archivedAt).toISOString())}`;
  item.append(el('span', 'session-title', session.title || session.sessionId));
  item.onclick = () => {
    if (session.sessionId !== state.sessionId) void openWorkspaceSession(archived.workspace, session.sessionId);
    else void showConversationView();
  };
  row.append(item, moreButton('Archived conversation actions', () => [
    menuItem('restore', 'Restore', () => void setSessionArchived(session, archived.workspace, false)),
    menuItem('trash', 'Delete', () => void deleteSession(session, archived.workspace), 'danger'),
  ]));
  return row;
}

function sessionStateLabel(state?: string): string {
  switch (state) {
    case 'corrupt': return 'file corrupted';
    case 'newer_version': return 'needs newer core-ai';
    case 'io_error': return 'unreadable';
    default: return 'unavailable';
  }
}

function buildDeletingRow(session: SessionRow): HTMLElement {
  const row = el('div', 'session-sub-row deleting');
  const item = el('button', 'session-sub-item') as HTMLButtonElement;
  item.type = 'button';
  item.disabled = true;
  item.title = 'Deleting…';
  item.append(el('span', 'session-spin'), el('span', 'session-title', session.title || session.sessionId));
  row.append(item);
  return row;
}

function buildSessionRow(session: SessionRow, workspace: string): HTMLElement {
  if (deletingSessions.has(session.sessionId)) return buildDeletingRow(session);
  const active = state.nav === 'sessions' && session.sessionId === state.sessionId;
  const row = el('div', `session-sub-row${active ? ' active' : ''}`);
  if (sessionRename?.sessionId === session.sessionId) {
    const input = el('input', 'session-rename-input');
    input.value = sessionRename.value;
    input.spellcheck = false;
    input.maxLength = 200;
    input.oninput = () => {
      if (sessionRename?.sessionId === session.sessionId) sessionRename.value = input.value;
    };
    input.onkeydown = (event) => {
      if (event.key === 'Enter') {
        event.preventDefault();
        void commitSessionRename(session.sessionId);
      } else if (event.key === 'Escape') {
        event.preventDefault();
        cancelSessionRename();
      }
    };
    input.onblur = () => {
      if (input.isConnected) void commitSessionRename(session.sessionId);
    };
    row.append(input);
    return row;
  }
  const item = el('button', `session-sub-item${active ? ' active' : ''}`);
  if (session.status === 'running') {
    item.append(el('span', 'session-spin'));
  }
  const fullTitle = session.title || session.sessionId;
  item.append(el('span', 'session-title', fullTitle));
  const broken = session.state && session.state !== 'ok';
  if (broken) {
    item.append(el('span', 'session-sub-state', sessionStateLabel(session.state)));
  }
  if (session.persistenceFailed) {
    const dot = el('span', 'session-dot save');
    dot.title = 'This session was not saved';
    item.append(dot);
  }
  const sessionSurface = surfaces.peek(session.sessionId);
  if (sessionSurface?.artifactUnread) {
    const dot = el('span', 'session-dot artifact');
    dot.title = 'New artifacts while you were away';
    item.append(dot);
  }
  if (browserBusy.has(session.sessionId)) {
    const dot = el('span', 'session-dot browser');
    dot.title = 'This session is using the browser';
    item.append(dot);
  }
  const tooltip = [fullTitle];
  const updatedAt = fmtTime(session.updatedAt);
  if (updatedAt) tooltip.push(updatedAt);
  if (session.status === 'running') tooltip.push('running');
  if (workspace !== state.workspace) tooltip.push(workspace);
  item.title = tooltip.join('\n');
  item.onclick = () => {
    if (broken) {
      toast(`Session cannot be opened: ${sessionStateLabel(session.state)}`, 'error');
      return;
    }
    if (session.sessionId !== state.sessionId) void openWorkspaceSession(workspace, session.sessionId);
    else void showConversationView();
  };
  row.append(item, moreButton('Session actions', () => sessionMenuItems(session, workspace)));
  return row;
}

/** The "…" of a sidebar row; the menu is built when it opens, so it never offers a stale choice. */
function moreButton(title: string, items: () => HTMLElement[]): HTMLElement {
  const more = el('button', 'session-more') as HTMLButtonElement;
  more.type = 'button';
  more.title = title;
  more.setAttribute('aria-label', title);
  more.setAttribute('aria-haspopup', 'menu');
  more.append(icon('more-horizontal'));
  more.onclick = (event) => {
    event.stopPropagation();
    openSidebarMenu(more, items());
  };
  return more;
}

function menuItem(iconName: keyof typeof ICONS, label: string, action: () => void, kind = ''): HTMLElement {
  const item = el('button', `session-menu-item${kind ? ` ${kind}` : ''}`) as HTMLButtonElement;
  item.type = 'button';
  item.setAttribute('role', 'menuitem');
  item.append(icon(iconName), el('span', undefined, label));
  item.onclick = () => {
    closeSessionMenu();
    action();
  };
  return item;
}

function closeSessionMenu(): void {
  sessionMenu?.remove();
  sessionMenu = null;
  disposeSessionMenu?.();
  disposeSessionMenu = null;
}

function sessionMenuItems(session: SessionRow, workspace: string): HTMLElement[] {
  const remove = menuItem('trash', 'Delete', () => void deleteSession(session, workspace), 'danger');
  const items = session.persistenceFailed ? [menuItem('refresh', 'Retry save', () => void retrySessionSave(session.sessionId))] : [];
  if (session.state && session.state !== 'ok') return [...items, remove];
  return [
    ...items,
    menuItem('pin', isPinnedSession('local', session.sessionId) ? 'Unpin' : 'Pin', () => togglePinSession({
      kind: 'local',
      id: session.sessionId,
      title: session.title || session.sessionId,
      workspace,
    })),
    menuItem('pencil', 'Rename', () => startSessionRename(session, workspace)),
    menuItem('archive', 'Archive', () => void setSessionArchived(session, workspace, true)),
    remove,
  ];
}

/** Per-row actions menu; anchored beside the row so it never covers the list. */
function openSidebarMenu(anchor: HTMLElement, items: HTMLElement[]): void {
  closeSessionMenu();
  const menu = el('div', 'session-menu');
  menu.setAttribute('role', 'menu');
  menu.append(...items);
  document.body.append(menu);
  const rect = anchor.getBoundingClientRect();
  let left = rect.right + 6;
  if (left + menu.offsetWidth > window.innerWidth - 8) left = Math.max(8, rect.left - menu.offsetWidth - 6);
  let top = rect.top;
  if (top + menu.offsetHeight > window.innerHeight - 8) top = Math.max(8, window.innerHeight - menu.offsetHeight - 8);
  menu.style.left = `${left}px`;
  menu.style.top = `${top}px`;
  sessionMenu = menu;

  const onDown = (event: MouseEvent) => {
    if (!menu.contains(event.target as Node)) closeSessionMenu();
  };
  const onKey = (event: KeyboardEvent) => {
    // Whatever else has the focus keeps its keys.
    if (event.key !== 'Escape' && !menu.contains(document.activeElement)) return;
    if (event.key === 'Escape' || event.key === 'Tab') {
      event.preventDefault();
      closeSessionMenu();
      anchor.focus();
    } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      const step = event.key === 'ArrowDown' ? 1 : -1;
      items[(items.indexOf(document.activeElement as HTMLElement) + step + items.length) % items.length]?.focus();
    }
  };
  document.addEventListener('mousedown', onDown);
  document.addEventListener('keydown', onKey);
  // The menu sits at the end of the page, so without this Tab would have to pass everything in between.
  items[0]?.focus();
  anchor.setAttribute('aria-expanded', 'true');
  disposeSessionMenu = () => {
    anchor.setAttribute('aria-expanded', 'false');
    document.removeEventListener('mousedown', onDown);
    document.removeEventListener('keydown', onKey);
  };
}

function startSessionRename(session: SessionRow, workspace: string): void {
  const previous = session.title ?? '';
  sessionRename = { workspace, sessionId: session.sessionId, previous, value: previous, select: true };
  renderSessionItems();
}

function cancelSessionRename(): void {
  if (!sessionRename) return;
  sessionRename = null;
  renderSessionItems();
}

/** Commits the sidebar rename; Escape cancels, an empty or unchanged title keeps the old one. */
async function commitSessionRename(sessionId: string): Promise<void> {
  const pending = sessionRename;
  if (!pending || pending.sessionId !== sessionId) return;
  sessionRename = null;
  const { workspace } = pending;
  const title = pending.value.trim();
  if (!title || title === pending.previous) {
    renderSessionItems();
    return;
  }
  // Another project's engine may have to start first, so the row does not wait for the answer.
  pendingTitles.set(sessionId, title);
  renderSessionItems();
  const renamed = await callIn(workspace, 'session/rename', { sessionId, title });
  if (renamed) {
    const row = state.sessions.find((candidate) => candidate.sessionId === sessionId);
    if (row) row.title = title;
    if (state.sessionId === sessionId) {
      state.sessionTitle = title;
      updateChatHeader();
    }
    renameSessionPin(sessionId, title);
    await loadSummaries();
  }
  // A second rename may have been typed while this one was on its way.
  if (pendingTitles.get(sessionId) === title) pendingTitles.delete(sessionId);
  renderSessionItems();
}

async function retrySessionSave(sessionId: string): Promise<void> {
  const result = await call('session/save', { sessionId });
  if (!result) return;
  const row = state.sessions.find((session) => session.sessionId === sessionId);
  if (row) {
    row.persistenceFailed = !result.persisted;
    renderSessionItems();
  }
  toast(result.persisted ? 'Session saved' : 'Session still could not be saved', result.persisted ? '' : 'error');
}

async function deleteSession(session: SessionRow, workspace: string): Promise<void> {
  const { sessionId } = session;
  const name = session.title || sessionId;
  const busy = session.status === 'running' || await window.coreai.sessionBusy(workspace, sessionId).catch(() => false);
  const details = busy ? '\n\nIts turn is still running and is cancelled.' : '';
  if (!window.confirm(`Delete session “${name}”?\n\nThis removes the conversation from disk.${details}`)) return;
  if (deletingSessions.has(sessionId)) return;
  deletingSessions.add(sessionId);
  renderSessionItems();
  const deleted = await callIn(workspace, 'session/delete', { sessionIds: [sessionId] });
  if (!deleted) {
    deletingSessions.delete(sessionId);
    renderSessionItems();
    return;
  }
  if (sessionRename?.sessionId === sessionId) sessionRename = null;
  state.sessions = state.sessions.filter((row) => row.sessionId !== sessionId);
  state.pendingSessionIds.delete(sessionId);
  surfaces.delete(sessionId);
  sessionArtifacts.delete(sessionId);
  browserBusy.delete(sessionId);
  browserCalls.delete(sessionId);
  sessionStatus.delete(sessionId);
  const view = findSessionView(sessionId);
  if (view) disposeSessionView(view);
  dropSessionPin(sessionId);
  renderSessionItems();
  await leaveSession(sessionId);
  toast(`Deleted “${name}”`);
  // The rows of a project that is not open come from disk, so the mark stays until they were read again.
  void loadSummaries().then(() => {
    deletingSessions.delete(sessionId);
    renderSessionItems();
  });
  if (workspace === state.workspace) void refreshSessionList();
}

/** The conversation on screen was deleted or put away: the chat goes back to a blank one. */
async function leaveSession(sessionId: string): Promise<void> {
  if (state.sessionId !== sessionId) return;
  if (state.nav === 'sessions') {
    await startNewConversation();
    return;
  }
  state.sessionId = null;
  state.sessionTitle = '';
  updateChatHeader();
}

async function setSessionArchived(session: SessionRow, workspace: string, archived: boolean): Promise<void> {
  const name = session.title || session.sessionId;
  const changed = await window.coreai.sessionArchive(workspace, session.sessionId, archived);
  if (!changed.ok) {
    toast(`Could not ${archived ? 'archive' : 'restore'} “${name}”: ${changed.error}`, 'error');
    return;
  }
  if (archived) dropSessionPin(session.sessionId);
  await loadSummaries();
  if (archived) await leaveSession(session.sessionId);
  toast(`${archived ? 'Archived' : 'Restored'} “${name}”`);
  if (workspace !== state.workspace) return;
  // The engine's listing did not change. Reading it again would throw a long list back to its first page.
  if (!archived && !state.sessions.some((row) => row.sessionId === session.sessionId)) {
    restoredRows.add(session.sessionId);
    state.sessions = [...state.sessions, session];
    renderSessionItems();
  }
  if (state.hasMoreSessions && listedSessions().length < SECTION_PAGE_SIZE) void loadMoreSessions();
}

let composerMenu: HTMLElement | null = null;
let disposeComposerMenu: (() => void) | null = null;

function closeComposerMenu(): void {
  composerMenu?.remove();
  composerMenu = null;
  disposeComposerMenu?.();
  disposeComposerMenu = null;
}

/** Panel mode collapses each select to an icon button; clicking it opens the same options as a menu. */
function iconMenuButton(iconName: keyof typeof ICONS, select: HTMLSelectElement, label: string): HTMLButtonElement {
  const button = el('button', 'composer-icon-btn') as HTMLButtonElement;
  button.type = 'button';
  button.disabled = select.disabled;
  button.append(icon(iconName));
  button.title = `${label}: ${select.options[select.selectedIndex]?.textContent ?? ''}`;
  button.onclick = (event) => {
    event.stopPropagation();
    if (select.disabled) return;
    openComposerMenu(button, select, label);
  };
  return button;
}

function openComposerMenu(anchor: HTMLElement, select: HTMLSelectElement, label: string): void {
  closeComposerMenu();
  const menu = el('div', 'composer-menu');
  for (const option of Array.from(select.options)) {
    const item = el('button', `composer-menu-item${option.value === select.value ? ' active' : ''}`, option.textContent ?? option.value);
    item.onclick = () => {
      closeComposerMenu();
      anchor.title = `${label}: ${option.textContent ?? option.value}`;
      select.value = option.value;
      select.dispatchEvent(new Event('change'));
    };
    menu.append(item);
  }
  document.body.append(menu);
  const rect = anchor.getBoundingClientRect();
  menu.style.left = `${Math.max(8, rect.left)}px`;
  menu.style.bottom = `${Math.max(8, window.innerHeight - rect.top + 6)}px`;
  composerMenu = menu;

  const onDown = (event: MouseEvent) => {
    if (!menu.contains(event.target as Node)) closeComposerMenu();
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') closeComposerMenu();
  };
  document.addEventListener('mousedown', onDown);
  document.addEventListener('keydown', onKey);
  disposeComposerMenu = () => {
    document.removeEventListener('mousedown', onDown);
    document.removeEventListener('keydown', onKey);
  };
}

function notifyEnabledForCurrentSession(): boolean {
  if (!state.sessionId || !state.workspace) return state.notifyPending;
  const exact = notifySessionKey(state.workspace, state.sessionId);
  if (state.notifySessions[exact] === true) return true;
  return Object.entries(state.notifySessions).some(([key, enabled]) => {
    if (enabled !== true) return false;
    const sep = key.lastIndexOf('::');
    return sep > 0 && key.slice(sep + 2) === state.sessionId && sameWorkspacePath(key.slice(0, sep), state.workspace);
  });
}

async function setSessionNotify(enabled: boolean): Promise<boolean> {
  const workspace = state.workspace;
  const sessionId = state.sessionId;
  if (!workspace || !sessionId) {
    state.notifyPending = enabled;
    return true;
  }
  const previous = { ...state.notifySessions };
  for (const key of Object.keys(state.notifySessions)) {
    const sep = key.lastIndexOf('::');
    if (sep > 0 && key.slice(sep + 2) === sessionId && sameWorkspacePath(key.slice(0, sep), workspace)) {
      delete state.notifySessions[key];
    }
  }
  const key = notifySessionKey(workspace, sessionId);
  if (enabled) state.notifySessions[key] = true;
  const applied = await window.coreai
    .notificationsSessionSet(workspace, sessionId, enabled)
    .catch(() => !enabled);
  if (applied !== enabled) {
    state.notifySessions = previous;
    toast('Could not save the notification switch', 'error');
    return false;
  }
  return true;
}

function syncSendButton(): void {
  const running = state.status === 'running';
  const hasDraft = Boolean((composerInput?.value ?? '').trim()) || pendingAttachments.length > 0;
  if (composerStopBtn) {
    composerStopBtn.hidden = !(running && hasDraft);
    composerStopBtn.disabled = !running;
  }
  if (composerSendBtn) {
    const showStop = running && !hasDraft;
    const festive = !showStop && isChristmasEnabled() && hasChristmasKeyword(composerInput?.value ?? '');
    composerSendBtn.classList.toggle('is-stop', showStop);
    composerSendBtn.classList.toggle('christmas-send-glow', festive);
    composerSendBtn.disabled = !running && !hasDraft;
    composerSendBtn.title = showStop
      ? `Stop running turn (${shortcutHint('.')})`
      : (running ? 'Send follow-up instruction (Enter)' : 'Send message (Enter)');
    composerSendBtn.setAttribute('aria-label', showStop ? 'Stop running turn' : 'Send message');
    composerSendBtn.replaceChildren(icon(showStop ? 'stop-square' : 'arrow-up'));
  }
  if (statusChip) {
    statusChip.textContent = running ? 'Running…' : '';
    statusChip.className = `composer-status ${running ? 'running' : ''}`;
  }
}

function renderChatNotifyButton(): void {
  if (!chatNotifyBtn) return;
  const enabled = notifyEnabledForCurrentSession();
  const targetText = notifyTargetDisplayLabel(state.notifyTarget);
  chatNotifyBtn.hidden = !enabled && !state.notifyTarget;
  chatNotifyBtn.classList.toggle('active', enabled);
  chatNotifyBtn.title = enabled
    ? `Notifications on — ${targetText} (click to turn off)`
    : (state.notifyTarget ? `Notify on ${targetText} when finished` : 'Configure completion notification');
  chatNotifyBtn.setAttribute('aria-pressed', String(enabled));
}

async function toggleChatNotify(): Promise<void> {
  if (!chatNotifyBtn) return;
  const wanted = !notifyEnabledForCurrentSession();
  if (!wanted) {
    if (await setSessionNotify(false)) {
      renderChatNotifyButton();
      toast('Notifications off for this session');
    }
    return;
  }
  chatNotifyBtn.disabled = true;
  try {
    const [settings, targetsResult] = await Promise.all([
      window.coreai.getSettings().catch(() => null),
      window.coreai.notificationsTargets().catch((): { ok: boolean; targets?: OcgTargetView[] } => ({ ok: false })),
    ]);
    state.notifyTarget = normalizeNotifyTargetView(settings?.notifyTarget);
    const targets = targetsResult.ok ? targetsResult.targets ?? [] : [];
    if (!state.notifyTarget) {
      const fallback = defaultNotifyTarget(targets);
      if (fallback) {
        const saved = await window.coreai
          .setSettings({ notifyTarget: notifyTargetFromOcg(fallback) })
          .catch(() => null);
        state.notifyTarget = normalizeNotifyTargetView(saved?.notifyTarget);
      }
    }
    if (!state.notifyTarget) {
      const configured = await openNotifySetupDialog(false, true);
      if (!configured) return;
    }
    const target = state.notifyTarget;
    if (!target) return;
    toast(`Checking notification channel — ${notifyTargetDisplayLabel(target)}`);
    if (!(await ensureNotifyChannelVerified(target))) return;
    if (!(await setSessionNotify(true))) return;
    renderChatNotifyButton();
    toast(`Notifications on — ${notifyTargetDisplayLabel(state.notifyTarget)}`);
  } finally {
    chatNotifyBtn.disabled = false;
  }
}

const modelPicker = new ModelPicker();

async function pickModel(picked: ModelChoice): Promise<void> {
  const { connectionId, model } = picked;
  const legacyProvider = legacyProviderForConnection(connectionId);
  if (!state.sessionId) {
    state.pendingBinding = { connectionId, model };
    state.currentConnectionId = connectionId;
    state.currentModel = model;
    state.currentProvider = legacyProvider ?? null;
    const level = await savedThinking(connectionId, model, null);
    // Another chat was opened, or another model picked, in the meantime.
    if (state.pendingBinding?.model !== model || state.pendingBinding.connectionId !== connectionId) return;
    state.thinkingLevel = level;
    const start = newChatConnection();
    const isDefault = start.connectionId?.toLowerCase() === connectionId.toLowerCase() && start.defaultModel === model;
    toast(`Model: ${picked.label} — this chat`, '', isDefault ? undefined : {
      label: 'Use for new chats',
      run: () => void chooseNewChatModel(connectionId, model),
    });
    renderComposerControls();
    return;
  }
  const target = state.sessionId;
  const takesOver = usesAntigravity(connectionId) && !usesAntigravity(state.currentConnectionId)
    && Boolean(activeSessionView()?.transcript.querySelector('.msg.user'));
  const applied = await call('model/set', { sessionId: target, connectionId, provider: legacyProvider, model, scope: 'session' });
  if (state.sessionId !== target) return;
  if (!applied) {
    renderComposerControls();
    return;
  }
  state.currentConnectionId = normalizeConnectionId(applied.connectionId ?? applied.provider) ?? connectionId;
  state.currentModel = String(applied.model ?? model);
  state.currentProvider = legacyProviderForConnection(state.currentConnectionId) ?? null;
  const level = await savedThinking(state.currentConnectionId, state.currentModel, target);
  if (state.sessionId !== target) return;
  state.thinkingLevel = level;
  toast(applied.warn ? String(applied.warn) : `Model: ${picked.label} — this chat${takesOver ? '. Antigravity gets what was said so far with your next message.' : ''}`);
  renderComposerControls();
}

async function pickThinking(level: string, activeConnectionId: string | null, model: string | null): Promise<void> {
  const connectionId = normalizeConnectionId(activeConnectionId ?? state.currentConnectionId ?? state.currentProvider);
  if (!state.workspace) {
    state.pendingThinking = connectionId && model ? { connectionId, model, level } : null;
    renderComposerControls();
    return;
  }
  const { sessionId, workspace } = state;
  const applied = await call('thinking/set', {
    level,
    model,
    sessionId: sessionId ?? undefined,
    connectionId: connectionId ?? undefined,
    provider: legacyProviderForConnection(connectionId),
  });
  if (!applied) return;
  toast(`${model} · Thinking: ${thinkingLabel(String(applied.level))}`);
  // The engine saved it; a window without one shows it from here.
  if (state.providers && connectionId && model) {
    const levels = (state.providers.thinkingLevels ??= {});
    levels[connectionId.toLowerCase()] = { ...levels[connectionId.toLowerCase()], [model]: String(applied.level) };
  }
  // Another chat or model may be on screen by now.
  if (state.sessionId !== sessionId || state.workspace !== workspace || state.currentModel !== model) {
    void refreshModelState();
    return;
  }
  state.thinkingLevel = String(applied.level);
  renderComposerControls();
}

function renderComposerControls(): void {
  closeComposerMenu();
  if (!composerControlsEl) return;
  composerControlsEl.replaceChildren();
  renderChatNotifyButton();

  const left = el('div', 'composer-controls-left');
  const right = el('div', 'composer-controls-right');

  if (composerAttachBtn) left.append(composerAttachBtn);

  const workspacePair = el('span', 'control-pair');
  const workspace = el('select', 'workspace-select composer-select') as HTMLSelectElement;

  const defaultOption = el('option', undefined, 'default');
  defaultOption.value = 'default';
  if (state.info?.defaultWorkspacePath) {
    defaultOption.title = `${state.info.defaultWorkspacePath}${state.defaultExists ? '' : ' (created on first use)'}`;
  }
  workspace.append(defaultOption);
  if (state.workspace && state.workspace !== state.info?.defaultWorkspacePath) {
    const current = el('option', undefined, projectDisplayName(state.workspace));
    current.value = state.workspace;
    current.title = state.workspace;
    workspace.append(current);
  }
  for (const known of state.workspaces) {
    if (known === state.workspace) continue;
    if (known === state.info?.defaultWorkspacePath) continue;
    const option = el('option', undefined, projectDisplayName(known));
    option.value = known;
    option.title = known;
    workspace.append(option);
  }
  const choose = el('option', undefined, '＋ Choose folder…');
  choose.value = '__choose__';
  workspace.append(choose);
  workspace.value = !state.workspace || state.workspace === state.info?.defaultWorkspacePath
    ? 'default'
    : state.workspace;
  workspace.title = state.workspace ?? 'default workspace';
  workspace.onchange = async () => {
    const value = workspace.value;
    if (value === '__choose__') {
      const chosen = await window.coreai.chooseWorkspace();
      if (chosen) await connect(chosen);
      else renderComposerControls();
      return;
    }
    if (value === 'default') {
      await refreshDefaultProject();
      if (state.workspace && state.workspace === state.info?.defaultWorkspacePath) {
        renderComposerControls();
        return;
      }
      if (state.defaultExists) {
        await connect(state.info.defaultWorkspacePath);
      } else if (state.workspace) {
        await enterDefaultMode();
        toast('Back to default — created on first use');
      } else {
        toast('The default workspace is created on first use');
      }
      return;
    }
    if (value !== state.workspace) {
      await connect(value);
    }
  };
  workspacePair.append(iconMenuButton('folder', workspace, 'Workspace'), icon('folder'), workspace);
  left.append(workspacePair);

  const policyPair = el('span', 'control-pair');
  const policy = el('select', 'policy-select composer-select') as HTMLSelectElement;
  for (const [value, label] of [['ask', 'Ask'], ['workspace-auto', 'Workspace auto'], ['full', 'Full access']] as const) {
    const option = el('option', undefined, label);
    option.value = value;
    policy.append(option);
  }
  policy.value = state.approvalPolicy;
  policy.title = 'Tool approval policy';
  policy.onchange = async () => {
    state.approvalPolicy = policy.value;
    await window.coreai.setSettings({ approvalPolicy: policy.value });
    toast(`Approval policy set to ${policy.value}`);
  };
  policyPair.append(iconMenuButton('shield', policy, 'Permissions'), icon('shield'), policy);
  left.append(policyPair);

  // Plugin composer actions only insert text; sending still goes through the normal composer path.
  for (const action of composerActions(state.plugins)) {
    const button = el('button', 'composer-plugin-action', action.title) as HTMLButtonElement;
    button.type = 'button';
    button.title = `Insert “${action.title}” from ${action.pluginId}`;
    button.onclick = () => insertComposerText(action.insertText);
    left.append(button);
  }
  for (const action of slotActions(state.plugins, 'composer.dock')) {
    const button = el('button', 'composer-plugin-action', action.title) as HTMLButtonElement;
    button.type = 'button';
    button.title = `${action.title} — ${action.pluginId}`;
    button.onclick = () => runPluginSlot(action);
    left.append(button);
  }

  const running = state.status === 'running';
  const effectiveDefault = newChatConnection();
  const zeroProviders = hasNoProvidersConfigured();

  let activeConnectionId: string | null = null;
  let activeModel: string | null = null;
  let activeModelEfforts: string[] | undefined;

  if (zeroProviders) {
    const guide = el('span', 'composer-provider-guide');
    const addBtn = el('button', 'btn small primary', 'Add provider') as HTMLButtonElement;
    addBtn.type = 'button';
    addBtn.onclick = () => openProviderSettings();
    const signInBtn = el('button', 'btn small', 'Sign in') as HTMLButtonElement;
    signInBtn.type = 'button';
    signInBtn.onclick = () => openLoginDialog();
    guide.append(addBtn, signInBtn);
    right.append(guide);
  } else {
    const active = resolveActiveBinding({
      sessionId: state.sessionId,
      pendingBinding: state.pendingBinding,
      currentConnectionId: state.currentConnectionId,
      currentModel: state.currentModel,
      connections: state.connections,
      defaultConnectionId: state.defaultConnectionId,
      providerEffectiveDefault: effectiveDefault,
    });
    activeConnectionId = active.connectionId;
    activeModel = active.model;

    const scoped = scopedModelsForConnection(state.connections, activeConnectionId, activeModel);
    const activeEntry = scoped.models.find((entry) => entry.model === activeModel);
    activeModelEfforts = activeEntry?.reasoningEfforts;
  }

  // Antigravity's levels are models of their own, which the picker knows about.
  // Without an engine the levels of a server's models are not known.
  const thinkingShown = Boolean(activeModel) && !zeroProviders && !usesAntigravity(activeConnectionId)
    && (Boolean(state.workspace) || normalizeConnectionId(activeConnectionId) !== 'server');
  if (!state.workspace) {
    const pending = state.pendingThinking;
    state.thinkingLevel = pending && pending.connectionId === normalizeConnectionId(activeConnectionId) && pending.model === activeModel
      ? pending.level
      : savedThinkingLevel(state.providers, activeConnectionId, activeModel);
  }
  if (zeroProviders) modelPicker.close();
  else {
    const start = effectiveDefault.connectionId && effectiveDefault.defaultModel ? choiceKey(effectiveDefault.connectionId, effectiveDefault.defaultModel) : null;
    right.append(modelPicker.button({
      sources: modelSources(state.connections, activeConnectionId, activeModel, agentConnections(), recentModels()),
      connectionId: activeConnectionId,
      model: activeModel,
      placeholder: state.connections.some((connection) => connection.models.length > 0) ? 'Select a model' : 'Default model',
      startKey: start,
      locked: running ? 'You can switch models when this reply is finished.' : null,
      levels: thinkingShown ? thinkingLevels(activeModelEfforts, state.thinkingLevel) : null,
      level: state.thinkingLevel,
      levelOf: (choice) => (usesAntigravity(choice.connectionId) ? null : savedThinkingLevel(state.providers, choice.connectionId, choice.model)),
      pickModel: (choice) => void pickModel(choice),
      pickLevel: (level) => void pickThinking(level, activeConnectionId, activeModel),
    }));
  }

  statusChip = el('span', `composer-status ${running ? 'running' : ''}`, running ? 'Running…' : '');
  right.append(statusChip);
  if (composerMicEl) right.append(composerMicEl);
  if (composerStopBtn) right.append(composerStopBtn);
  if (composerSendBtn) right.append(composerSendBtn);
  stopButton = composerStopBtn;

  composerControlsEl.append(left, right);
  composerEl?.querySelector('.composer-plan-line')?.remove();
  if (usesChatGptPlan(activeConnectionId)) composerEl?.append(planUsageLine({ openExternal: (url) => void window.coreai.openExternal(url) }));
  else if (usesAntigravity(activeConnectionId)) composerEl?.append(antigravityLine());
  syncSendButton();
}

let connectToken = 0;
let defaultWorkspaceInFlight: Promise<void> | null = null;

async function connect(workspace: string, keepDraftView: SessionView | null = null): Promise<void> {
  const token = ++connectToken;
  sessionListToken += 1;
  dismissPluginPage();
  for (const drawer of document.querySelectorAll('.schedule-drawer')) drawer.remove();
  keepFirstSessions();
  state.workspace = workspace;
  state.sessions = recentRows(state.summaries.find((summary) => summary.path === workspace));
  state.capabilities = [];
  state.workspaceTrust = null;
  if (workspace === state.info?.defaultWorkspacePath) state.defaultExists = true;
  state.sessionId = null;
  state.sessionTitle = '';
  sessionRename = null;
  state.pendingSessionIds.clear();
  // The first message is on its way with the model that was picked for it.
  if (!keepDraftView) state.pendingBinding = null;
  state.currentConnectionId = null;
  state.currentProvider = null;
  state.modelGetMeta = null;
  state.dismissedStaleKey = null;
  state.notifyPending = false;
  state.sessionCursor = null;
  state.hasMoreSessions = false;
  clearPendingAttachments();
  if (keepDraftView) {
    // A first message is already on screen in the blank window while the default workspace is
    // being materialized; keep that view (and its surface) alive across the rebuild.
    for (const view of [...views.values()]) {
      if (view !== keepDraftView) disposeSessionView(view);
    }
    mountedView = null;
  } else {
    disposeAllSessionViews();
    surfaces.resetDraft();
  }
  sessionStatus.clear();
  chatView = null;
  disposeTracePane();
  sessionStackEl = null;
  chatTitleEl = null;
  chatBadgesEl = null;
  state.artifacts = [];
  sessionArtifacts.clear();
  applyComposerStatus('idle');
  if (!state.workspaces.includes(workspace)) {
    state.workspaces = [workspace, ...state.workspaces];
  }
  renderSidebar();
  // Everything below waits for the engine, and a cold one takes seconds to start: put the chat on
  // screen first. From here on the user may already be typing or have opened a session, so nothing
  // after this point may reset the conversation or rebuild its window.
  if (state.nav === 'sessions') void renderContent();

  const capabilities = await window.coreai.engineCapabilities(workspace).catch(() => []);
  if (token !== connectToken) return;
  state.capabilities = capabilities;
  void refreshVoiceState();
  const trust = await window.coreai.workspaceTrust(workspace).catch(() => null);
  if (token !== connectToken) return;
  state.workspaceTrust = trust;
  updateChatHeader();
  const settings = await window.coreai.getSettings();
  if (token !== connectToken) return;
  state.info.backgroundScheduling = settings?.backgroundScheduling === true;
  state.workspaces = settings?.workspaces ?? state.workspaces;
  state.notifyTarget = normalizeNotifyTargetView(settings?.notifyTarget);
  state.notifySessions = normalizeNotifySessionsMap(settings?.notifySessions);
  renderSidebar();
  renderComposerControls();
  await loadSummaries();
  if (token !== connectToken) return;
  // Opening a new project can push out the oldest one, and its pinned conversations with it.
  renderSidebar();
  await loadSessions(true);
  if (token !== connectToken) return;
  await refreshModelState();
  if (token !== connectToken) return;
  await refreshArtifactBase();
  if (token !== connectToken) return;
  void refreshArtifactBaseline();
  if (state.nav !== 'sessions') void renderContent();
}

function knownSessionTitle(sessionId: string): string | undefined {
  return state.sessions.find((session) => session.sessionId === sessionId)?.title
    ?? pinnedSessions.find((entry) => entry.kind === 'local' && entry.id === sessionId)?.title
    ?? archivedRows(state.summaries).find((row) => row.sessionId === sessionId)?.title
    ?? undefined;
}

/** Opens the session right away instead of showing a blank chat until the workspace's engine is up. */
async function openWorkspaceSession(workspace: string, sessionId: string): Promise<void> {
  const connecting = sameWorkspacePath(workspace, state.workspace) ? null : connect(workspace);
  await openSession(sessionId);
  await connecting;
  // An older session is missing from the cached rows, so its title is only known once they are listed.
  if (state.sessionId !== sessionId || state.sessionTitle !== sessionId) return;
  state.sessionTitle = knownSessionTitle(sessionId) ?? sessionId;
  updateChatHeader();
}

async function enterDefaultMode(): Promise<void> {
  // A project that is still being opened, a listing of it and its models must not write into the blank window later.
  connectToken += 1;
  sessionListToken += 1;
  modelStateToken += 1;
  keepFirstSessions();
  state.workspace = null;
  state.capabilities = [];
  state.workspaceTrust = null;
  state.sessionId = null;
  state.sessionTitle = '';
  state.sessions = [];
  sessionRename = null;
  state.pendingSessionIds.clear();
  state.pendingBinding = null;
  state.currentConnectionId = null;
  state.currentProvider = null;
  state.modelGetMeta = null;
  state.dismissedStaleKey = null;
  // The models of a server are only known from an engine, and there is none until the first message.
  state.connections = state.connections.filter((connection) => connection.kind === 'server');
  applyProviderStoreConnections();
  state.notifyPending = false;
  state.sessionCursor = null;
  state.hasMoreSessions = false;
  clearPendingAttachments();
  disposeAllSessionViews();
  surfaces.resetDraft();
  sessionStatus.clear();
  chatView = null;
  disposeTracePane();
  sessionStackEl = null;
  chatTitleEl = null;
  chatBadgesEl = null;
  applyComposerStatus('idle');
  state.artifacts = [];
  sessionArtifacts.clear();
  state.artifactBase = null;
  renderSidebar();
  renderComposerControls();
  await renderContent();
}

/** The dated default workspace is created here — on first use: a first message, or opening a panel. */
async function materializeDefaultWorkspace(keepDraftView: SessionView | null = null): Promise<void> {
  if (defaultWorkspaceInFlight && !keepDraftView) {
    await defaultWorkspaceInFlight;
    return;
  }
  const run = (async () => {
    const workspace = await window.coreai.defaultWorkspace();
    state.defaultExists = true;
    await connect(workspace, keepDraftView);
  })();
  if (!keepDraftView) {
    defaultWorkspaceInFlight = run.finally(() => {
      if (defaultWorkspaceInFlight === run) defaultWorkspaceInFlight = null;
    });
  }
  await run;
}

// ---------- sessions ----------

/** A listing started earlier must not overwrite a newer one: statuses change while it is in flight. */
let sessionListToken = 0;
/** Live statuses from status_change events win over a listing that was computed before they arrived. */
const sessionStatus = new Map<string, string>();

/** Rows a restore put at the end of the open project's list, until the page they belong to has been loaded. */
const restoredRows = new Set<string>();

async function loadSessions(reset: boolean): Promise<void> {
  const token = ++sessionListToken;
  const { workspace } = state;
  if (!workspace) return;
  const archived = new Set(archivedOf(workspace).map((row) => row.sessionId));
  const limit = sessionPageLimit(SECTION_PAGE_SIZE, archived.size);
  const rows: SessionRow[] = [];
  let cursor: string | null = reset ? null : state.sessionCursor;
  do {
    const listed = await callIn(workspace, 'session/list', cursor ? { limit, cursor } : { limit });
    if (!listed || token !== sessionListToken) return;
    rows.push(...listed.sessions ?? []);
    cursor = listed.nextCursor ?? null;
    // A page of nothing but archived sessions would look like the end of the list.
  } while (cursor && rows.filter((row) => !archived.has(row.sessionId)).length < SECTION_PAGE_SIZE);
  if (reset) {
    const pending = await pendingSessionRows(rows);
    if (token !== sessionListToken) return;
    state.sessions = [...pending, ...rows];
    restoredRows.clear();
  } else {
    const paged = new Set(rows.map((row) => row.sessionId));
    const waiting = state.sessions.filter((row) => restoredRows.has(row.sessionId) && !paged.has(row.sessionId));
    const inPlace = state.sessions.filter((row) => !restoredRows.has(row.sessionId));
    const known = new Set(inPlace.map((session) => session.sessionId));
    state.sessions = [...inPlace, ...rows.filter((row) => !known.has(row.sessionId)), ...waiting];
    for (const sessionId of paged) restoredRows.delete(sessionId);
  }
  for (const row of state.sessions) {
    const live = sessionStatus.get(row.sessionId);
    if (live) row.status = live;
  }
  state.sessionCursor = cursor;
  state.hasMoreSessions = Boolean(cursor);
  renderSessionItems();
}

/**
 * The engine persists a session only at its first save point, so `session/list` misses one whose
 * first turn is still running. Local rows of such sessions survive the rebuild; a session the
 * engine no longer knows — restarted or crashed before that first save — is dropped instead, and
 * one the listing has caught up with retires its local row.
 */
async function pendingSessionRows(listed: SessionRow[]): Promise<SessionRow[]> {
  const listedIds = new Set(listed.map((row) => row.sessionId));
  const kept: SessionRow[] = [];
  for (const session of state.sessions) {
    if (!state.pendingSessionIds.has(session.sessionId)) continue;
    if (listedIds.has(session.sessionId)) {
      state.pendingSessionIds.delete(session.sessionId);
      continue;
    }
    const envelope = await callEnvelope('session/resume', { sessionId: session.sessionId });
    if (envelope.ok) {
      kept.push(session);
    } else {
      state.pendingSessionIds.delete(session.sessionId);
    }
  }
  return kept;
}

async function loadMoreSessions(): Promise<void> {
  await loadSessions(false);
}

async function refreshSessionList(): Promise<void> {
  await loadSessions(true);
}

/**
 * +New opens a blank conversation window only. Sessions are created lazily on the first
 * message, so clicking +New and walking away leaves no empty session behind.
 */
async function startNewConversation(): Promise<void> {
  state.sessionsTab = 'local';
  localStorage.setItem(SESSIONS_TAB_KEY, 'local');
  state.sessionId = null;
  state.sessionTitle = '';
  state.pendingBinding = null;
  state.currentConnectionId = null;
  state.currentProvider = null;
  state.modelGetMeta = null;
  state.dismissedStaleKey = null;
  state.notifyPending = false;
  clearPendingAttachments();
  surfaces.renewDraft();
  const previousDraft = findSessionView(null);
  if (previousDraft) disposeSessionView(previousDraft);
  renderSessionItems();
  updateChatHeader();
  await showConversationView();
  const view = ensureSessionView(null);
  showSessionView(view);
  showBlankHint();
  // A blank window starts from the engine default (model picks are per session); re-read it so the
  // composer shows what the next session will actually use.
  void refreshModelState();
  composerInput?.focus();
}

let draftSessionCreation: Promise<string | null> | null = null;

/**
 * The first message of a blank window creates the session (and, in `default`, the workspace).
 * Concurrent callers (a pasted attachment and a send, or a double submit) share one creation.
 */
function startNewSession(firstMessage: string): Promise<string | null> {
  if (!draftSessionCreation) {
    draftSessionCreation = createNewSession(firstMessage).finally(() => {
      draftSessionCreation = null;
    });
  }
  return draftSessionCreation;
}

async function createNewSession(firstMessage: string): Promise<string | null> {
  const draftView = findSessionView(null);
  if (!state.workspace) {
    await materializeDefaultWorkspace(draftView);
    if (!state.workspace) return null;
  }
  const workspace = state.workspace;
  // The chat is created with its model or not at all: it must never go on with another one than the composer
  // shows, and later changes of the default must not reach it.
  const binding = resolveInitialSessionBinding({
    pendingBinding: state.pendingBinding,
    currentConnectionId: state.currentConnectionId,
    currentModel: state.currentModel,
    connections: state.connections,
    providerEffectiveDefault: newChatConnection(),
  });
  const envelope = await callEnvelope('session/create', binding ? {
    connectionId: binding.connectionId,
    provider: legacyProviderForConnection(binding.connectionId),
    model: binding.model,
  } : {});
  if (!envelope.ok) {
    const waits = envelope.error?.data?.code === 'MODEL_UNAVAILABLE' && (state.providers?.pendingReloadWorkspaces?.length ?? 0) > 0;
    toast(waits
      ? `${connectionDisplayName(binding?.connectionId)} can be used here once the running chats are done. Pick another model to start now.`
      : `✗ The chat could not be started: ${envelope.error?.message ?? 'the engine did not answer'}`, 'error');
    return null;
  }
  if (state.workspace !== workspace) return null;
  const createdId = envelope.result.sessionId as string;
  state.pendingBinding = null;
  // The user may have opened another chat in the meantime.
  if (binding && state.sessionId === null) {
    state.currentConnectionId = binding.connectionId;
    state.currentModel = binding.model;
    state.currentProvider = legacyProviderForConnection(binding.connectionId) ?? null;
  }
  // Remember it until an engine listing carries it: refreshes triggered before its first save
  // point (another session starting, any turn ending) rebuild the list from disk alone.
  state.pendingSessionIds.add(createdId);
  // A failed or stale listing leaves no engine row at all — show the fresh session locally.
  if (!state.sessions.some((session) => session.sessionId === createdId)) {
    state.sessions = [{ sessionId: createdId, title: firstMessage }, ...state.sessions];
  }
  const stillOnDraft = state.sessionId == null;
  let view: SessionView;
  if (draftView && findSessionView(null) === draftView) {
    // Reuse the blank window's mounted view so the optimistic message and turn bubble stay in place.
    views.delete(viewKey(null));
    draftView.sessionId = createdId;
    draftView.historyLoaded = true;
    views.set(createdId, draftView);
    // Attaching or pasting a file on the blank window creates the session before the first
    // message is sent; the draft hint goes away with the draft, not with the send.
    dismissBlankHint(draftView);
    view = draftView;
  } else {
    view = ensureSessionView(createdId);
    view.historyLoaded = true;
  }
  if (stillOnDraft) {
    // The blank window becomes this session: its draft text, dock and artifact selection move over.
    if (composerInput) surfaces.get(null).draft = composerInput.value;
    surfaces.adopt(createdId);
    state.sessionId = createdId;
    // Files pasted into the blank window belong to this chat now, and must not start another one.
    for (const arrival of arriving) arrival.sessionId ??= createdId;
    state.sessionTitle = state.sessions.find((session) => session.sessionId === createdId)?.title ?? firstMessage;
  }
  if (state.notifyPending && state.workspace) {
    state.notifyPending = false;
    const key = notifySessionKey(state.workspace, createdId);
    state.notifySessions[key] = true;
    void window.coreai
      .notificationsSessionSet(state.workspace, createdId, true)
      .catch(() => false)
      .then((applied) => {
        if (applied) return;
        delete state.notifySessions[key];
        toast('Could not save the notification switch', 'error');
        renderComposerControls();
      });
  }
  renderSessionItems();
  if (stillOnDraft) {
    updateChatHeader();
    showSessionView(view);
  }
  // Neither the sidebar listing nor the notification switch holds up the first send. The listing
  // also runs after the send request is issued: the engine's dispatch thread would otherwise make
  // the send queue behind a workspace-wide session scan.
  window.setTimeout(() => {
    if (state.workspace === workspace) void refreshSessionList();
  }, 0);
  return createdId;
}

/** A sidebar session action means "show the conversation" — a panel must give the chat view back. */
async function showConversationView(): Promise<void> {
  dismissPluginPage();
  const alreadyShowingLocalChat = state.nav === 'sessions' && state.sessionsTab === 'local' && Boolean(chatView?.isConnected);
  state.nav = 'sessions';
  renderSidebar();
  if (alreadyShowingLocalChat) return;
  await renderContent();
}

/** A cold engine takes seconds to answer; say so instead of leaving the conversation empty. */
function showHistoryLoadingHint(view: SessionView): () => void {
  const hint = loadingLine('Loading conversation…');
  const timer = window.setTimeout(() => view.transcript.prepend(hint), 200);
  return () => {
    window.clearTimeout(timer);
    hint.remove();
  };
}

/**
 * Switching sessions only swaps which window is on screen. The outgoing view keeps its DOM,
 * streaming bubble, turn clock and tool map alive (swept later if it has nothing in flight), so a
 * session that is still working shows everything exactly where it was when the user comes back.
 */
async function openSession(sessionId: string): Promise<void> {
  state.sessionsTab = 'local';
  localStorage.setItem(SESSIONS_TAB_KEY, 'local');
  const target = sessionId;
  state.sessionId = sessionId;
  state.sessionTitle = knownSessionTitle(sessionId) ?? sessionId;
  state.pendingBinding = null;
  state.currentConnectionId = null;
  state.currentProvider = null;
  state.modelGetMeta = null;
  state.dismissedStaleKey = null;
  state.notifyPending = false;
  renderComposerControls();
  clearPendingAttachments();
  const view = ensureSessionView(target);
  renderSessionItems();
  updateChatHeader();
  await showConversationView();
  if (state.sessionId !== target) return;
  showSessionView(view);

  const stopLoadingHint = view.historyLoaded ? null : showHistoryLoadingHint(view);
  const resumed = await call('session/resume', { sessionId: target }).finally(() => stopLoadingHint?.());
  if (state.sessionId !== target) return;
  if (resumed) applyResumeStatus(view, resumed);

  if (!view.historyLoaded && !view.historyLoading) {
    view.historyLoading = true;
    const transcriptCapable = state.capabilities.includes('transcript');
    const transcriptLoaded = transcriptCapable ? await loadTranscript(view, target) : false;
    if (findSessionView(target) !== view) return;
    if (!transcriptLoaded) {
      const history = await call('session/history', { sessionId: target, limit: 300 });
      if (findSessionView(target) !== view) return;
      if (history?.messages) {
        renderHistoryMessages(view, history.messages);
      }
    } else {
      // Records older than the page wait behind "Load earlier"; those on it are recognized by their seq.
      const oldest = view.transcriptData?.nextBeforeSeq != null ? Math.min(...view.transcriptData.seqs) : -Infinity;
      for (const record of view.pendingRecords.splice(0)) {
        if (record.seq >= oldest) applyTranscriptRecord(view, record);
      }
    }
    view.historyLoading = false;
    view.historyLoaded = true;
    // Rendering the history dropped the bars; events buffered since then may already settle them.
    if (resumed) applyOpenState(view, resumed);
    // Events that arrived during the load apply after the history they belong behind.
    for (const buffered of view.pendingEvents.splice(0)) applySessionEvent(view, buffered);
    if (view === mountedView) scrollTranscript(view, true);
  }
  void refreshModelState();
}

function updateChatHeader(): void {
  if (chatTitleEl) chatTitleEl.textContent = state.sessionTitle || 'New chat';
  if (chatWorkspaceEl) {
    const wsName = state.workspace ? projectDisplayName(state.workspace) : '';
    chatWorkspaceEl.textContent = wsName;
    chatWorkspaceEl.title = state.workspace ?? '';
    chatWorkspaceEl.hidden = !wsName;
  }
  renderChatTabs();
  if (chatBadgesEl) {
    chatBadgesEl.replaceChildren();
    const meta = state.modelGetMeta;
    if (state.sessionId && meta) {
      const staleKey = `${state.sessionId}:${meta.requestedConnectionId ?? ''}`;
      if (meta.stale && state.dismissedStaleKey !== staleKey) {
        const badge = el('span', 'header-badge stale');
        const requested = meta.requestedConnectionId ?? 'previous';
        const fallbackLabel = connectionDisplayName(state.currentConnectionId);
        badge.append(el('span', 'header-badge-text', `Connection "${requested}" unavailable — using ${fallbackLabel}`));
        const openBtn = el('button', 'header-badge-btn', 'Settings') as HTMLButtonElement;
        openBtn.type = 'button';
        openBtn.onclick = () => openProviderSettings();
        const closeBtn = el('button', 'header-badge-btn', '×') as HTMLButtonElement;
        closeBtn.type = 'button';
        closeBtn.title = 'Dismiss notice';
        closeBtn.onclick = () => {
          state.dismissedStaleKey = staleKey;
          updateChatHeader();
        };
        badge.append(openBtn, closeBtn);
        chatBadgesEl.append(badge);
      } else if (meta.isOverride && !meta.stale) {
        const defaultId = meta.defaultConnectionId ?? state.defaultConnectionId ?? newChatConnection().connectionId;
        const badge = el('span', 'header-badge override');
        badge.append(el('span', 'header-badge-text',
          `Using ${connectionDisplayName(state.currentConnectionId)} (default: ${connectionDisplayName(defaultId)})`));
        if (defaultId) {
          const revertBtn = el('button', 'header-badge-btn', 'Use default') as HTMLButtonElement;
          revertBtn.type = 'button';
          revertBtn.disabled = state.status === 'running';
          revertBtn.title = state.status === 'running'
            ? 'Cannot switch connection while a turn is running'
            : `Switch this session back to ${connectionDisplayName(defaultId)}`;
          revertBtn.onclick = async () => {
            if (!state.sessionId) return;
            const targetConn = state.connections.find((c) => c.connectionId.toLowerCase() === defaultId.toLowerCase());
            const targetModel = pickModelForConnectionSwitch(targetConn)
              ?? (newChatConnection().connectionId?.toLowerCase() === defaultId.toLowerCase()
                ? newChatConnection().defaultModel
                : null)
              ?? state.currentModel
              ?? '';
            const applied = await call('model/set', {
              sessionId: state.sessionId,
              connectionId: defaultId,
              provider: legacyProviderForConnection(defaultId),
              model: targetModel,
              scope: 'session',
            });
            if (!applied) return;
            toast(`Switched session to ${connectionDisplayName(defaultId)}`);
            await refreshModelState();
          };
          badge.append(revertBtn);
        }
        chatBadgesEl.append(badge);
      }
    }
  }
  renderWorkspaceTrust();
}

// --- chat | trajectory ---------------------------------------------------------------------------

function buildChatTabs(): HTMLElement {
  const tabs = el('div', 'chat-tabs');
  tabs.setAttribute('role', 'tablist');
  tabs.setAttribute('aria-label', 'Session view');
  const labels: Array<[ChatTab, string]> = [['chat', 'Chat'], ['trajectory', 'Trajectory']];
  for (const [tab, label] of labels) {
    const button = el('button', 'chat-tab', label) as HTMLButtonElement;
    button.type = 'button';
    button.dataset.tab = tab;
    button.setAttribute('role', 'tab');
    button.onclick = () => setChatTab(tab);
    tabs.append(button);
  }
  chatTabsEl = tabs;
  return tabs;
}

function buildTracePane(): TracePane {
  const request = async (method: string, sessionId: string, params: Record<string, unknown>): Promise<any> => {
    const envelope = await callEnvelope(method, { sessionId, ...params });
    if (!envelope.ok) throw new Error(envelope.error?.message ?? 'engine call failed');
    return envelope.result;
  };
  return new TracePane({
    page: (sessionId, params) => request('session/records', sessionId, params),
    payload: (sessionId, params) => request('session/recordPayload', sessionId, params),
    openBlob: async (sessionId, path) => {
      const opened = await window.coreai.transcriptOpenBlob(sessionId, path);
      if (!opened?.ok) toast(`Could not open the file: ${opened?.error ?? 'unknown error'}`, 'error');
    },
    copy: (text) => copyText(text).catch(() => toast('Copy failed', 'error')),
    showChat: () => setChatTab('chat'),
  });
}

function canShowTrajectory(): boolean {
  return state.sessionId !== null && state.capabilities.includes('transcript');
}

function setChatTab(tab: ChatTab): void {
  // The header outlives its session for a moment while a workspace is being switched.
  if (!canShowTrajectory()) return;
  surfaces.get(state.sessionId).tab = tab;
  renderChatTabs();
}

/**
 * Shows the tab the current session was left on. The trajectory lies over the transcript, which stays
 * laid out underneath: streaming, scroll position and folded messages are not disturbed.
 */
function renderChatTabs(): void {
  if (!chatTabsEl || !tracePane || !sessionStackEl) return;
  const sessionId = state.sessionId;
  const available = canShowTrajectory();
  const tab: ChatTab = available ? surfaces.get(sessionId).tab : 'chat';
  chatTabsEl.hidden = !available;
  for (const button of chatTabsEl.querySelectorAll<HTMLButtonElement>('.chat-tab')) {
    button.setAttribute('aria-selected', String(button.dataset.tab === tab));
  }
  sessionStackEl.classList.toggle('trace-open', tab === 'trajectory');
  if (tab === 'chat' || sessionId === null) {
    tracePane.hide();
    return;
  }
  const view = findSessionView(sessionId);
  tracePane.show(sessionId, view?.status === 'running');
  syncTraceApproval();
}

function disposeTracePane(): void {
  tracePane?.dispose();
  tracePane = null;
  chatTabsEl = null;
}

/** A restricted workspace can read history but cannot run its hooks, MCP servers or skills. */
function renderWorkspaceTrust(): void {
  if (!workspaceTrustBannerEl) return;
  const trust = state.workspaceTrust;
  const restricted = Boolean(state.workspace && trust && trust.state === 'restricted' && trust.engineRestricted);
  workspaceTrustBannerEl.hidden = !restricted;
  renderPanelDock();
  workspaceTrustBannerEl.replaceChildren();
  if (!restricted) return;

  const text = el('div', 'workspace-trust-text');
  text.append(el('div', 'workspace-trust-title', 'This workspace is restricted'));
  text.append(el('div', 'hint', 'Hooks, MCP servers, workspace config and skills are not loaded until you trust this workspace. History is still readable.'));
  if (trust?.reason) text.append(el('div', 'workspace-trust-meta', `${trust.reason} · ${trust.fingerprint.slice(0, 12)}`));
  const actions = el('div', 'workspace-trust-actions');
  const trustButton = el('button', 'btn small primary', 'Trust this workspace…') as HTMLButtonElement;
  trustButton.type = 'button';
  trustButton.onclick = () => void trustCurrentWorkspace();
  const settings = el('button', 'btn small', 'Open Settings') as HTMLButtonElement;
  settings.type = 'button';
  settings.onclick = () => openSettingsView();
  actions.append(trustButton, settings);
  workspaceTrustBannerEl.append(text, actions);
}

async function trustCurrentWorkspace(): Promise<void> {
  const workspace = state.workspace;
  if (!workspace) return;
  const fingerprint = state.workspaceTrust?.fingerprint.slice(0, 16) ?? '';
  const confirmed = window.confirm(
    `Trust this workspace?\n\n`
    + `Files under .core-ai (agent.properties, hooks.json, MCP.json, plugins, skills) become executable inputs for the local agent. `
    + `Only trust a workspace you control.\n\nFingerprint: ${fingerprint}…`);
  if (!confirmed) return;
  await applyWorkspaceTrust(true);
}

async function applyWorkspaceTrust(trusted: boolean): Promise<void> {
  const workspace = state.workspace;
  if (!workspace) return;
  const result = await window.coreai.workspaceSetTrust(workspace, trusted);
  if (!result.ok) {
    toast(result.error ?? 'Could not update workspace trust', 'error');
    return;
  }
  state.workspaceTrust = result.trust ?? null;
  renderWorkspaceTrust();
  if (state.nav === 'settings') await renderContent();
  toast(trusted ? 'Workspace trusted — the engine reloaded' : 'Workspace trust revoked — the engine reloaded');
  await resumeOpenSession();
}

/** The blank-window hint describes an empty draft; it must never outlive the draft. */
function dismissBlankHint(view: SessionView): void {
  view.transcript.querySelector('.default-hint')?.remove();
}

function showBlankHint(): void {
  if (!state.workspace) {
    showDefaultHint();
    return;
  }
  const view = activeSessionView();
  if (!view || state.sessionId || view.transcript.childElementCount > 0) return;
  const hero = el('div', 'default-hint hero-blank');
  hero.append(el('h1', 'hero-title', 'What should we work on?'));
  view.transcript.append(hero);
}

function showDefaultHint(): void {
  const view = activeSessionView();
  if (!view || state.sessionId || view.transcript.childElementCount > 0) return;
  const hero = el('div', 'default-hint hero-blank');
  hero.append(el('h1', 'hero-title', 'What should we work on?'));
  view.transcript.append(hero);
}

function buildEmptyStarters(): HTMLElement {
  const starters = el('div', 'empty-starters');
  const prompts: Array<[string, string]> = [
    ['Review recent changes', 'Review my recent uncommitted changes in this workspace and highlight any potential bugs or missing tests.'],
    ['Inspect a web page', 'Open the embedded browser and help me inspect a web page.'],
    ['Search workspace memory', 'Check workspace memory and summarize the key conventions and recent decisions here.'],
  ];
  for (const [label, prompt] of prompts) {
    const pill = el('button', 'starter-pill', label) as HTMLButtonElement;
    pill.type = 'button';
    pill.onclick = () => {
      if (!composerInput) return;
      const existing = composerInput.value.trim();
      const next = existing ? `${composerInput.value.trimEnd()}\n${prompt}` : prompt;
      composerInput.value = next;
      surface.draft = next;
      composerAutoGrow?.();
      syncSendButton();
      composerInput.focus();
    };
    starters.append(pill);
  }
  return starters;
}

// ---------- chat view ----------

function buildChatView(): void {
  chatView = el('div', 'chat');

  const header = el('div', 'chat-header');
  chatTitleEl = el('span', 'chat-title', 'New chat');
  chatWorkspaceEl = el('span', 'chat-workspace-meta');
  chatWorkspaceEl.hidden = true;
  chatBadgesEl = el('span', 'chat-header-badges');
  chatNotifyBtn = el('button', 'header-icon-btn') as HTMLButtonElement;
  chatNotifyBtn.type = 'button';
  chatNotifyBtn.append(icon('bell'));
  chatNotifyBtn.onclick = () => void toggleChatNotify();
  renderChatNotifyButton();
  header.append(chatTitleEl, chatWorkspaceEl, buildChatTabs(), chatBadgesEl, buildDockToggles());
  const toggles = header.querySelector('.dock-toggles');
  if (toggles) header.insertBefore(chatNotifyBtn, toggles);

  // One session window is mounted at a time; the others keep their DOM (and scroll position) in
  // memory while their session works, and are dropped once idle.
  sessionStackEl = el('div', 'session-stack');
  tracePane = buildTracePane();
  sessionStackEl.append(tracePane.root);
  mountedView = null;
  const chatMain = el('div', 'chat-main');
  workspaceTrustBannerEl = el('div', 'workspace-trust-banner');
  workspaceTrustBannerEl.hidden = true;
  chatMain.append(header, sessionStackEl, workspaceTrustBannerEl, buildComposer(), buildEmptyStarters());
  const dock = buildRightDock();
  const dockSplitter = el('div', 'dock-resizer');
  dockResizerEl = dockSplitter;
  dockSplitter.hidden = surface.dock === 'none';
  dockSplitter.title = 'Drag to resize right workspace';
  dockSplitter.addEventListener('mousedown', (event) => {
    event.preventDefault();
    dockSplitter.classList.add('dragging');
    const onMove = (moveEvent: MouseEvent) => {
      const chatRect = chatView?.getBoundingClientRect();
      if (!chatRect) return;
      const width = Math.max(320, Math.min(Math.round(chatRect.width * 0.72), Math.round(chatRect.right - moveEvent.clientX)));
      document.documentElement.style.setProperty('--dock-width', `${width}px`);
      scheduleBrowserBounds();
    };
    const onUp = () => {
      dockSplitter.classList.remove('dragging');
      const currentWidth = document.documentElement.style.getPropertyValue('--dock-width').trim();
      if (currentWidth) localStorage.setItem('coreai.dockWidth', currentWidth);
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
      recomputeSidebarLayout();
      scheduleBrowserBounds();
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  });
  chatView.append(chatMain, dockSplitter, dock);
  renderWorkspaceTrust();
}

function buildComposer(): HTMLElement {
  const composer = el('div', 'composer');
  composerEl = composer;
  const card = el('div', 'composer-card');
  composerInput = el('textarea');
  const collapsedPlaceholder = 'Ask anything…';
  const expandedPlaceholder = 'Ask anything…';
  composerInput.rows = 1;
  composerInput.placeholder = collapsedPlaceholder;
  composerInput.onkeydown = (event) => handleComposerKeyDown(event, sendCurrent);
  composerAutoGrow = () => {
    if (!composerInput || !composerEl) return;
    fitComposerInput(composerEl, composerInput);
    syncSendButton();
  };
  composerInput.oninput = () => {
    surface.draft = composerInput?.value ?? '';
    composerAutoGrow?.();
  };
  composerInput.addEventListener('paste', (event) => void handleComposerPaste(event));

  composerAttachBtn = el('button', 'composer-attach-btn') as HTMLButtonElement;
  composerAttachBtn.type = 'button';
  composerAttachBtn.append(icon('plus'));
  composerAttachBtn.title = 'Attach images or files — or paste them into the message';
  composerAttachBtn.onclick = () => void chooseAttachments();

  composerMicEl = el('button', 'composer-mic-btn') as HTMLButtonElement;
  composerMicEl.type = 'button';
  composerMicEl.append(icon('mic'));
  composerMicEl.setAttribute('aria-label', 'Voice input');
  composerMicEl.onclick = () => void toggleVoiceInput();

  composerStopBtn = el('button', 'composer-stop-mini') as HTMLButtonElement;
  composerStopBtn.type = 'button';
  composerStopBtn.hidden = true;
  composerStopBtn.title = `Stop running turn (${shortcutHint('.')})`;
  composerStopBtn.setAttribute('aria-label', 'Stop running turn');
  composerStopBtn.append(icon('stop-square'));
  composerStopBtn.onclick = async () => {
    if (state.sessionId) await call('session/cancel', { sessionId: state.sessionId });
  };

  composerSendBtn = el('button', 'composer-send-btn') as HTMLButtonElement;
  composerSendBtn.type = 'button';
  composerSendBtn.append(icon('arrow-up'));
  composerSendBtn.onclick = async () => {
    const running = state.status === 'running';
    const hasDraft = Boolean((composerInput?.value ?? '').trim()) || pendingAttachments.length > 0;
    if (running && !hasDraft) {
      if (state.sessionId) await call('session/cancel', { sessionId: state.sessionId });
    } else {
      await sendCurrent();
    }
  };

  const inputRow = el('div', 'composer-input-row');
  inputRow.append(composerInput);
  updateComposerMic();
  composerAttachEl = el('div', 'composer-attachments');
  composerAttachEl.hidden = true;
  composerControlsEl = el('div', 'composer-controls');
  card.append(composerAttachEl, inputRow, composerControlsEl);
  composer.append(card);
  composerCollapse = attachComposerCollapse(composer, composerInput, { expandedPlaceholder, collapsedPlaceholder });
  composerAutoGrow();
  renderComposerAttachments();
  renderComposerControls();
  return composer;
}

// --- composer attachments (design §8): files are staged by the main process into the engine's
// per-session staging directory, shown as chips, and sent as image / pdf / file parts.

function baseNameOf(filePath: string): string {
  const parts = filePath.split(/[\\/]/);
  return parts[parts.length - 1] || filePath;
}

function attachmentChipEl(attachment: PendingAttachment, removable: boolean): HTMLElement {
  if (attachment.kind === 'image' && attachment.preview) {
    return imageTileEl(attachment, removable);
  }
  const chip = el('div', 'attachment-chip');
  chip.title = attachment.path;
  chip.append(icon('file'));
  chip.append(el('span', 'attachment-name', attachment.name));
  chip.append(el('span', 'attachment-size', fmtBytes(attachment.size)));
  if (removable) {
    const remove = el('button', 'attachment-remove') as HTMLButtonElement;
    remove.append(icon('x'));
    remove.title = 'Remove attachment';
    remove.onclick = () => removePendingAttachment(attachment);
    chip.append(remove);
  }
  return chip;
}

/** Attached images show as a real preview tile (click to enlarge), not just a file name. */
function imageTileEl(attachment: PendingAttachment, removable: boolean): HTMLElement {
  const tile = el('div', 'attachment-image-tile');
  tile.title = `${attachment.name} · ${fmtBytes(attachment.size)}`;
  const img = el('img', undefined) as HTMLImageElement;
  img.src = attachment.preview as string;
  img.alt = attachment.name;
  img.dataset.imageName = attachment.name;
  img.dataset.imageSize = String(attachment.size || 0);
  img.onclick = () => openAttachmentLightbox(attachment.preview as string, attachment.name, attachment.size);
  tile.append(img);
  if (removable) {
    const remove = el('button', 'attachment-remove') as HTMLButtonElement;
    remove.append(icon('x'));
    remove.title = 'Remove attachment';
    remove.onclick = (event) => {
      event.stopPropagation();
      removePendingAttachment(attachment);
    };
    tile.append(remove);
  }
  return tile;
}

function imageViewerCallbacks(includeOpenInPanel = true): ImageViewerCallbacks {
  return {
    bridge: window.coreai,
    toast,
    onOpenInPanel: includeOpenInPanel
      ? (relativePath) => openArtifactInDock(findArtifactByPath(relativePath) ?? artifactEntryFromPath(relativePath))
      : undefined,
    onLightboxOpen: () => hideBrowserView(),
    onLightboxClose: () => scheduleBrowserBounds(),
  };
}

/** Full-size interactive preview overlay with zoom, pan, copy and save. */
function openAttachmentLightbox(src: string, name: string, size: number): void {
  openImageLightbox({ src, name, size }, imageViewerCallbacks(false));
}

// --- voice input: record locally, transcribe on the server through the engine. The engine owns the
// login credentials, so the renderer only sends the base64 clip and gets text back.

function updateComposerMic(): void {
  if (!composerMicEl) return;
  composerMicEl.classList.toggle('recording', voiceStatus === 'recording');
  composerMicEl.classList.toggle('busy', voiceStatus === 'transcribing');
  if (voiceStatus === 'recording') {
    composerMicEl.disabled = false;
    composerMicEl.title = 'Recording — click to stop and transcribe';
    return;
  }
  if (voiceStatus === 'transcribing') {
    composerMicEl.disabled = true;
    composerMicEl.title = 'Transcribing…';
    return;
  }
  composerMicEl.disabled = !state.voiceReady;
  composerMicEl.title = state.voiceReady ? 'Voice input — click to record' : state.voiceHint;
}

async function refreshVoiceState(): Promise<void> {
  if (!state.workspace || !state.capabilities.includes('speech')) {
    state.voiceReady = false;
    state.voiceHint = 'Voice input needs a newer engine';
    updateComposerMic();
    return;
  }
  const envelope = await callEnvelope('speech/models');
  if (!envelope.ok) {
    state.voiceReady = false;
    state.voiceHint = 'Voice input is unavailable: ' + (envelope.error?.message ?? 'engine error');
    updateComposerMic();
    return;
  }
  const result = envelope.result as { signedIn?: boolean; models?: unknown[]; error?: string } | undefined;
  const models = Array.isArray(result?.models) ? result.models : [];
  state.voiceReady = result?.signedIn === true && models.length > 0;
  if (result?.signedIn !== true) {
    state.voiceHint = 'Sign in to use voice input';
  } else if (result.error) {
    state.voiceHint = `Voice input unavailable: ${result.error}`;
  } else {
    state.voiceHint = 'Speech transcription is not configured on the server';
  }
  updateComposerMic();
}

async function toggleVoiceInput(): Promise<void> {
  if (voiceStatus === 'transcribing') return;
  if (voiceStatus === 'recording') {
    await stopVoiceInput();
    return;
  }
  if (!state.voiceReady) {
    toast(state.voiceHint, 'error');
    return;
  }
  try {
    const recorder = new VoiceRecorder({
      maxMs: 4 * 60 * 1000,
      onTick: (elapsed) => {
        if (composerMicEl && voiceStatus === 'recording') {
          composerMicEl.title = `Recording ${fmtClock(elapsed)} — click to stop and transcribe`;
        }
      },
      onAutoStop: () => {
        toast('Recording limit reached — transcribing');
        void stopVoiceInput();
      },
    });
    await recorder.start();
    voiceRecorder = recorder;
    voiceStatus = 'recording';
    updateComposerMic();
  } catch (error) {
    voiceRecorder = null;
    voiceStatus = 'idle';
    updateComposerMic();
    toast(`Microphone unavailable: ${error instanceof Error ? error.message : String(error)}`, 'error');
  }
}

async function stopVoiceInput(): Promise<void> {
  if (voiceStatus !== 'recording' || !voiceRecorder) return;
  const recorder = voiceRecorder;
  voiceRecorder = null;
  voiceStatus = 'transcribing';
  updateComposerMic();
  try {
    const clip = await recorder.stop();
    const result = await call('speech/transcribe', {
      audio: bytesToBase64(clip.bytes),
      mimeType: clip.mimeType,
      fileName: 'voice.wav',
      // The UI locale is the best available hint; the server still auto-detects on OpenAI models.
      language: navigator.language || undefined,
    });
    const text = typeof result?.text === 'string' ? result.text.trim() : '';
    if (text) insertDictation(text);
    else if (result) toast('No speech detected');
  } catch (error) {
    toast(`Transcription failed: ${error instanceof Error ? error.message : String(error)}`, 'error');
  } finally {
    voiceStatus = 'idle';
    updateComposerMic();
    composerInput?.focus();
  }
}

/** Inserts the transcript at the caret, keeping the surrounding text separated by one space. */
function insertDictation(text: string): void {
  if (!composerInput) return;
  const value = composerInput.value;
  const start = composerInput.selectionStart ?? value.length;
  const end = composerInput.selectionEnd ?? start;
  const leading = start > 0 && !/\s$/.test(value.slice(0, start)) ? ' ' : '';
  const trailing = end < value.length && !/^\s/.test(value.slice(end)) ? ' ' : '';
  const insertion = `${leading}${text}${trailing}`;
  composerInput.value = value.slice(0, start) + insertion + value.slice(end);
  const caret = start + insertion.length;
  composerInput.setSelectionRange(caret, caret);
  composerInput.focus();
  surface.draft = composerInput.value;
  composerAutoGrow?.();
}

function fmtClock(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000));
  return `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`;
}

function renderComposerAttachments(): void {
  if (!composerAttachEl) return;
  composerAttachEl.replaceChildren();
  composerAttachEl.hidden = pendingAttachments.length === 0;
  for (const attachment of pendingAttachments) {
    composerAttachEl.append(attachmentChipEl(attachment, true));
  }
  syncSendButton();
}

async function chooseAttachments(): Promise<void> {
  let picked: { paths?: string[] } | null = null;
  try {
    picked = await window.coreai.pickAttachments();
  } catch (error) {
    toast(`Attach failed: ${cleanIpcError(error)}`, 'error');
    return;
  }
  const paths = (picked?.paths ?? []).filter((entry) => typeof entry === 'string' && entry.trim());
  if (!paths.length) return;
  await attachToMessage({ paths, images: [] });
  composerInput?.focus();
}

/** A pasted screenshot or file is attached like a picked one; pasted text is left to the textarea. */
async function handleComposerPaste(event: ClipboardEvent): Promise<void> {
  const pasted = pastedFiles(event.clipboardData, (file) => window.coreai.pathForFile(file));
  if (!pasted) return;
  event.preventDefault();
  await attachToMessage(pasted);
}

const MAX_ATTACHMENTS = 20;
/** Files on their way to a message box, by its chat; null until a new chat has an id. The message waits for them. */
const arriving = new Set<{ sessionId: string | null }>();

async function attachToMessage(files: PastedFiles): Promise<void> {
  const arrival = { sessionId: state.sessionId };
  arriving.add(arrival);
  try {
    const { paths, images } = await attachable(files);
    if (!paths.length && !images.length) return;
    // session/send only reads attachment paths inside the session's staging directory, so the
    // conversation must exist before the copy is made.
    arrival.sessionId ??= await startNewSession(paths.length ? baseNameOf(paths[0]) : images[0].name);
    if (!arrival.sessionId) return;
    const staged = paths.length
      ? await window.coreai.stageAttachments(arrival.sessionId, paths)
      : await window.coreai.stageAttachmentBuffers(arrival.sessionId,
        await Promise.all(images.map(async ({ name, file }) => ({ name, data: await file.arrayBuffer() }))));
    // The copies are for that chat only; the message box may show another one by now.
    if (state.sessionId === arrival.sessionId) showStaged(staged);
  } catch (error) {
    toast(`Attach failed: ${cleanIpcError(error)}`, 'error');
  } finally {
    arriving.delete(arrival);
  }
}

/** The files a message can still take. A folder goes into the text: the agent can open it there. */
async function attachable({ paths, images }: PastedFiles): Promise<PastedFiles> {
  const checked = await window.coreai.checkAttachments(paths);
  for (const skip of checked.skipped) toast(`Skipped ${skip.name || 'file'}: ${skip.reason}`, 'error');
  if (checked.folders.length && composerInput) {
    composerInput.setRangeText(checked.folders.join('\n'), composerInput.selectionStart, composerInput.selectionEnd, 'end');
    composerInput.dispatchEvent(new Event('input', { bubbles: true }));
  }
  const room = Math.max(0, MAX_ATTACHMENTS - pendingAttachments.length);
  if (checked.paths.length + images.length > room) toast(`At most ${MAX_ATTACHMENTS} attachments per message`, 'error');
  return { paths: checked.paths.slice(0, room), images: images.slice(0, room) };
}

function showStaged(staged: StagedAttachmentResult): void {
  for (const skip of staged?.skipped ?? []) {
    toast(`Skipped ${skip.name || 'file'}: ${skip.reason}`, 'error');
  }
  for (const attachment of staged?.attachments ?? []) {
    if (!pendingAttachments.some((entry) => entry.path === attachment.path)) {
      pendingAttachments.push(attachment);
    }
  }
  renderComposerAttachments();
}

function removePendingAttachment(attachment: PendingAttachment): void {
  pendingAttachments = pendingAttachments.filter((entry) => entry.path !== attachment.path);
  renderComposerAttachments();
  if (!attachment.reused) void window.coreai.removeAttachment(attachment.path).catch(() => undefined);
}

/** Staged copies stay on disk until the engine cleans up; only the composer chips are dropped. */
function clearPendingAttachments(): void {
  if (pendingAttachments.length === 0) return;
  pendingAttachments = [];
  renderComposerAttachments();
}

// --- Embedded browser (design §4.9 P2): the panel IS a real Chromium view (a WebContentsView
// the main process floats over `.browser-frame`). The user clicks/types the page directly; the
// agent drives the same tabs through the desktop's controlled CDP bridge. This file only
// reports the placeholder rect and renders the toolbar/tabs from state.

function buildBrowserPanel(): HTMLElement {
  const panel = el('div', 'browser-panel');
  browserPanelEl = panel;

  const toolbar = el('div', 'browser-toolbar');
  browserToolbarEl = toolbar;
  browserBackEl = browserToolButton('arrow-left', 'Back', () => browserAction(window.coreai.browserBack));
  browserForwardEl = browserToolButton('arrow-right', 'Forward', () => browserAction(window.coreai.browserForward));
  browserForwardEl.classList.add('browser-tool-secondary');
  browserReloadEl = browserToolButton('refresh', 'Reload', () => browserAction(() => {
    return state.browserStatus?.loading ? window.coreai.browserStopLoading() : window.coreai.browserReload();
  }));
  browserAddressEl = el('input', 'browser-address') as HTMLInputElement;
  browserAddressEl.spellcheck = false;
  browserAddressEl.placeholder = 'Search or enter URL';
  browserAddressEl.onkeydown = (event) => {
    if (!browserAddressEl) return;
    if (event.key === 'Enter') {
      event.preventDefault();
      const value = browserAddressEl.value;
      browserAddressEl.blur();
      void browserAction(() => window.coreai.browserNavigate(value));
    } else if (event.key === 'Escape') {
      browserAddressEl.value = state.browserStatus?.url ?? '';
      browserAddressEl.blur();
    }
  };
  browserAddressEl.onfocus = () => browserAddressEl?.select();
  const newTabBtn = browserToolButton('plus', 'New tab', () => browserAction(window.coreai.browserNewTab));
  browserOpenExternalEl = browserToolButton('arrow-up-right', 'Open in system browser', () => {
    const url = state.browserStatus?.url;
    if (url && /^https?:/i.test(url)) void window.coreai.openExternal(url);
  });
  browserOpenExternalEl.classList.add('browser-tool-secondary');
  browserFullscreenEl = null;
  browserDotEl = null;
  const stop = browserToolButton('power', 'Stop embedded browser', () => {
    const count = state.browserStatus?.tabs?.length ?? 0;
    if (count > 1 && !window.confirm(`Close all ${count} browser tabs and stop the embedded browser?`)) return;
    void stopBrowser();
  });
  stop.classList.add('browser-stop-icon');
  toolbar.append(browserBackEl, browserForwardEl, browserReloadEl, browserAddressEl, newTabBtn, browserOpenExternalEl, stop);

  browserTabsEl = el('div', 'browser-tabs');

  const body = el('div', 'browser-body');
  const frame = el('div', 'browser-frame');
  browserBodyEl = frame;
  const hint = el('div', 'browser-hint');
  const start = el('button', 'btn small primary', 'Start browser');
  start.onclick = () => void startBrowser({ openPane: true });
  hint.append(el('div', undefined, 'Embedded browser is stopped'), start);
  browserHintEl = hint;
  body.append(frame, hint);

  panel.append(toolbar, browserTabsEl, body);
  browserResizeObserver?.disconnect();
  browserResizeObserver = new ResizeObserver(() => scheduleBrowserBounds());
  browserResizeObserver.observe(frame);
  renderBrowserPanel();
  scheduleBrowserBounds();
  return panel;
}

/** Chat header right side: a single Codex-style quiet panel toggle icon (`◨`) with a subtle status dot. */
function buildDockToggles(): HTMLElement {
  const group = el('div', 'dock-toggles');
  const btn = el('button', 'header-icon-btn right-dock-toggle') as HTMLButtonElement;
  btn.type = 'button';
  btn.dataset.role = 'right-dock-toggle';
  btn.append(icon('panel-right'), el('span', 'dock-toggle-dot'));
  btn.onclick = () => toggleRightDockSmart();
  rightDockToggleEl = btn;
  browserToggleEl = null;
  artifactsToggleEl = null;
  group.append(btn);
  renderRightDockToggle();
  return group;
}

function resolveSmartDockTab(): Exclude<DockKind, 'none'> {
  if (surface.artifactUnread) return 'artifacts';
  if (state.sessionId && browserBusy.has(state.sessionId)) return 'browser';
  const lastTerminal = surface.lastDock ? terminalIdOf(surface.lastDock) : null;
  if (lastTerminal !== null && !terminalIds(surface).includes(lastTerminal)) surface.lastDock = null;
  if (surface.lastDock) {
    if (surface.lastDock === 'artifacts') {
      if (activeArtifact()) return 'artifacts';
    } else if (!isPluginDockKey(surface.lastDock) || dockTabs(state.plugins).some((tab) => tab.key === surface.lastDock)) {
      return surface.lastDock;
    } else {
      surface.lastDock = null;
    }
  }
  if (surface.openDockTabs.length > 0) {
    const last = surface.openDockTabs[surface.openDockTabs.length - 1];
    if (last.kind === 'browser' || last.kind === 'changes' || last.kind === 'files') return last.kind;
    if (last.kind === 'terminal') return `terminal:${last.id}`;
    if (last.kind === 'plugin' && dockTabs(state.plugins).some((tab) => tab.key === last.key)) return last.key;
    if (last.kind === 'artifact' && findArtifactByPath(last.path)) {
      surface.activeArtifactPath = last.path;
      return 'artifacts';
    }
  }
  const hasSessionArtifacts = Boolean(state.sessionId && (sessionArtifacts.get(state.sessionId)?.length ?? 0) > 0);
  if (hasSessionArtifacts) return 'artifacts';
  if (state.browserStatus?.running) return 'browser';
  return 'launcher';
}

function toggleRightDockSmart(): void {
  if (surface.dock !== 'none') {
    if (surface.dock === 'artifacts') surface.artifactDismissedForTurn = true;
    if (surface.dock === 'browser') surface.browserDismissedForTurn = true;
    setRightDock('none');
    return;
  }
  const target = resolveSmartDockTab();
  if (target === 'artifacts') {
    surface.artifactUnread = false;
    setRightDock('artifacts');
    void refreshArtifactBaseline();
    renderSessionItems();
  } else {
    setRightDock(target);
  }
}

function renderRightDockToggle(): void {
  if (!rightDockToggleEl) return;
  const open = surface.dock !== 'none';
  const running = Boolean(state.browserStatus?.running);
  const unread = surface.artifactUnread && surface.dock !== 'artifacts';
  const dot = rightDockToggleEl.querySelector<HTMLElement>('.dock-toggle-dot');
  if (dot) {
    dot.className = `dock-toggle-dot${unread ? ' unread' : running ? ' running' : ''}`;
  }
  rightDockToggleEl.classList.toggle('active', open);
  rightDockToggleEl.setAttribute('aria-expanded', String(open));
  rightDockToggleEl.title = unread
    ? 'Toggle side panel · New artifact'
    : running
      ? 'Toggle side panel · Browser running'
      : 'Toggle side panel';
  rightDockToggleEl.setAttribute('aria-label', rightDockToggleEl.title);
}

const LAUNCHER_FILE_EXT = /\.(md|markdown|txt|html?|json|png|jpe?g|gif|webp|svg|bmp|ico|pdf|mp4|webm|mov|ts|tsx|js|jsx|mjs|css|py|java|kt|go|rs|rb|yml|yaml|toml|csv|tsv|log|sql|sh|xml|zip|dmg|xlsx?|docx?|pptx?)$/i;

function looksLikeUrl(raw: string): boolean {
  const value = raw.trim();
  if (!value || /\s/.test(value)) return false;
  if (/^https?:\/\//i.test(value)) return true;
  if (/^(localhost|\d{1,3}(?:\.\d{1,3}){3})(:\d+)?(\/.*)?$/i.test(value)) return true;
  if (LAUNCHER_FILE_EXT.test(value)) return false;
  return /^[a-z0-9-]+(\.[a-z0-9-]+)+([:/?#].*)?$/i.test(value);
}

async function openUrlInBrowserTab(raw: string): Promise<void> {
  const target = raw.trim();
  if (!target) return;
  setRightDock('browser');
  if (!state.browserStatus?.running) {
    await startBrowser({ openPane: true });
  }
  if (state.browserStatus?.running) {
    await browserAction(() => window.coreai.browserNavigate(target));
  } else if (browserAddressEl) {
    browserAddressEl.value = target;
  }
}

async function openChatLink(url: string, event: MouseEvent, rawHref?: string | null): Promise<void> {
  if (!/^https?:\/\//i.test(url)) {
    openChatFileLink(rawHref ?? url);
    return;
  }
  const target = chatLinkTargetFor({
    preferred: chatLinkTarget,
    panelAvailable: state.nav === 'sessions' && state.sessionsTab === 'local',
    modifier: event.metaKey || event.ctrlKey,
  });
  if (target === 'panel' && await openInBrowserPane(url)) return;
  await window.coreai.openExternal(url);
}

/**
 * A chat link naming a file in the open folder (`file:///D:/ws/x.md`, `D:\ws\x.md` or `docs/x.md`)
 * opens in the read-only Files panel. Other non-web links, and files outside the folder, do nothing.
 */
function openChatFileLink(rawHref: string | null): void {
  if (state.nav !== 'sessions' || state.sessionsTab !== 'local') return;
  const relative = localFileLinkPath(state.workspace, rawHref);
  if (relative) void openWorkspaceFile(relative);
}

/** Opens a tab of its own, so a page the user or the agent is working on stays. False when there is no browser. */
async function openInBrowserPane(url: string): Promise<boolean> {
  while (browserStartPromise) await browserStartPromise;
  await startBrowser({ openPane: true, url });
  return Boolean(state.browserStatus?.running);
}

function pauseArtifactMedia(): void {
  if (!artifactBodyEl) return;
  for (const media of Array.from(artifactBodyEl.querySelectorAll<HTMLMediaElement>('video, audio'))) {
    try { media.pause(); } catch {}
  }
}

function activeDockTabEntry(): DockTabEntry | null {
  if (surface.dock === 'browser') return { kind: 'browser' };
  if (surface.dock === 'artifacts') {
    const entry = activeArtifact();
    return entry ? { kind: 'artifact', path: entry.path } : null;
  }
  if (surface.dock === 'changes' || surface.dock === 'files') return { kind: surface.dock };
  const terminal = terminalIdOf(surface.dock);
  if (terminal !== null) return { kind: 'terminal', id: terminal };
  if (isPluginDockKey(surface.dock)) return { kind: 'plugin', key: surface.dock as `plugin:${string}` };
  return null;
}

function activateDockTabEntry(entry: DockTabEntry): void {
  if (entry.kind === 'browser' || entry.kind === 'changes' || entry.kind === 'files') {
    setRightDock(entry.kind);
    return;
  }
  if (entry.kind === 'terminal') {
    setRightDock(`terminal:${entry.id}`);
    panelDock?.focusTerminal();
    return;
  }
  if (entry.kind === 'plugin') {
    setRightDock(entry.key);
    return;
  }
  if (!findArtifactByPath(entry.path)) {
    closeDockTab(entry);
    return;
  }
  surface.activeArtifactPath = entry.path;
  surface.artifactSource = false;
  surface.artifactUnread = false;
  if (surface.dock !== 'artifacts') {
    setRightDock('artifacts');
    renderArtifactPanel();
    void refreshArtifactBaseline();
  } else {
    renderArtifactPanel();
  }
  renderSessionItems();
  renderRightDockToggle();
}

function closeDockTab(entry: DockTabEntry): void {
  const current = activeDockTabEntry();
  const wasActive = Boolean(current && sameDockTab(current, entry));
  const { tabs, removedIndex } = removeDockTab(surface.openDockTabs, entry);
  surface.openDockTabs = tabs;
  if (entry.kind === 'browser') surface.browserDismissedForTurn = true;
  if (entry.kind === 'terminal') panelDock?.closeTerminals([entry.id]);
  if (entry.kind === 'artifact' && !tabs.some((tab) => tab.kind === 'artifact')) {
    surface.artifactDismissedForTurn = true;
  }
  if (!wasActive) {
    renderDockTabs();
    return;
  }
  if (entry.kind === 'artifact') pauseArtifactMedia();
  if (tabs.length > 0) {
    const next = tabs[Math.min(Math.max(0, removedIndex), tabs.length - 1)];
    activateDockTabEntry(next);
  } else {
    setRightDock('launcher');
  }
}

function syncOpenDockTabsFor(dock: DockKind): void {
  if (dock === 'browser') {
    surface.openDockTabs = ensureDockTab(surface.openDockTabs, { kind: 'browser' });
  } else if (dock === 'artifacts') {
    const entry = activeArtifact();
    if (entry) {
      surface.openDockTabs = ensureDockTab(surface.openDockTabs, { kind: 'artifact', path: entry.path });
    }
  } else if (dock === 'changes' || dock === 'files') {
    surface.openDockTabs = ensureDockTab(surface.openDockTabs, { kind: dock });
  } else if (terminalIdOf(dock) !== null) {
    surface.openDockTabs = ensureDockTab(surface.openDockTabs, { kind: 'terminal', id: terminalIdOf(dock) as string });
  } else if (isPluginDockKey(dock)) {
    surface.openDockTabs = ensureDockTab(surface.openDockTabs, { kind: 'plugin', key: dock as `plugin:${string}` });
  }
}

function openLauncherTab(): void {
  const prev = activeDockTabEntry();
  if (prev) dockTabBeforeLauncher = prev;
  dockLauncherQuery = '';
  dockLauncherSelectedIdx = -1;
  if (dockLauncherInputEl) dockLauncherInputEl.value = '';
  if (surface.dock !== 'launcher') {
    setRightDock('launcher');
  } else {
    renderDockLauncher();
  }
  window.requestAnimationFrame(() => dockLauncherInputEl?.focus());
}

/** Today's default folder is created on first use, and a panel about the folder is a use of it. */
async function ensurePanelWorkspace(): Promise<boolean> {
  if (state.workspace) return true;
  const workspace = await window.coreai.defaultWorkspace();
  if (!state.workspace) {
    state.defaultExists = true;
    // Puts the chat on screen against the new folder at once; its engine keeps starting behind it.
    void connect(workspace, findSessionView(null));
  }
  return Boolean(state.workspace && rightDockEl);
}

async function openPanelTool(tool: PanelTool): Promise<void> {
  if (tool === 'browser') {
    setRightDock('browser');
    return;
  }
  if (!(await ensurePanelWorkspace())) return;
  if (tool === 'terminal') {
    setRightDock(`terminal:${crypto.randomUUID()}`);
    panelDock?.focusTerminal();
  } else setRightDock(tool);
}

/** A shortcut opens its tool, goes back to the one already open, or closes the pane when it is in front. */
async function togglePanelTool(tool: PanelTool): Promise<void> {
  const local = state.nav === 'sessions' && state.sessionsTab === 'local';
  if (!local) {
    selectSessionsTab('local');
    await showConversationView();
  }
  const front = activeDockTabEntry();
  if (local && front?.kind === tool) {
    if (tool === 'browser') surface.browserDismissedForTurn = true;
    setRightDock('none');
    composerInput?.focus();
    return;
  }
  const open = surface.openDockTabs.filter((tab) => tab.kind === tool);
  const last = open.find((tab) => surface.lastDock === dockEntryId(tab)) ?? open[open.length - 1];
  if (last) activateDockTabEntry(last);
  else await openPanelTool(tool);
}

async function openWorkspaceFile(path: string): Promise<void> {
  await openPanelTool('files');
  panelDock?.openFile(path);
}

function isMacPlatform(): boolean {
  return document.documentElement.classList.contains('os-mac') || /Mac/i.test(navigator.platform);
}

function ensurePanelDock(): PanelDock {
  if (panelDock) return panelDock;
  const request = async (method: string, sessionId: string, params: Record<string, unknown>): Promise<any> => {
    const envelope = await callEnvelope(method, { sessionId, ...params });
    if (!envelope.ok) throw new Error(envelope.error?.message ?? 'engine call failed');
    return envelope.result;
  };
  panelDock = new PanelDock({
    bridge: window.coreai,
    icon,
    toast,
    records: (sessionId, params) => request('session/records', sessionId, params),
    payload: (sessionId, params) => request('session/recordPayload', sessionId, params),
    highlight: (code, path) => {
      const name = baseName(path).toLowerCase();
      const language = name.includes('.') ? name.slice(name.lastIndexOf('.') + 1) : name;
      return hljs.getLanguage(language) ? hljs.highlight(code, { language, ignoreIllegals: true }).value : null;
    },
    renderMarkdown: (body, text) => renderMarkdownInto(body, text),
    renderImageViewer: ({ src, name, workspace, relativePath }) => {
      const asset: ImageAsset = { src, name, workspace, relativePath };
      return createImageViewer({
        asset,
        callbacks: imageViewerCallbacks(false),
        variant: 'panel',
        onExpand: () => openImageLightbox(asset, imageViewerCallbacks(false)),
      });
    },
    mentionFile: (path) => insertComposerText(`${/\s/.test(path) ? `@"${path}"` : `@${path}`} `),
    openFile: (path) => void openWorkspaceFile(path),
    trustWorkspace: () => void trustCurrentWorkspace(),
  }, isMacPlatform());
  return panelDock;
}

/**
 * Agy-style New Tab launcher shown when opening `+` or opening the side pane with no active tabs:
 * centered `Search or enter a URL` pill + tools (Changes, Browser, Files, Terminal, plugins) + Artifacts list with count.
 */
function buildDockLauncher(): HTMLElement {
  const root = el('div', 'dock-launcher');
  dockLauncherEl = root;
  const inner = el('div', 'dock-launcher-inner');

  const searchWrap = el('div', 'dock-launcher-search-wrap');
  const searchIcon = el('span', 'dock-launcher-search-icon');
  searchIcon.append(icon('search'));
  const input = el('input', 'dock-launcher-search') as HTMLInputElement;
  input.type = 'text';
  input.spellcheck = false;
  input.placeholder = 'Search or enter a URL';
  input.setAttribute('aria-label', 'Search side panel or enter a URL');
  dockLauncherInputEl = input;
  input.oninput = () => {
    dockLauncherQuery = input.value;
    dockLauncherSelectedIdx = -1;
    renderDockLauncher();
  };
  input.onkeydown = (event) => {
    if (event.isComposing) return;
    const rows = Array.from(dockLauncherResultsEl?.querySelectorAll<HTMLButtonElement>('.dock-launcher-row') ?? []);
    if (event.key === 'ArrowDown') {
      if (!rows.length) return;
      event.preventDefault();
      dockLauncherSelectedIdx = (dockLauncherSelectedIdx + 1) % rows.length;
      syncLauncherSelection(rows);
      return;
    }
    if (event.key === 'ArrowUp') {
      if (!rows.length) return;
      event.preventDefault();
      dockLauncherSelectedIdx = dockLauncherSelectedIdx <= 0 ? rows.length - 1 : dockLauncherSelectedIdx - 1;
      syncLauncherSelection(rows);
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      const q = input.value.trim();
      if (dockLauncherSelectedIdx >= 0 && rows[dockLauncherSelectedIdx]) {
        rows[dockLauncherSelectedIdx].click();
        return;
      }
      if (looksLikeUrl(q)) {
        void openUrlInBrowserTab(q);
        return;
      }
      if (rows[0]) {
        rows[0].click();
        return;
      }
      if (q) void openUrlInBrowserTab(q);
      return;
    }
    if (event.key === 'Escape') {
      if (input.value) {
        event.preventDefault();
        input.value = '';
        dockLauncherQuery = '';
        dockLauncherSelectedIdx = -1;
        renderDockLauncher();
      } else if (surface.openDockTabs.length > 0) {
        event.preventDefault();
        const target = dockTabBeforeLauncher
          && surface.openDockTabs.some((tab) => sameDockTab(tab, dockTabBeforeLauncher!))
          ? dockTabBeforeLauncher
          : surface.openDockTabs[surface.openDockTabs.length - 1];
        activateDockTabEntry(target);
      }
    }
  };
  searchWrap.append(searchIcon, input);

  const results = el('div', 'dock-launcher-results');
  dockLauncherResultsEl = results;
  inner.append(searchWrap, results);
  root.append(inner);
  renderDockLauncher();
  return root;
}

function syncLauncherSelection(rows: HTMLButtonElement[]): void {
  rows.forEach((row, index) => {
    const on = index === dockLauncherSelectedIdx;
    row.classList.toggle('selected', on);
    if (on) row.scrollIntoView({ block: 'nearest' });
  });
}

function renderDockLauncher(): void {
  if (!dockLauncherResultsEl) return;
  const container = dockLauncherResultsEl;
  container.replaceChildren();

  const rawQuery = dockLauncherQuery.trim();
  const q = rawQuery.toLowerCase();
  const matches = (text: string): boolean => !q || text.toLowerCase().includes(q);

  // If the user typed a URL (or a web query with no local matches), offer a direct Browser action.
  const allEntriesForWebCheck = currentArtifacts();
  const hasAnyArtifactMatch = !q || allEntriesForWebCheck.some((entry) => matches(`${entry.name} ${entry.path} ${entry.kind}`));
  if (looksLikeUrl(rawQuery)) {
    const urlGroup = el('div', 'dock-launcher-group');
    const urlRow = el('button', 'dock-launcher-row') as HTMLButtonElement;
    urlRow.type = 'button';
    const ic = el('span', 'dock-launcher-row-icon');
    ic.append(icon('globe'));
    urlRow.append(
      ic,
      el('span', 'dock-launcher-row-label', `Open ${rawQuery}`),
      el('span', 'dock-launcher-row-meta', 'Browser'),
    );
    urlRow.onclick = () => void openUrlInBrowserTab(rawQuery);
    urlGroup.append(urlRow);
    container.append(urlGroup);
  } else if (rawQuery && !hasAnyArtifactMatch && !PANEL_TOOLS.some((spec) => matches(spec.keywords))) {
    const webGroup = el('div', 'dock-launcher-group');
    const webRow = el('button', 'dock-launcher-row') as HTMLButtonElement;
    webRow.type = 'button';
    const ic = el('span', 'dock-launcher-row-icon');
    ic.append(icon('search'));
    webRow.append(
      ic,
      el('span', 'dock-launcher-row-label', `Search the web for "${rawQuery}"`),
      el('span', 'dock-launcher-row-meta', 'Browser'),
    );
    webRow.onclick = () => void openUrlInBrowserTab(rawQuery);
    webGroup.append(webRow);
    container.append(webGroup);
  }

  // Primary tools, then plugins — matching Agy's clean top vertical list.
  const toolsGroup = el('div', 'dock-launcher-group');
  const browserRunning = Boolean(state.browserStatus?.running);
  const browserHost = state.browserStatus?.url && state.browserStatus.url !== 'about:blank'
    ? state.browserStatus.url.replace(/^https?:\/\//, '').replace(/\/.*$/, '')
    : '';
  for (const spec of PANEL_TOOLS) {
    const isBrowser = spec.tool === 'browser';
    if (!matches(spec.keywords) && !(isBrowser && browserHost && matches(browserHost))) continue;
    const row = el('button', 'dock-launcher-row') as HTMLButtonElement;
    row.type = 'button';
    const ic = el('span', 'dock-launcher-row-icon');
    ic.append(icon(spec.icon));
    row.append(ic, el('span', 'dock-launcher-row-label', spec.label));
    if (isBrowser && browserRunning) {
      const live = el('span', 'dock-launcher-live');
      live.append(el('span', 'dock-tab-dot running'), el('span', undefined, browserHost || 'Live'));
      row.append(live);
    }
    row.append(el('span', 'dock-launcher-row-meta', toolShortcut(spec, isMacPlatform())));
    row.onclick = () => void openPanelTool(spec.tool);
    toolsGroup.append(row);
  }

  for (const node of pluginDockNodes) {
    if (!matches(`${node.title} plugin`)) continue;
    const row = el('button', 'dock-launcher-row') as HTMLButtonElement;
    row.type = 'button';
    const ic = el('span', 'dock-launcher-row-icon');
    ic.append(icon('plugins'));
    const chev = el('span', 'dock-launcher-row-chev');
    chev.append(icon('chevron-right'));
    row.append(ic, el('span', 'dock-launcher-row-label', node.title), chev);
    row.onclick = () => setRightDock(node.key as DockKind);
    toolsGroup.append(row);
  }
  if (toolsGroup.childElementCount > 0) container.append(toolsGroup);

  // Artifacts section with count badge + Session/All scope toggle + See all.
  const allEntries = currentArtifacts();
  const filtered = q
    ? allEntries.filter((entry) => matches(`${entry.name} ${entry.path} ${entry.kind}`))
    : allEntries;

  const artGroup = el('div', 'dock-launcher-group');
  const head = el('div', 'dock-launcher-head');
  const headLeft = el('div', 'dock-launcher-head-left');
  headLeft.append(el('span', 'dock-launcher-head-title', 'Artifacts'));
  if (allEntries.length > 0) {
    headLeft.append(el('span', 'dock-launcher-badge', String(allEntries.length)));
  }
  head.append(headLeft);
  if (state.sessionId) {
    const scope = el('div', 'artifact-scope');
    const makeScope = (value: ArtifactScope, label: string, title: string): HTMLButtonElement => {
      const btn = el('button', `artifact-scope-btn${surface.artifactScope === value ? ' active' : ''}`, label) as HTMLButtonElement;
      btn.type = 'button';
      btn.title = title;
      btn.onclick = () => {
        if (surface.artifactScope === value) return;
        surface.artifactScope = value;
        dockLauncherShowAllArtifacts = false;
        renderArtifactPanel();
        void refreshArtifactBaseline();
      };
      return btn;
    };
    scope.append(
      makeScope('session', 'Session', 'Artifacts from this conversation'),
      makeScope('workspace', 'All', 'All workspace artifacts'),
    );
    head.append(scope);
  }
  artGroup.append(head);

  if (filtered.length === 0) {
    if (q) {
      artGroup.append(el('div', 'dock-launcher-empty', `No artifacts matching "${rawQuery}"`));
    } else if (artifactScope() === 'session' && state.artifacts.length > 0) {
      const showAllRow = el('button', 'dock-launcher-row') as HTMLButtonElement;
      showAllRow.type = 'button';
      const ic = el('span', 'dock-launcher-row-icon');
      ic.append(icon('artifacts'));
      showAllRow.append(
        ic,
        el('span', 'dock-launcher-row-label', `Show all workspace artifacts (${state.artifacts.length})`),
      );
      showAllRow.onclick = () => {
        surface.artifactScope = 'workspace';
        renderArtifactPanel();
      };
      artGroup.append(showAllRow);
    } else {
      artGroup.append(el('div', 'dock-launcher-empty', 'Generated documents, images, and HTML previews will appear here.'));
    }
  } else {
    const limit = q || dockLauncherShowAllArtifacts ? filtered.length : 6;
    for (const entry of filtered.slice(0, limit)) {
      const row = el('button', 'dock-launcher-row') as HTMLButtonElement;
      row.type = 'button';
      row.title = entry.path;
      const ic = el('span', 'dock-launcher-row-icon');
      if (artifactIsImage(entry)) {
        const img = el('img', 'dock-launcher-thumb') as HTMLImageElement;
        img.src = artifactUrl(entry.path, artifactVersion(entry));
        img.alt = entry.name;
        img.loading = 'lazy';
        img.onerror = () => {
          if (img.isConnected) img.replaceWith(icon('image'));
        };
        ic.append(img);
      } else {
        ic.append(icon(entry.kind === 'video' ? 'image' : 'file'));
      }
      row.append(
        ic,
        el('span', 'dock-launcher-row-label', entry.name),
        el('span', 'dock-launcher-row-meta', fmtBytes(entry.size)),
      );
      row.onclick = () => openArtifactInDock(entry);
      artGroup.append(row);
    }
    if (!q && filtered.length > limit) {
      const more = el('button', 'dock-launcher-see-all', `See all (${filtered.length})`) as HTMLButtonElement;
      more.type = 'button';
      more.onclick = () => {
        dockLauncherShowAllArtifacts = true;
        renderDockLauncher();
      };
      artGroup.append(more);
    }
  }
  container.append(artGroup);

  const rows = Array.from(container.querySelectorAll<HTMLButtonElement>('.dock-launcher-row'));
  if (dockLauncherSelectedIdx >= rows.length) dockLauncherSelectedIdx = -1;
  syncLauncherSelection(rows);
}

/**
 * The unified right side pane (Agy-style): one single 44px top tab strip with open tabs + `+`
 * New Tab launcher, right-aligned contextual actions, and full-height content underneath.
 */
function buildRightDock(): HTMLElement {
  const dock = el('div', 'right-dock');
  dock.addEventListener('animationend', (event) => {
    if (event.target !== dock) return;
    dock.classList.remove('dock-animate-in');
    scheduleBrowserBounds();
  });
  rightDockEl = dock;
  const header = el('div', 'right-dock-tabs');
  rightDockTabsEl = header;

  const strip = el('div', 'dock-tab-strip');
  dockTabStripEl = strip;

  const actions = el('div', 'dock-header-actions');
  actions.hidden = true;
  dockHeaderActionsEl = actions;
  lastDockActionsKey = '';

  const closeBtn = el('button', 'right-dock-close') as HTMLButtonElement;
  closeBtn.type = 'button';
  closeBtn.title = 'Close side panel';
  closeBtn.setAttribute('aria-label', 'Close side panel');
  closeBtn.append(icon('panel-right'));
  closeBtn.onclick = () => {
    if (surface.dock === 'artifacts') surface.artifactDismissedForTurn = true;
    if (surface.dock === 'browser') surface.browserDismissedForTurn = true;
    setRightDock('none');
  };
  rightDockCloseEl = closeBtn;

  const browserPane = buildBrowserPanel();
  header.append(strip, actions, closeBtn);
  pluginDockPanelsEl = el('div', 'right-dock-plugin-panels');
  dock.append(header, buildDockLauncher(), browserPane, buildArtifactPane(), ...ensurePanelDock().roots, pluginDockPanelsEl);
  renderDock();
  return dock;
}

function setRightDock(dock: DockKind): void {
  if (surface.dock === dock) {
    if (dock === 'launcher') renderDockLauncher();
    return;
  }
  const wasOpen = surface.dock !== 'none';
  if (surface.dock === 'artifacts' && dock !== 'artifacts') pauseArtifactMedia();
  if (dock !== 'none') surface.lastDock = dock;
  surface.dock = dock;
  if (dock === 'none') {
    setDockFullscreen(false);
    sidebarDockOverride = null;
  } else {
    syncOpenDockTabsFor(dock);
  }
  const nextOpen = dock !== 'none';
  if (wasOpen && !nextOpen) hideBrowserView();
  if (!wasOpen && nextOpen && rightDockEl) rightDockEl.classList.add('dock-animate-in');
  if (!nextOpen && rightDockEl) rightDockEl.classList.remove('dock-animate-in');
  renderDock();
  if (dock === 'launcher') {
    void refreshArtifactBaseline();
    window.requestAnimationFrame(() => dockLauncherInputEl?.focus());
  }
  if (wasOpen !== nextOpen && rightDockEl) {
    const seq = ++browserBoundsSeq;
    if (dockSlideTimer !== null) window.clearTimeout(dockSlideTimer);
    dockSlideTimer = window.setTimeout(() => {
      dockSlideTimer = null;
      rightDockEl?.classList.remove('dock-animate-in');
      if (seq === browserBoundsSeq) scheduleBrowserBounds();
    }, 240);
  }
}

function renderDock(): void {
  renderPluginDock();
  const open = surface.dock !== 'none';
  if (rightDockEl) {
    rightDockEl.hidden = !open;
    rightDockEl.classList.toggle('is-open', open);
    rightDockEl.dataset.kind = surface.dock;
  }
  if (dockResizerEl) dockResizerEl.hidden = !open;
  if (dockLauncherEl) dockLauncherEl.hidden = surface.dock !== 'launcher';
  if (browserPanelEl) browserPanelEl.hidden = surface.dock !== 'browser';
  if (artifactPaneEl) artifactPaneEl.hidden = surface.dock !== 'artifacts';
  for (const node of pluginDockNodes) node.panel.hidden = surface.dock !== node.key;
  renderPanelDock();
  if (surface.dock === 'launcher') renderDockLauncher();
  renderDockTabs();
  renderRightDockToggle();
  renderArtifactFullscreenButton();
  recomputeSidebarLayout();
  scheduleBrowserBounds();
}

function renderPanelDock(): void {
  panelDock?.show(surface.dock, {
    workspace: state.workspace,
    sessionId: state.sessionId,
    restricted: Boolean(state.workspaceTrust?.state === 'restricted' && state.workspaceTrust.engineRestricted),
  });
}

/**
 * Rebuilds plugin dock panels from the currently active contributions. A removed or revoked plugin
 * cannot leave a live panel behind: its tab is pruned and a stale selection falls back cleanly.
 */
function renderPluginDock(): void {
  if (!pluginDockPanelsEl) return;
  for (const node of pluginDockNodes) node.panel.remove();
  pluginDockNodes = [];
  for (const tab of dockTabs(state.plugins)) {
    const panel = el('div', 'plugin-dock-panel');
    panel.hidden = surface.dock !== tab.key;
    panel.append(pluginDockPanel(tab.pluginId, tab.title, tab.blocks));
    pluginDockPanelsEl.append(panel);
    pluginDockNodes.push({ key: tab.key, title: tab.title, panel });
  }
  const liveKeys = new Set(pluginDockNodes.map((node) => node.key));
  surface.openDockTabs = surface.openDockTabs.filter((tab) => tab.kind !== 'plugin' || liveKeys.has(tab.key));
  if (isPluginDockKey(surface.dock) && !liveKeys.has(surface.dock)) {
    if (surface.lastDock === surface.dock) surface.lastDock = null;
    surface.dock = surface.openDockTabs.length > 0 ? 'launcher' : 'none';
    if (rightDockEl) rightDockEl.hidden = surface.dock === 'none';
  }
}

function pluginDockPanel(pluginId: string, title: string, blocks: Array<{ type: string; text?: string; items?: Array<{ label: string; value: string }>; columns?: string[]; rows?: string[][] }>): HTMLElement {
  const root = el('div', 'plugin-dock');
  const head = el('div', 'plugin-dock-head');
  head.append(el('span', 'plugin-dock-title', title));
  head.append(el('span', 'plugin-dock-source', pluginId));
  root.append(head);
  const body = el('div', 'plugin-dock-body');
  for (const block of blocks) {
    if (block.type === 'divider') {
      body.append(el('div', 'plugin-dock-divider'));
      continue;
    }
    if (block.type === 'text' && typeof block.text === 'string') {
      body.append(el('div', 'plugin-dock-text', block.text));
      continue;
    }
    if (block.type === 'key_values' && Array.isArray(block.items)) {
      const list = el('dl', 'plugin-dock-kv');
      for (const item of block.items) {
        list.append(el('dt', undefined, item.label));
        list.append(el('dd', undefined, item.value));
      }
      body.append(list);
      continue;
    }
    if (block.type === 'table' && Array.isArray(block.columns) && Array.isArray(block.rows)) {
      const table = el('table', 'plugin-dock-table');
      const headRow = el('tr');
      for (const column of block.columns) headRow.append(el('th', undefined, column));
      table.append(headRow);
      for (const row of block.rows) {
        const tr = el('tr');
        for (const cell of row) tr.append(el('td', undefined, cell));
        table.append(tr);
      }
      body.append(table);
    }
  }
  root.append(body);
  return root;
}

function artifactHasRichPreview(entry: ArtifactEntry): boolean {
  return artifactIsHtml(entry) || artifactIsMarkdown(entry) || artifactExtension(entry.name) === '.svg';
}

function dockTabLabel(entry: DockTabEntry): { iconName: keyof typeof ICONS; label: string; title: string; runningDot: boolean } {
  if (entry.kind === 'browser') {
    const running = Boolean(state.browserStatus?.running);
    const rawUrl = state.browserStatus?.url;
    let host = '';
    if (rawUrl && rawUrl !== 'about:blank') {
      try { host = new URL(rawUrl).hostname.replace(/^www\./, ''); } catch { host = ''; }
    }
    return {
      iconName: 'globe',
      label: host || 'Browser',
      title: rawUrl && rawUrl !== 'about:blank' ? `Browser · ${rawUrl}` : 'Embedded browser',
      runningDot: running,
    };
  }
  if (entry.kind === 'changes' || entry.kind === 'files') {
    return entry.kind === 'changes'
      ? { iconName: 'changes', label: 'Changes', title: 'Changes in this folder', runningDot: false }
      : { iconName: 'folder', label: 'Files', title: 'Files in this folder', runningDot: false };
  }
  if (entry.kind === 'terminal') {
    const position = terminalIds(surface).indexOf(entry.id) + 1;
    return { iconName: 'terminal', label: position > 1 ? `Terminal ${position}` : 'Terminal', title: 'Terminal', runningDot: false };
  }
  if (entry.kind === 'plugin') {
    const plugin = pluginDockNodes.find((node) => node.key === entry.key);
    const title = plugin?.title ?? 'Plugin';
    return { iconName: 'plugins', label: title, title, runningDot: false };
  }
  const found = currentArtifacts().find((item) => item.path === entry.path)
    ?? state.artifacts.find((item) => item.path === entry.path);
  const name = found?.name ?? baseName(entry.path);
  const isMedia = found ? (artifactIsImage(found) || artifactIsVideo(found)) : /\.(png|jpe?g|gif|webp|svg|mp4|webm|mov)$/i.test(name);
  return {
    iconName: isMedia ? 'image' : 'file',
    label: name,
    title: entry.path,
    runningDot: false,
  };
}

/** Paints the Agy-style single-row 44px tab strip (`[tab 1] [tab 2] [+] ... [actions] [⛶] [◨]`). */
function renderDockTabs(): void {
  const artifactsOpen = surface.dock === 'artifacts';
  const entry = artifactsOpen ? activeArtifact() : null;
  if (artifactsOpen && entry) {
    surface.openDockTabs = ensureDockTab(surface.openDockTabs, { kind: 'artifact', path: entry.path });
  }
  const activeEntry = activeDockTabEntry();

  if (dockTabStripEl) {
    const tabRenderData = surface.openDockTabs.map((tab) => ({
      tab,
      info: dockTabLabel(tab),
      isActive: Boolean(activeEntry && sameDockTab(activeEntry, tab)),
    }));
    const tabsKey = `${surface.dock === 'launcher' ? 'L' : 'T'}|${tabRenderData.map((d) => `${dockEntryId(d.tab)}:${d.info.label}:${d.info.runningDot ? 1 : 0}:${d.isActive ? 1 : 0}`).join('|')}`;
    if (tabsKey !== lastDockTabsKey) {
      lastDockTabsKey = tabsKey;
      dockTabStripEl.replaceChildren();
      for (const { tab, info, isActive } of tabRenderData) {
        const item = el('div', `dock-tab${isActive ? ' active' : ''}`);
        item.setAttribute('role', 'tab');
        item.setAttribute('aria-selected', String(isActive));

        const trigger = el('button', 'dock-tab-trigger') as HTMLButtonElement;
        trigger.type = 'button';
        trigger.title = info.title;
        const ic = el('span', 'dock-tab-icon');
        ic.append(icon(info.iconName));
        trigger.append(ic, el('span', 'dock-tab-label', info.label));
        if (info.runningDot) trigger.append(el('span', 'dock-tab-dot running'));
        trigger.onclick = () => activateDockTabEntry(tab);

        const close = el('button', 'dock-tab-close') as HTMLButtonElement;
        close.type = 'button';
        close.title = `Close ${info.label}`;
        close.setAttribute('aria-label', `Close ${info.label}`);
        close.append(icon('x'));
        close.onclick = (event) => {
          event.stopPropagation();
          closeDockTab(tab);
        };

        item.append(trigger, close);
        dockTabStripEl.append(item);
        if (isActive) item.scrollIntoView({ block: 'nearest', inline: 'nearest' });
      }

      const addBtn = el('button', `dock-new-tab-btn${surface.dock === 'launcher' ? ' active' : ''}`) as HTMLButtonElement;
      addBtn.type = 'button';
      addBtn.dataset.role = 'dock-new-tab';
      addBtn.title = 'New tab';
      addBtn.setAttribute('aria-label', 'New side panel tab');
      addBtn.append(icon('plus'));
      addBtn.onclick = () => openLauncherTab();
      dockTabStripEl.append(addBtn);
    }
  }

  if (dockHeaderActionsEl) {
    const renderers = artifactsOpen && entry ? artifactRenderers(state.plugins, entry.name) : [];
    const entryIsImage = Boolean(entry && artifactIsImage(entry));
    const actionsKey = surface.dock === 'none'
      ? 'hidden'
      : `${surface.dock}|${entry?.path ?? ''}|${entryIsImage ? 1 : 0}|${surface.artifactSource ? 1 : 0}|${renderers.map((r) => `${r.pluginId}:${r.pageId}:${r.title}`).join(',')}`;
    if (actionsKey !== lastDockActionsKey) {
      lastDockActionsKey = actionsKey;
      dockHeaderActionsEl.replaceChildren();
      artifactFullscreenEl = null;
      if (surface.dock === 'none') {
        dockHeaderActionsEl.hidden = true;
      } else {
        dockHeaderActionsEl.hidden = false;
        if (artifactsOpen && entry) {
          for (const renderer of renderers) {
            const open = el('button', 'dock-action-pill', renderer.title) as HTMLButtonElement;
            open.type = 'button';
            open.title = `Open ${entry.name} in ${renderer.title}`;
            open.onclick = () => void openPluginPage(renderer.pluginId, renderer.pageId, renderer.title, entry.path);
            dockHeaderActionsEl.append(open);
          }
          if (artifactHasRichPreview(entry) && artifactSupportsSource(entry)) {
            const toggle = el('button', 'dock-action-pill', surface.artifactSource ? 'Preview' : 'Source') as HTMLButtonElement;
            toggle.type = 'button';
            toggle.title = surface.artifactSource ? 'Show rendered preview' : 'View raw source';
            toggle.onclick = () => {
              surface.artifactSource = !surface.artifactSource;
              renderArtifactPanel();
            };
            dockHeaderActionsEl.append(toggle);
          }
          const copy = el('button', 'artifact-icon-btn') as HTMLButtonElement;
          copy.type = 'button';
          if (entryIsImage && !surface.artifactSource) {
            copy.title = 'Copy image';
            copy.setAttribute('aria-label', 'Copy image');
            copy.append(icon('copy'));
            copy.onclick = async () => {
              const ok = await copyImageAsset({
                src: artifactUrl(entry.path, artifactVersion(entry)),
                name: entry.name,
                size: entry.size,
                workspace: state.workspace,
                relativePath: entry.path,
                imgEl: activeArtifactImageViewer?.img ?? null,
              }, imageViewerCallbacks(false));
              if (ok) {
                copy.replaceChildren(icon('check'));
                window.setTimeout(() => {
                  if (copy.isConnected) copy.replaceChildren(icon('copy'));
                }, 1200);
              }
            };
          } else {
            copy.title = 'Copy file path';
            copy.setAttribute('aria-label', 'Copy file path');
            copy.append(icon('copy'));
            copy.onclick = async () => {
              const copied = await window.coreai.copyPath(state.workspace as string, entry.path);
              if (copied) {
                copy.replaceChildren(icon('check'));
                toast('Path copied');
                window.setTimeout(() => {
                  if (copy.isConnected) copy.replaceChildren(icon('copy'));
                }, 1200);
              } else {
                toast('Could not copy the path', 'error');
              }
            };
          }
          const save = el('button', 'artifact-icon-btn') as HTMLButtonElement;
          save.type = 'button';
          save.title = entryIsImage ? 'Save image as…' : 'Save file as…';
          save.setAttribute('aria-label', entryIsImage ? 'Save image as…' : 'Save file as…');
          save.append(icon('download'));
          save.onclick = async () => {
            const result = await window.coreai.saveFile({
              workspace: state.workspace as string,
              relativePath: entry.path,
              defaultName: entry.name,
            });
            if (result.ok) toast('File saved');
            else if (!result.canceled) toast(result.error ? `Could not save file: ${result.error}` : 'Could not save file', 'error');
          };
          const reveal = el('button', 'artifact-icon-btn') as HTMLButtonElement;
          reveal.type = 'button';
          reveal.title = 'Reveal in folder';
          reveal.setAttribute('aria-label', 'Reveal in folder');
          reveal.append(icon('folder'));
          reveal.onclick = () => window.coreai.revealPath(state.workspace as string, entry.path);
          dockHeaderActionsEl.append(copy, save, reveal);
        }
        const maximize = el('button', 'artifact-icon-btn') as HTMLButtonElement;
        maximize.type = 'button';
        artifactFullscreenEl = maximize;
        maximize.onclick = () => toggleDockFullscreen();
        renderArtifactFullscreenButton();
        dockHeaderActionsEl.append(maximize);
      }
    }
  }
}

function toggleArtifactsDock(): void {
  if (surface.dock === 'artifacts') {
    surface.artifactDismissedForTurn = true;
    setRightDock('none');
    return;
  }
  surface.artifactUnread = false;
  setRightDock('artifacts');
  void refreshArtifactBaseline();
  renderSessionItems();
}

function renderArtifactsToggle(): void {
  renderRightDockToggle();
}

function renderBrowserToggle(_running: boolean): void {
  renderRightDockToggle();
}

// --- artifacts pane (gallery + preview/source) ------------------------------------------------

/** The blank +New window has no session to scope to, so it always shows the workspace list. */
function artifactScope(): ArtifactScope {
  return state.sessionId && surface.artifactScope === 'session' ? 'session' : 'workspace';
}

function currentArtifacts(): ArtifactEntry[] {
  if (artifactScope() === 'workspace') return state.artifacts;
  return sessionArtifacts.get(state.sessionId as string) ?? [];
}

/** Live entries the scan did not return and the workspace no longer has: deleted or moved on disk. */
async function goneArtifactPaths(workspace: string, candidates: string[]): Promise<Set<string>> {
  if (!candidates.length) return new Set();
  try {
    const alive = new Set(await window.coreai.existingArtifacts(workspace, candidates));
    return new Set(candidates.filter((path) => !alive.has(path)));
  } catch {
    return new Set();
  }
}

function isInternalTaskArtifact(filePath: string): boolean {
  const normalized = filePath.replace(/\\/g, '/').replace(/^\/+/, '');
  return /^(?:\.core-ai\/)?tasks\/[^/]+\.output$/i.test(normalized);
}

function artifactEntriesFrom(listed: any): ArtifactEntry[] {
  const files: any[] = listed?.files ?? [];
  return files.map((file) => ({
    path: String(file.path ?? ''),
    name: String(file.name ?? baseName(String(file.path ?? ''))),
    kind: typeof file.kind === 'string' ? file.kind : 'file',
    size: Number(file.size ?? 0),
    contentType: null,
    createdAt: typeof file.createdAt === 'string' ? file.createdAt : null,
    tool: null,
  })).filter((entry) => entry.path && !isInternalTaskArtifact(entry.path));
}

function buildArtifactPane(): HTMLElement {
  const pane = el('div', 'artifact-panel');
  artifactPaneEl = pane;
  artifactBodyEl = el('div', 'artifact-preview');
  pane.append(artifactBodyEl);
  renderArtifactPanel();
  return pane;
}

function findArtifactByPath(path: string): ArtifactEntry | null {
  const scoped = currentArtifacts().find((entry) => entry.path === path);
  if (scoped) return scoped;
  return state.artifacts.find((entry) => entry.path === path) ?? null;
}

function activeArtifact(): ArtifactEntry | null {
  const entries = currentArtifacts();
  if (!surface.activeArtifactPath) return entries[0] ?? null;
  return findArtifactByPath(surface.activeArtifactPath) ?? entries[0] ?? null;
}

function artifactUrl(relativePath: string, version?: string | null): string {
  const encoded = relativePath.split('/').map((segment) => encodeURIComponent(segment)).join('/');
  const url = `${state.artifactBase ?? ''}/${encoded}`;
  return version ? `${url}?v=${encodeURIComponent(version)}` : url;
}

/**
 * Cache key for an artifact's bytes. A file rewritten under the same path (the agent re-renders a
 * poster and submits it again) keeps its URL, so without this the `<img>` is served from Chromium's
 * image cache and the pane keeps showing the previous render.
 */
function artifactVersion(entry: ArtifactEntry): string {
  return `${entry.size}-${entry.createdAt ?? ''}`;
}

function renderArtifactPanel(): void {
  if (!artifactPaneEl) return;
  renderDockTabs();
  renderArtifactBody();
  if (surface.dock === 'launcher') renderDockLauncher();
}

function renderArtifactBody(): void {
  if (!artifactBodyEl) return;
  activeArtifactImageViewer?.destroy();
  activeArtifactImageViewer = null;
  artifactBodyEl.classList.remove('is-image-preview');
  const seq = ++artifactBodySeq;
  artifactBodyEl.replaceChildren();
  const entry = activeArtifact();
  if (!entry) {
    const empty = el('div', 'artifact-empty');
    const badge = el('div', 'artifact-empty-icon');
    badge.append(icon('artifacts'));
    empty.append(
      badge,
      el('div', 'artifact-empty-title', artifactScope() === 'session' ? 'No artifacts in this chat' : 'No artifacts yet'),
      el('div', 'artifact-empty-sub', 'Generated images, documents, HTML previews, and workspace outputs appear here automatically.'),
    );
    const emptyActions = el('div', 'artifact-empty-actions');
    if (artifactScope() === 'session' && state.artifacts.length > 0) {
      const showAll = el('button', 'btn small', `Show all workspace (${state.artifacts.length})`) as HTMLButtonElement;
      showAll.type = 'button';
      showAll.onclick = () => {
        surface.artifactScope = 'workspace';
        renderArtifactPanel();
      };
      emptyActions.append(showAll);
    }
    const openBrowser = el('button', 'btn small', 'Open Browser') as HTMLButtonElement;
    openBrowser.type = 'button';
    openBrowser.onclick = () => setRightDock('browser');
    emptyActions.append(openBrowser);
    empty.append(emptyActions);
    artifactBodyEl.append(empty);
    return;
  }
  const url = artifactUrl(entry.path, artifactVersion(entry));
  if (surface.artifactSource) {
    if (!artifactSupportsSource(entry)) {
      artifactBodyEl.append(el('div', 'notice', 'Source not available for this file type.'));
      return;
    }
    void renderArtifactSourceText(url, artifactIsJson(entry) ? 'json' : 'text', seq);
    return;
  }
  // Format dispatch mirrors the server ArtifactDrawer: json / image / video / html / markdown / pdf / text.
  if (artifactIsJson(entry)) { void renderArtifactSourceText(url, 'json', seq); return; }
  if (artifactIsImage(entry)) {
    artifactBodyEl.classList.add('is-image-preview');
    const asset: ImageAsset = {
      src: url,
      name: entry.name,
      size: entry.size,
      workspace: state.workspace,
      relativePath: entry.path,
    };
    const viewer = createImageViewer({
      asset,
      callbacks: imageViewerCallbacks(false),
      variant: 'panel',
      onError: () => {
        if (seq === artifactBodySeq && artifactBodyEl) {
          activeArtifactImageViewer?.destroy();
          activeArtifactImageViewer = null;
          artifactBodyEl.classList.remove('is-image-preview');
          artifactBodyEl.replaceChildren(artifactUnavailable(entry));
        }
      },
      onExpand: () => openImageLightbox(asset, imageViewerCallbacks(false)),
    });
    activeArtifactImageViewer = viewer;
    artifactBodyEl.append(viewer.root);
    return;
  }
  if (artifactIsVideo(entry)) {
    const video = el('video', 'artifact-video') as HTMLVideoElement;
    video.src = url;
    video.controls = true;
    video.preload = 'metadata';
    video.onerror = () => {
      if (seq === artifactBodySeq && video.isConnected) artifactBodyEl?.replaceChildren(artifactUnavailable(entry));
    };
    artifactBodyEl.append(video);
    return;
  }
  if (artifactIsHtml(entry)) { void renderArtifactFrame(entry, url, 'allow-scripts', seq); return; }
  if (artifactIsMarkdown(entry)) { void renderArtifactMarkdown(url, seq); return; }
  if (artifactIsPdf(entry)) { void renderArtifactFrame(entry, url, null, seq); return; }
  if (artifactSupportsSource(entry)) { void renderArtifactSourceText(url, 'text', seq); return; }
  artifactBodyEl.append(el('div', 'notice', 'Preview not available for this file type.'));
}

/**
 * A sandbox value of null omits the attribute (the PDF viewer refuses to run inside a sandbox). The
 * HEAD preflight catches a file deleted after it was listed: an iframe would otherwise render the
 * protocol's "not found" body as if it were the artifact.
 */
async function renderArtifactFrame(entry: ArtifactEntry, url: string, sandbox: string | null, seq: number): Promise<void> {
  const target = artifactBodyEl;
  if (!target) return;
  let ok = false;
  try {
    ok = (await fetch(url, { method: 'HEAD' })).ok;
  } catch {
    ok = false;
  }
  if (seq !== artifactBodySeq || target !== artifactBodyEl) return;
  target.replaceChildren(ok ? artifactFrame(url, sandbox) : artifactUnavailable(entry));
}

function artifactFrame(url: string, sandbox: string | null): HTMLIFrameElement {
  const frame = el('iframe', 'artifact-frame') as HTMLIFrameElement;
  if (sandbox !== null) frame.setAttribute('sandbox', sandbox);
  frame.src = url;
  return frame;
}

/** A preview whose bytes cannot be loaded must not leave a broken element or an error body behind. */
function artifactUnavailable(entry: ArtifactEntry): HTMLElement {
  const notice = el('div', 'notice error');
  notice.append(el('div', undefined, `${entry.name} could not be loaded — it may have been deleted or moved.`));
  const refresh = el('button', 'btn small', 'Refresh');
  refresh.onclick = () => void refreshArtifactBaseline();
  notice.append(refresh);
  return notice;
}

/** The protocol answers 404 for an artifact that was deleted after it was listed. */
async function readArtifactText(url: string): Promise<string> {
  const response = await fetch(url);
  if (!response.ok) {
    throw new Error(response.status === 404 ? 'the file is no longer in the workspace' : `HTTP ${response.status}`);
  }
  return response.text();
}

async function renderArtifactSourceText(url: string, mode: 'json' | 'text', seq: number): Promise<void> {
  const target = artifactBodyEl;
  if (!target) return;
  target.replaceChildren(el('div', 'notice', 'Loading…'));
  try {
    const text = await readArtifactText(url);
    if (seq !== artifactBodySeq || target !== artifactBodyEl) return;
    let body = text;
    if (mode === 'json') {
      try { body = JSON.stringify(JSON.parse(text), null, 2); } catch { body = text; }
    }
    target.replaceChildren(el('pre', 'artifact-source', body));
  } catch (error) {
    if (seq !== artifactBodySeq || target !== artifactBodyEl) return;
    target.replaceChildren(el('div', 'notice error', `Unable to read artifact: ${(error as Error).message}`));
  }
}

async function renderArtifactMarkdown(url: string, seq: number): Promise<void> {
  const target = artifactBodyEl;
  if (!target) return;
  try {
    const text = await readArtifactText(url);
    if (seq !== artifactBodySeq || target !== artifactBodyEl) return;
    const container = el('div', 'artifact-markdown md-body');
    target.replaceChildren(container);
    renderMarkdownInto(container, text);
  } catch (error) {
    if (seq !== artifactBodySeq || target !== artifactBodyEl) return;
    target.replaceChildren(el('div', 'notice error', `Unable to read artifact: ${(error as Error).message}`));
  }
}

const ARTIFACT_TEXT_EXT = /\.(html?|css|js|jsx|ts|tsx|mjs|json|md|markdown|txt|xml|svg|py|java|kt|go|rb|rs|sh|bash|yaml|yml|toml|csv|tsv|sql|conf|ini|log)$/i;

function artifactExtension(name: string): string {
  const dot = name.lastIndexOf('.');
  return dot >= 0 ? name.slice(dot).toLowerCase() : '';
}

function artifactIsImage(entry: ArtifactEntry): boolean {
  return artifactContentType(entry).startsWith('image/') || /^\.(png|jpe?g|gif|webp|svg|bmp|ico)$/.test(artifactExtension(entry.name));
}

function artifactIsVideo(entry: ArtifactEntry): boolean {
  return artifactContentType(entry).startsWith('video/') || /^\.(mp4|webm|ogv|mov|m4v)$/.test(artifactExtension(entry.name));
}

function artifactIsHtml(entry: ArtifactEntry): boolean {
  return artifactContentType(entry) === 'text/html' || /^\.html?$/.test(artifactExtension(entry.name));
}

function artifactIsMarkdown(entry: ArtifactEntry): boolean {
  return artifactContentType(entry) === 'text/markdown' || /^\.(md|markdown)$/.test(artifactExtension(entry.name));
}

function artifactIsPdf(entry: ArtifactEntry): boolean {
  return artifactContentType(entry) === 'application/pdf' || artifactExtension(entry.name) === '.pdf';
}

function artifactIsJson(entry: ArtifactEntry): boolean {
  return artifactContentType(entry).includes('json') || artifactExtension(entry.name) === '.json';
}

/** A file whose bytes are readable text — the only files with a Source view (mirrors ArtifactDrawer). */
function artifactSupportsSource(entry: ArtifactEntry): boolean {
  const type = artifactContentType(entry);
  if (type.startsWith('text/')) return true;
  if (type.includes('json') || type.includes('xml') || type.includes('javascript') || type.includes('yaml')) return true;
  return ARTIFACT_TEXT_EXT.test(entry.name);
}

function artifactEntryFromPath(path: string): ArtifactEntry {
  const name = baseName(path);
  const lower = name.toLowerCase();
  const kind = /\.(png|jpe?g|gif|webp|bmp|svg)$/.test(lower) ? 'image'
    : /\.(mp4|webm|mov)$/.test(lower) ? 'video' : 'file';
  return { path, name, kind, size: 0, contentType: null, createdAt: null, tool: null };
}

/** Opens the artifacts dock on one entry, adding it to the visible gallery when it is not there yet. */
function openArtifactInDock(entry: ArtifactEntry): void {
  const entries = currentArtifacts();
  if (!entries.some((item) => item.path === entry.path)) {
    if (artifactScope() === 'workspace') {
      state.artifacts = [entry, ...entries];
    } else if (state.sessionId) {
      sessionArtifacts.set(state.sessionId, [entry, ...entries]);
    }
  }
  surface.activeArtifactPath = entry.path;
  surface.artifactSource = false;
  surface.artifactUnread = false;
  surface.openDockTabs = ensureDockTab(surface.openDockTabs, { kind: 'artifact', path: entry.path });
  setRightDock('artifacts');
  renderArtifactPanel();
  renderSessionItems();
  renderRightDockToggle();
}

/**
 * A generated-media `artifact` custom event. The file list is workspace-wide, but the session that
 * produced the entry owns the selection and the unread marker: a background session must never
 * change what the visible pane shows.
 */
function applyArtifactEvent(view: SessionView, event: any): void {
  const parsed = parseArtifactCustomData(event.data);
  if (!parsed) return;
  const entry: ArtifactEntry = parsed;
  state.artifacts = [entry, ...state.artifacts.filter((item) => item.path !== entry.path)];
  if (view.sessionId) {
    const owned = sessionArtifacts.get(view.sessionId) ?? [];
    sessionArtifacts.set(view.sessionId, [entry, ...owned.filter((item) => item.path !== entry.path)]);
  }
  if (typeof event.callId === 'string' && event.callId) artifactByCallId.set(event.callId, entry);
  if (view.backend === 'local') {
    if (view.streaming || view.status === 'running') {
      const current = ensureStreaming(view);
      current.artifacts = dedupeInlineArtifacts([...current.artifacts, entry]);
      syncBubbleArtifacts(current.bubble, current.artifacts);
      scrollTranscript(view);
    } else {
      const orphanStrip = el('div', 'turn-artifacts orphan');
      orphanStrip.append(buildInlineArtifactItem(entry));
      view.transcript.append(orphanStrip);
      scrollTranscript(view);
    }
  }
  const owner = surfaces.get(view.sessionId);
  owner.activeArtifactPath = entry.path;
  owner.artifactSource = false;
  if (view !== mountedView) {
    owner.artifactUnread = true;
    renderSessionItems();
    return;
  }
  hydrateArtifactReferences(view);
  renderArtifactPanel();
  if (surface.dock === 'none' && !surface.artifactDismissedForTurn) {
    setRightDock('artifacts');
  } else if (surface.dock !== 'artifacts') {
    surface.artifactUnread = true;
    renderArtifactsToggle();
    renderDockTabs();
    renderSessionItems();
  }
}

async function refreshArtifactBase(): Promise<void> {
  if (!state.workspace) { state.artifactBase = null; return; }
  try {
    const result = await window.coreai.artifactBase(state.workspace);
    state.artifactBase = result?.baseUrl ?? null;
  } catch {
    state.artifactBase = null;
  }
}

/** Identity of the visible list; a refresh that changes nothing must not re-render (it reloads previews). */
function artifactListSignature(): string {
  return currentArtifacts().map((entry) => `${entry.path}\u0000${entry.size}\u0000${entry.createdAt}`).join('\u0001');
}

/** Baseline for the panel: realtime events are live-only, so a reopened panel re-reads the scan. */
async function refreshArtifactBaseline(): Promise<void> {
  const token = ++artifactRefreshToken;
  const sessionId = state.sessionId;
  if (!state.workspace) {
    state.artifacts = [];
    sessionArtifacts.clear();
    renderArtifactPanel();
    return;
  }
  const workspace = state.workspace;
  const before = artifactListSignature();
  // Every path the panel already knows, from both lists: a scan that brings in an entry neither
  // list had is a new artifact this window only learns about now (its live event never arrived).
  const known = new Set([...state.artifacts, ...(sessionId ? sessionArtifacts.get(sessionId) ?? [] : [])]
    .map((entry) => entry.path));
  const [workspaceList, sessionList] = await Promise.all([
    call('artifacts/list', { limit: 200 }),
    sessionId ? call('artifacts/list', { limit: 200, sessionId }) : Promise.resolve(null),
  ]);
  if (token !== artifactRefreshToken || workspace !== state.workspace) return;
  if (workspaceList) {
    const baseline = artifactEntriesFrom(workspaceList);
    const gone = await goneArtifactPaths(workspace, unscannedArtifactPaths(state.artifacts, baseline));
    if (token !== artifactRefreshToken || workspace !== state.workspace) return;
    state.artifacts = mergeArtifactEntries(state.artifacts, baseline, gone);
  }
  if (sessionId && sessionList) {
    const baseline = artifactEntriesFrom(sessionList);
    const existing = sessionArtifacts.get(sessionId) ?? [];
    const gone = await goneArtifactPaths(workspace, unscannedArtifactPaths(existing, baseline));
    if (token !== artifactRefreshToken || workspace !== state.workspace) return;
    sessionArtifacts.set(sessionId, mergeArtifactEntries(existing, baseline, gone));
  }
  if (sessionId === state.sessionId) {
    const entries = currentArtifacts();
    const alivePaths = new Set([
      ...state.artifacts.map((entry) => entry.path),
      ...(sessionId ? (sessionArtifacts.get(sessionId) ?? []).map((entry) => entry.path) : []),
    ]);
    const prevTabCount = surface.openDockTabs.length;
    surface.openDockTabs = surface.openDockTabs.filter((tab) => tab.kind !== 'artifact' || alivePaths.has(tab.path));
    // Selecting a newly scanned artifact is what the live path does. Without it a refresh leaves
    // the preview on the old file and, once the gallery row overflows, the new entry sits off
    // screen — the pane looks like it ignored the submission.
    const added = entries.find((entry) => !known.has(entry.path));
    if (added) surface.activeArtifactPath = added.path;
    // A deleted artifact must not stay the panel's selection: the preview would keep asking for its bytes.
    const selection = surface.activeArtifactPath;
    if (selection && !alivePaths.has(selection)) {
      surface.activeArtifactPath = null;
      if (surface.dock === 'artifacts' && surface.openDockTabs.length === 0 && entries.length === 0) {
        setRightDock('launcher');
      }
    }
    if (!surface.activeArtifactPath && entries.length) {
      surface.activeArtifactPath = entries[0].path;
    }
    if (surface.openDockTabs.length !== prevTabCount) renderDockTabs();
    if (mountedView) hydrateArtifactReferences(mountedView);
  }
  if (artifactListSignature() !== before) renderArtifactPanel();
}

function buildInlineImageCard(entry: ArtifactEntry): HTMLElement {
  const card = el('div', 'chat-artifact-card is-image');
  card.dataset.artifactPath = entry.path;
  const url = artifactUrl(entry.path, artifactVersion(entry));
  const media = el('div', 'chat-artifact-media');
  const img = el('img', 'chat-artifact-img') as HTMLImageElement;
  img.src = url;
  img.alt = entry.name;
  img.loading = 'lazy';
  img.dataset.artifactPath = entry.path;
  img.dataset.imageName = entry.name;
  img.dataset.imageSize = String(entry.size || 0);

  const assetOf = (): ImageAsset => ({
    src: img.currentSrc || url,
    name: entry.name,
    size: entry.size,
    workspace: state.workspace,
    relativePath: entry.path,
    imgEl: img,
  });

  img.title = `${entry.name} — Click to zoom · Right-click for options`;
  img.onclick = () => openImageLightbox(assetOf(), imageViewerCallbacks(true));
  img.onerror = () => {
    if (!card.isConnected) return;
    const unavailable = el('button', 'chat-artifact-chip is-unavailable') as HTMLButtonElement;
    unavailable.type = 'button';
    unavailable.title = `${entry.path} (file moved or deleted)`;
    unavailable.append(icon('image'), el('span', 'chat-artifact-name', entry.name), el('span', 'chat-artifact-meta', 'File unavailable'));
    unavailable.onclick = () => void refreshArtifactBaseline();
    card.replaceWith(unavailable);
  };
  media.append(img);

  const foot = el('div', 'chat-artifact-foot');
  const labelWrap = el('div', 'chat-artifact-label');
  const nameEl = el('span', 'chat-artifact-name', entry.name);
  nameEl.title = entry.path;
  labelWrap.append(icon('image'), nameEl);
  if (entry.size > 0) labelWrap.append(el('span', 'chat-artifact-meta', fmtBytes(entry.size)));

  const actions = el('div', 'chat-artifact-actions');
  const zoomBtn = el('button', 'chat-artifact-btn') as HTMLButtonElement;
  zoomBtn.type = 'button';
  zoomBtn.title = 'Zoom / View full size';
  zoomBtn.setAttribute('aria-label', 'Zoom image');
  zoomBtn.append(icon('maximize'));
  zoomBtn.onclick = (event) => {
    event.stopPropagation();
    openImageLightbox(assetOf(), imageViewerCallbacks(true));
  };

  const copyBtn = el('button', 'chat-artifact-btn') as HTMLButtonElement;
  copyBtn.type = 'button';
  copyBtn.title = 'Copy image';
  copyBtn.setAttribute('aria-label', 'Copy image');
  copyBtn.append(icon('copy'));
  copyBtn.onclick = async (event) => {
    event.stopPropagation();
    const ok = await copyImageAsset(assetOf(), imageViewerCallbacks(true));
    if (ok && copyBtn.isConnected) {
      copyBtn.replaceChildren(icon('check'));
      copyBtn.classList.add('copied');
      window.setTimeout(() => {
        if (copyBtn.isConnected) {
          copyBtn.replaceChildren(icon('copy'));
          copyBtn.classList.remove('copied');
        }
      }, 1200);
    }
  };

  const saveBtn = el('button', 'chat-artifact-btn') as HTMLButtonElement;
  saveBtn.type = 'button';
  saveBtn.title = 'Save image as…';
  saveBtn.setAttribute('aria-label', 'Save image as…');
  saveBtn.append(icon('download'));
  saveBtn.onclick = (event) => {
    event.stopPropagation();
    void saveImageAsset(assetOf(), imageViewerCallbacks(true));
  };

  const dockBtn = el('button', 'chat-artifact-btn') as HTMLButtonElement;
  dockBtn.type = 'button';
  dockBtn.title = 'Open in side panel';
  dockBtn.setAttribute('aria-label', 'Open in side panel');
  dockBtn.append(icon('panel-right'));
  dockBtn.onclick = (event) => {
    event.stopPropagation();
    openArtifactInDock(findArtifactByPath(entry.path) ?? entry);
  };

  actions.append(zoomBtn, copyBtn, saveBtn, dockBtn);
  foot.append(labelWrap, actions);
  card.append(media, foot);
  return card;
}

function buildInlineArtifactItem(entry: ArtifactEntry): HTMLElement {
  if (isPreviewableImageArtifact(entry.name, entry.contentType)) {
    return buildInlineImageCard(entry);
  }
  if (isPreviewableVideoArtifact(entry.name, entry.contentType)) {
    const card = el('div', 'chat-artifact-card is-video');
    card.dataset.artifactPath = entry.path;
    const video = el('video', 'chat-artifact-video') as HTMLVideoElement;
    video.controls = true;
    video.preload = 'metadata';
    video.playsInline = true;
    const src = artifactUrl(entry.path, artifactVersion(entry));
    video.src = src.includes('#') ? src : `${src}#t=0.001`;
    const foot = el('div', 'chat-artifact-foot');
    const labelWrap = el('div', 'chat-artifact-label');
    const nameEl = el('span', 'chat-artifact-name', entry.name);
    nameEl.title = entry.path;
    labelWrap.append(icon('artifacts'), nameEl);
    if (entry.size > 0) labelWrap.append(el('span', 'chat-artifact-meta', fmtBytes(entry.size)));
    const actions = el('div', 'chat-artifact-actions');
    const saveBtn = el('button', 'chat-artifact-btn') as HTMLButtonElement;
    saveBtn.type = 'button';
    saveBtn.title = 'Save video as…';
    saveBtn.append(icon('download'));
    saveBtn.onclick = async () => {
      const result = await window.coreai.saveFile({
        workspace: state.workspace as string,
        relativePath: entry.path,
        defaultName: entry.name,
      });
      if (result.ok) toast('File saved');
      else if (!result.canceled) toast(result.error ? `Could not save file: ${result.error}` : 'Could not save file', 'error');
    };
    const dockBtn = el('button', 'chat-artifact-btn') as HTMLButtonElement;
    dockBtn.type = 'button';
    dockBtn.title = 'Open in side panel';
    dockBtn.append(icon('panel-right'));
    dockBtn.onclick = () => openArtifactInDock(findArtifactByPath(entry.path) ?? entry);
    actions.append(saveBtn, dockBtn);
    foot.append(labelWrap, actions);
    card.append(video, foot);
    return card;
  }
  const chip = el('button', 'chat-artifact-chip') as HTMLButtonElement;
  chip.type = 'button';
  chip.dataset.artifactPath = entry.path;
  chip.title = `${entry.path} — Open in side panel`;
  chip.append(icon('file'), el('span', 'chat-artifact-name', entry.name));
  if (entry.size > 0) chip.append(el('span', 'chat-artifact-meta', fmtBytes(entry.size)));
  chip.append(el('span', 'chat-artifact-open', 'Preview'));
  chip.onclick = () => openArtifactInDock(findArtifactByPath(entry.path) ?? entry);
  return chip;
}

/**
 * Renders the inline artifact preview strip at the bottom of an assistant bubble: combines explicit
 * `artifact` custom events from that turn with known workspace image artifacts referenced in inline
 * code or links, while skipping any path already rendered as an inline markdown `<img>`.
 */
function syncBubbleArtifacts(bubble: HTMLElement, explicitEntries: ArtifactEntry[]): void {
  explicitArtifactsByBubble.set(bubble, explicitEntries);
  if (!state.workspace || !state.artifactBase) return;
  const body = bubble.querySelector('.md-body') as HTMLElement | null;
  const renderedPaths = new Set<string>();
  if (body) {
    for (const img of Array.from(body.querySelectorAll<HTMLImageElement>('img[data-artifact-path]'))) {
      const p = img.dataset.artifactPath;
      if (p) renderedPaths.add(p);
    }
  }

  const referenced: ArtifactEntry[] = [];
  if (body) {
    for (const candidateEl of Array.from(body.querySelectorAll<HTMLElement>('[data-artifact-candidate]'))) {
      const relative = candidateEl.dataset.artifactCandidate;
      if (!relative) continue;
      const known = findArtifactByPath(relative);
      if (!known) continue;
      referenced.push(known);
      if (!candidateEl.classList.contains('artifact-ref-link')) {
        candidateEl.classList.add('artifact-ref-link');
        candidateEl.title = `${known.name} — Click to view image`;
        candidateEl.onclick = (event) => {
          event.preventDefault();
          const latest = findArtifactByPath(relative) ?? known;
          openImageLightbox({
            src: artifactUrl(latest.path, artifactVersion(latest)),
            name: latest.name,
            size: latest.size,
            workspace: state.workspace,
            relativePath: latest.path,
          }, imageViewerCallbacks(true));
        };
      }
    }
  }

  const combined = dedupeInlineArtifacts([...explicitEntries, ...referenced])
    .filter((entry) => !renderedPaths.has(entry.path));

  const existingStrip = bubble.querySelector(':scope > .turn-artifacts') as HTMLElement | null;
  if (!combined.length) {
    existingStrip?.remove();
    return;
  }
  const key = combined.map((entry) => `${entry.path}\u0000${artifactVersion(entry)}`).join('\u0001');
  if (existingStrip && existingStrip.dataset.artifactsKey === key) return;

  const strip = existingStrip ?? el('div', 'turn-artifacts');
  strip.dataset.artifactsKey = key;
  strip.replaceChildren(...combined.map((entry) => buildInlineArtifactItem(entry)));
  if (!existingStrip) {
    if (body) body.after(strip);
    else bubble.append(strip);
  }
}

/** Re-hydrates assistant bubbles after `refreshArtifactBaseline` loads registered workspace artifacts. */
function hydrateArtifactReferences(view: SessionView): void {
  if (view.backend !== 'local') return;
  for (const bubble of Array.from(view.transcript.querySelectorAll<HTMLElement>('.msg.assistant .bubble'))) {
    const explicit = explicitArtifactsByBubble.get(bubble) ?? [];
    syncBubbleArtifacts(bubble, explicit);
  }
}

/** Rewrites `<img>` links that point at workspace files to the in-app protocol so generated images render. */
function rewriteLocalImageSources(root: HTMLElement): void {
  if (!state.workspace || !state.artifactBase) return;
  for (const img of Array.from(root.querySelectorAll('img'))) {
    const src = img.getAttribute('src');
    if (!src) continue;
    const relative = workspaceRelativePath(state.workspace, decodePathRef(src));
    if (!relative) continue;
    const known = findArtifactByPath(relative);
    const name = known?.name ?? baseName(relative);
    const size = known?.size ?? 0;
    const url = artifactUrl(relative, known ? artifactVersion(known) : null);
    img.src = url;
    img.loading = 'lazy';
    img.classList.add('artifact-inline-image');
    img.dataset.artifactPath = relative;
    img.dataset.imageName = name;
    img.dataset.imageSize = String(size);
    img.title = `${name} — Click to zoom · Right-click for options`;
    const assetOf = (): ImageAsset => ({
      src: img.currentSrc || url,
      name,
      size,
      workspace: state.workspace,
      relativePath: relative,
      imgEl: img,
    });
    img.onclick = () => openImageLightbox(assetOf(), imageViewerCallbacks(true));

    if (!img.parentElement?.classList.contains('chat-md-image-wrap') && !img.closest('td, th')) {
      const wrap = el('span', 'chat-md-image-wrap');
      const actions = el('span', 'chat-md-image-actions');
      const copyBtn = el('button', 'chat-md-image-btn') as HTMLButtonElement;
      copyBtn.type = 'button';
      copyBtn.title = 'Copy image';
      copyBtn.setAttribute('aria-label', 'Copy image');
      copyBtn.append(icon('copy'));
      copyBtn.onclick = async (event) => {
        event.stopPropagation();
        const ok = await copyImageAsset(assetOf(), imageViewerCallbacks(true));
        if (ok && copyBtn.isConnected) {
          copyBtn.replaceChildren(icon('check'));
          window.setTimeout(() => {
            if (copyBtn.isConnected) copyBtn.replaceChildren(icon('copy'));
          }, 1200);
        }
      };
      const saveBtn = el('button', 'chat-md-image-btn') as HTMLButtonElement;
      saveBtn.type = 'button';
      saveBtn.title = 'Save image as…';
      saveBtn.setAttribute('aria-label', 'Save image as…');
      saveBtn.append(icon('download'));
      saveBtn.onclick = (event) => {
        event.stopPropagation();
        void saveImageAsset(assetOf(), imageViewerCallbacks(true));
      };
      const panelBtn = el('button', 'chat-md-image-btn') as HTMLButtonElement;
      panelBtn.type = 'button';
      panelBtn.title = 'Open in side panel';
      panelBtn.setAttribute('aria-label', 'Open in side panel');
      panelBtn.append(icon('panel-right'));
      panelBtn.onclick = (event) => {
        event.stopPropagation();
        openArtifactInDock(findArtifactByPath(relative) ?? artifactEntryFromPath(relative));
      };
      actions.append(copyBtn, saveBtn, panelBtn);
      img.replaceWith(wrap);
      wrap.append(img, actions);
    }
  }
}

/**
 * Tags inline `<code>` and local image `<a href>` mentions so `syncBubbleArtifacts` can surface
 * known workspace image artifacts right inside the message when the model names a file path
 * instead of embedding markdown `![](…)`.
 */
function rewriteLocalImageReferences(root: HTMLElement): void {
  if (!state.workspace || !state.artifactBase) return;
  for (const anchor of Array.from(root.querySelectorAll<HTMLAnchorElement>('a[href]'))) {
    const href = anchor.getAttribute('href');
    if (!href) continue;
    const relative = extractImageArtifactCandidate(state.workspace, decodePathRef(href));
    if (relative) anchor.dataset.artifactCandidate = relative;
  }
  for (const code of Array.from(root.querySelectorAll<HTMLElement>('code'))) {
    if (code.closest('pre, a')) continue;
    const relative = extractImageArtifactCandidate(state.workspace, code.textContent);
    if (relative) code.dataset.artifactCandidate = relative;
  }
}

/**
 * Generated videos come back as `[Download/play video](C:\...\clip.mp4)`. A plain anchor cannot play a
 * local file and shell:openExternal only opens http(s), so the link becomes an inline player plus a
 * shortcut into the Artifacts panel.
 */
function rewriteLocalVideoLinks(root: HTMLElement): void {
  if (!state.workspace || !state.artifactBase) return;
  for (const anchor of Array.from(root.querySelectorAll('a'))) {
    const href = anchor.getAttribute('href');
    if (!href) continue;
    const relative = workspaceRelativePath(state.workspace, decodePathRef(href));
    if (!relative || !/\.(mp4|webm|mov)$/i.test(relative)) continue;
    const wrapper = el('div', 'inline-video');
    const video = el('video') as HTMLVideoElement;
    video.controls = true;
    video.preload = 'metadata';
    video.playsInline = true;
    const localSrc = artifactUrl(relative);
    video.src = localSrc.includes('#') ? localSrc : `${localSrc}#t=0.001`;
    const open = el('button', 'btn small', 'Open in Artifacts');
    open.onclick = () => openArtifactInDock(artifactEntryFromPath(relative));
    wrapper.append(video, open);
    anchor.replaceWith(wrapper);
  }
}

/**
 * Resolves relative Cloud server URLs (`/api/...`, `/shared/...`) on `<img>` and `<a>` elements and
 * upgrades remote/Cloud generated video links into inline HTML5 `<video>` players (deduplicated per
 * message so repeated links to the same video stay compact links). Deferred until streaming ends so
 * 50ms streaming flushes never recreate the `<video>` element or spam redirect fetches.
 */
function rewriteRemoteMedia(root: HTMLElement, streaming: boolean): void {
  const serverBase = activeRemoteServerUrl() ?? state.auth?.serverUrl ?? null;
  for (const img of Array.from(root.querySelectorAll('img'))) {
    const raw = img.getAttribute('src');
    if (raw && raw.startsWith('/')) {
      const resolved = resolveRemoteUrl(raw, serverBase);
      if (resolved) img.src = resolved;
    }
    if (!img.classList.contains('artifact-inline-image') && !img.dataset.lightboxBound) {
      img.dataset.lightboxBound = '1';
      img.classList.add('chat-remote-image');
      img.onclick = () => openImageLightbox({
        src: img.currentSrc || img.src,
        name: img.alt || 'image',
        imgEl: img,
      }, imageViewerCallbacks(false));
    }
  }

  const seenVideos = new Set<string>();
  for (const anchor of Array.from(root.querySelectorAll('a'))) {
    const rawHref = anchor.getAttribute('href');
    const resolved = resolveRemoteUrl(rawHref, serverBase);
    if (!resolved) continue;
    if (rawHref !== resolved) anchor.setAttribute('href', resolved);
    if (streaming) continue;

    const label = (anchor.textContent ?? '').trim();
    if (!isRemoteVideoLink(resolved, label)) continue;
    if (seenVideos.has(resolved)) continue;
    seenVideos.add(resolved);

    const wrapper = el('div', 'inline-video remote-video');
    const video = el('video') as HTMLVideoElement;
    video.controls = true;
    video.preload = 'metadata';
    video.playsInline = true;
    video.src = resolved.includes('#') ? resolved : `${resolved}#t=0.001`;

    const errNotice = el('div', 'inline-video-error', 'Unable to play video inline. Click below to open it in your browser.');
    errNotice.hidden = true;
    video.onerror = () => {
      errNotice.hidden = false;
    };

    const bar = el('div', 'inline-video-bar');
    const openBtn = el('button', 'inline-video-link', label || 'Open video in browser') as HTMLButtonElement;
    openBtn.type = 'button';
    openBtn.title = resolved;
    openBtn.onclick = (event) => void openChatLink(resolved, event);
    bar.append(openBtn);

    wrapper.append(video, errNotice, bar);
    const parent = anchor.parentElement;
    if (parent && parent.tagName === 'P' && parent.childNodes.length === 1) {
      parent.replaceWith(wrapper);
    } else {
      anchor.replaceWith(wrapper);
    }
  }
}

function browserToolButton(iconName: keyof typeof ICONS, title: string, action: () => void): HTMLButtonElement {
  const button = el('button', 'browser-tool') as HTMLButtonElement;
  button.title = title;
  button.append(icon(iconName));
  button.onclick = action;
  return button;
}

/** Runs a browser IPC call and applies the returned state; failures surface as toasts. */
async function browserAction(action: () => Promise<BrowserStatus | null>): Promise<void> {
  try {
    applyBrowserStatus(await action());
  } catch (error) {
    toast(`Browser: ${cleanIpcError(error)}`);
  }
}

/**
 * The native view floats above the DOM, so main needs the placeholder rect in window
 * coordinates. Debounced through requestAnimationFrame and deduplicated; a pane that is not on
 * screen — collapsed dock, stopped browser, another nav page, or a placeholder that is not laid
 * out — sends null once to hide the view.
 */
function scheduleBrowserBounds(): void {
  if (browserBoundsTimer !== null) window.cancelAnimationFrame(browserBoundsTimer);
  browserBoundsTimer = window.requestAnimationFrame(() => {
    browserBoundsTimer = null;
    const frame = browserBodyEl;
    const running = Boolean(state.browserStatus?.running);
    // The pane lives on the session page: any other page (skills, settings, …) hides the view
    // exactly like a collapsed dock does.
    const onSessionPage = state.nav === 'sessions'
      && state.sessionsTab === 'local'
      && surface.dock === 'browser'
      && !isCommandPaletteOpen();
    const rect = onSessionPage && running && frame ? frame.getBoundingClientRect() : null;
    // A detached or hidden placeholder reports a degenerate rect — hide instead of leaving the
    // view floating at its stale rect.
    if (!rect || rect.width < 2 || rect.height < 2) {
      hideBrowserView();
      return;
    }
    const bounds: BrowserBounds = {
      x: Math.round(rect.left),
      y: Math.round(rect.top),
      width: Math.round(rect.width),
      height: Math.round(rect.height),
    };
    const serialized = `${bounds.x},${bounds.y},${bounds.width},${bounds.height}`;
    if (serialized === browserBoundsValue) return;
    browserBoundsValue = serialized;
    void window.coreai.browserSetBounds(bounds).catch(() => undefined);
  });
}

/** Sends null once to hide the native view (deduplicated through browserBoundsValue). */
function hideBrowserView(): void {
  if (browserBoundsTimer !== null) {
    window.cancelAnimationFrame(browserBoundsTimer);
    browserBoundsTimer = null;
  }
  if (browserBoundsValue === null) return;
  browserBoundsValue = null;
  void window.coreai.browserSetBounds(null).catch(() => undefined);
}

function renderBrowserPanel(): void {
  if (!browserPanelEl) return;
  const status = state.browserStatus;
  const running = Boolean(status?.running);
  if (browserDotEl) browserDotEl.className = running ? 'browser-dot on' : 'browser-dot';
  renderBrowserToggle(running);
  renderBrowserFullscreenButton();
  if (browserBackEl) browserBackEl.disabled = !running || !status?.canGoBack;
  if (browserForwardEl) browserForwardEl.disabled = !running || !status?.canGoForward;
  if (browserReloadEl) browserReloadEl.title = status?.loading ? 'Stop loading' : 'Reload';
  if (browserOpenExternalEl) browserOpenExternalEl.disabled = !running || !/^https?:/i.test(status?.url ?? '');
  if (browserAddressEl) {
    browserAddressEl.disabled = !running;
    if (document.activeElement !== browserAddressEl) {
      browserAddressEl.value = running ? (status?.url ?? '') : '';
    }
  }
  renderBrowserTabs();
  if (browserHintEl) browserHintEl.hidden = running;
  scheduleBrowserBounds();
}

function renderBrowserTabs(): void {
  if (!browserTabsEl) return;
  const status = state.browserStatus;
  const tabs = status?.tabs ?? [];
  browserTabsEl.hidden = !status?.running || tabs.length < 2;
  browserTabsEl.replaceChildren();
  for (const tab of tabs) {
    const node = el('div', tab.active ? 'browser-tab active' : 'browser-tab');
    const title = el('span', 'browser-tab-title', tab.title || hostOf(tab.url) || 'New tab');
    title.title = `${tab.title ? `${tab.title}\n` : ''}${tab.url}`;
    const close = el('button', 'browser-tab-close');
    close.title = 'Close tab';
    close.append(icon('x'));
    close.onclick = (event) => {
      event.stopPropagation();
      void browserAction(() => window.coreai.browserCloseTab(tab.id));
    };
    node.onclick = () => void browserAction(() => window.coreai.browserSelectTab(tab.id));
    node.append(title, close);
    browserTabsEl.append(node);
  }
  const add = el('button', 'browser-tab-new');
  add.title = 'New tab';
  add.append(icon('plus'));
  add.onclick = () => void browserAction(() => window.coreai.browserNewTab());
  browserTabsEl.append(add);
}

/**
 * Full screen hides the chat column and the sidebar so the dock owns the window (for pages that read
 * poorly in the half-width split, or to inspect an artifact up close). It applies to whichever tab is
 * active; the browser and its tabs are untouched, and each tab carries its own maximize button.
 */
function setDockFullscreen(fullscreen: boolean): void {
  surface.dockFullscreen = fullscreen;
  if (appliedDockFullscreen === fullscreen) return;
  appliedDockFullscreen = fullscreen;
  document.getElementById('app')?.classList.toggle('dock-fullscreen', fullscreen);
  updateUi?.setSuppressed(state.nav === 'settings' || fullscreen);
  renderBrowserFullscreenButton();
  renderArtifactFullscreenButton();
  recomputeSidebarLayout();
  scheduleBrowserBounds();
}

function toggleDockFullscreen(): void {
  setDockFullscreen(!surface.dockFullscreen);
}

function renderBrowserFullscreenButton(): void {
  if (!browserFullscreenEl) return;
  const on = surface.dockFullscreen;
  browserFullscreenEl.title = on
    ? 'Exit full screen — bring the chat back'
    : 'Full screen — hide the chat and use the whole window';
  browserFullscreenEl.replaceChildren(icon(on ? 'minimize' : 'maximize'));
}

function renderArtifactFullscreenButton(): void {
  if (!artifactFullscreenEl) return;
  const on = surface.dockFullscreen;
  artifactFullscreenEl.title = on ? 'Restore — bring the chat back' : 'Maximize — use the whole window';
  artifactFullscreenEl.replaceChildren(icon(on ? 'minimize' : 'maximize'));
}

function currentSidebarWidthPx(): number {
  const raw = getComputedStyle(document.documentElement).getPropertyValue('--sidebar-width').trim();
  const parsed = Number.parseFloat(raw);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : 256;
}

function isRightDockVisibleOnScreen(): boolean {
  return state.nav === 'sessions'
    && state.sessionsTab === 'local'
    && surface.dock !== 'none'
    && !surface.dockFullscreen;
}

/**
 * Recomputes effective sidebar collapse from user preference + narrow-window dock geometry.
 * On normal/wide windows, opening the right dock keeps the left sidebar open instead of hiding it.
 */
function recomputeSidebarLayout(): void {
  const dockVisible = isRightDockVisibleOnScreen();
  const resolved = resolveSidebarLayout({
    userPrefCollapsed: sidebarUserPrefCollapsed,
    dockOverride: sidebarDockOverride,
    dockVisible,
    windowWidth: window.innerWidth,
    sidebarWidth: currentSidebarWidthPx(),
    wasAutoCollapsed: state.sidebarAutoCollapsed,
  });
  state.sidebarAutoCollapsed = resolved.autoCollapsed;
  applySidebarCollapsed(resolved.collapsed);
}

function applySidebarCollapsed(collapsed: boolean): void {
  const changed = state.sidebarCollapsed !== collapsed;
  state.sidebarCollapsed = collapsed;
  const appEl = document.getElementById('app');
  appEl?.classList.toggle('sidebar-collapsed', collapsed);
  updateSidebarToggle();
  if (!changed) return;
  const seq = ++browserBoundsSeq;
  scheduleBrowserBounds();
  if (appEl) {
    const onEnd = (event: TransitionEvent) => {
      if (event.target !== appEl || event.propertyName !== 'grid-template-columns') return;
      appEl.removeEventListener('transitionend', onEnd);
      if (seq === browserBoundsSeq) scheduleBrowserBounds();
    };
    appEl.addEventListener('transitionend', onEnd);
    window.setTimeout(() => {
      appEl.removeEventListener('transitionend', onEnd);
      if (seq === browserBoundsSeq) scheduleBrowserBounds();
    }, 260);
  }
}

function setSidebarCollapsed(collapsed: boolean, options: { manual?: boolean } = {}): void {
  if (state.nav === 'settings' && options.manual) return;
  if (options.manual) {
    const dockVisible = isRightDockVisibleOnScreen();
    const narrowWithDock = dockVisible && (state.sidebarAutoCollapsed || window.innerWidth - currentSidebarWidthPx() < 760);
    if (narrowWithDock) {
      sidebarDockOverride = collapsed ? 'collapsed' : 'expanded';
    } else {
      sidebarDockOverride = null;
      sidebarUserPrefCollapsed = collapsed;
      try { localStorage.setItem('coreai.sidebarCollapsed', collapsed ? '1' : '0'); } catch {}
    }
    recomputeSidebarLayout();
    return;
  }
  applySidebarCollapsed(collapsed);
}

function ensureCollapsedControls(): void {
  const appEl = document.getElementById('app');
  if (!appEl || appEl.querySelector('.window-collapsed-controls')) return;
  const bar = el('div', 'window-collapsed-controls');

  const expandBtn = el('button', 'collapsed-ctrl-btn') as HTMLButtonElement;
  expandBtn.type = 'button';
  expandBtn.dataset.role = 'expand-sidebar';
  expandBtn.title = `Expand sidebar (${shortcutHint('B')})`;
  expandBtn.setAttribute('aria-label', 'Expand sidebar');
  expandBtn.append(icon('panel-left'));
  expandBtn.onclick = () => setSidebarCollapsed(false, { manual: true });

  const newBtn = el('button', 'collapsed-ctrl-btn') as HTMLButtonElement;
  newBtn.type = 'button';
  newBtn.dataset.role = 'collapsed-new-chat';
  newBtn.title = `New chat (${shortcutHint('N')})`;
  newBtn.setAttribute('aria-label', 'New chat');
  newBtn.append(icon('compose'));
  newBtn.onclick = () => {
    if (state.sessionsTab === 'server') void startRemoteConversation();
    else {
      selectSessionsTab('local');
      void startNewConversation();
    }
  };

  bar.append(expandBtn, newBtn, buildSessionsTabs(true));
  appEl.append(bar);
}

/** The collapse control lives in the sidebar brand row; when collapsed, top-left window controls bring it back. */
function ensureSidebarToggle(): void {
  ensureCollapsedControls();
  if (sidebarToggleEl) return;
  const brand = document.querySelector('#sidebar .brand');
  if (!(brand instanceof HTMLElement)) return;
  sidebarToggleEl = el('button', 'sidebar-toggle');
  sidebarToggleEl.onclick = () => setSidebarCollapsed(!state.sidebarCollapsed, { manual: true });
  brand.append(sidebarToggleEl);
  updateSidebarToggle();
}

function updateSidebarToggle(): void {
  if (!sidebarToggleEl) return;
  const collapsed = state.sidebarCollapsed;
  sidebarToggleEl.title = collapsed ? `Expand sidebar (${shortcutHint('B')})` : `Collapse sidebar (${shortcutHint('B')})`;
  sidebarToggleEl.replaceChildren(icon('panel-left'));
}

function applyBrowserStatus(status: BrowserStatus | null): void {
  const prevRunning = Boolean(state.browserStatus?.running);
  const prevUrl = state.browserStatus?.url ?? '';
  state.browserStatus = status;
  renderBrowserPanel();
  renderDockTabs();
  renderRightDockToggle();
  if (surface.dock === 'launcher' && (prevRunning !== Boolean(status?.running) || prevUrl !== (status?.url ?? ''))) {
    renderDockLauncher();
  }
}

async function toggleBrowser(): Promise<void> {
  if (state.browserStatus?.running) {
    setRightDock(surface.dock === 'browser' ? 'none' : 'browser');
    return;
  }
  await startBrowser({ openPane: true });
}

/** `openPane` is false when a background session starts the browser: it must not appear here. */
async function startBrowser(options: { openPane: boolean; url?: string }): Promise<void> {
  if (browserStartPromise) {
    await browserStartPromise;
    if (options.openPane && state.browserStatus?.running && state.nav === 'sessions' && state.sessionsTab === 'local') {
      setRightDock('browser');
    }
    return;
  }
  state.browserStarting = true;
  const announce = options.openPane && !options.url;
  if (announce) toast('Starting the embedded browser…');
  browserStartPromise = (async () => {
    try {
      applyBrowserStatus(await window.coreai.browserStart(options.url));
      // The pane lives on the session page: a start triggered from elsewhere (an agent autostart
      // while the user reads another page) must not open the dock under that page.
      if (options.openPane && state.nav === 'sessions' && state.sessionsTab === 'local') setRightDock('browser');
      if (announce) toast('Browser ready — the agent attaches to this pane');
    } catch (error) {
      toast(`Browser start failed: ${cleanIpcError(error)}`);
    } finally {
      state.browserStarting = false;
      browserStartPromise = null;
    }
  })();
  await browserStartPromise;
}

async function stopBrowser(): Promise<void> {
  try {
    applyBrowserStatus(await window.coreai.browserStop());
    if (surface.dock === 'browser') {
      const hasOtherTabs = surface.openDockTabs.some((tab) => tab.kind !== 'browser');
      if (hasOtherTabs) closeDockTab({ kind: 'browser' });
      else {
        surface.openDockTabs = removeDockTab(surface.openDockTabs, { kind: 'browser' }).tabs;
        setRightDock('none');
      }
    }
    toast('Browser stopped');
  } catch (error) {
    toast(`Browser stop failed: ${cleanIpcError(error)}`);
  }
}

/**
 * The harness retries BU_CDP_URL for 30s, so the bridge only needs to be listening by the time a
 * browser-use tool starts. Only the session on screen may surface the pane: a background session
 * keeps the browser running invisibly (the parked tab still composites for input/screenshots).
 */
function maybeAutoStartBrowser(view: SessionView, event: Record<string, unknown>): void {
  const args = typeof event.arguments === 'string' ? event.arguments : '';
  if (!args.includes('browser-use')) return;
  const viewing = view === mountedView;
  const shouldOpen = viewing && !surface.browserDismissedForTurn && state.nav === 'sessions' && state.sessionsTab === 'local';
  if (state.browserStatus?.running) {
    if (shouldOpen && surface.dock !== 'browser') setRightDock('browser');
    return;
  }
  if (state.browserStarting) return;
  void startBrowser({ openPane: shouldOpen });
}

/** CDP has no session id: the renderer maps the running browser-use call to its owning session. */
function trackBrowserUse(view: SessionView, event: Record<string, unknown>): void {
  if (!view.sessionId) return;
  const callId = typeof event.callId === 'string' ? event.callId : null;
  if (event.type === 'tool_start') {
    const args = typeof event.arguments === 'string' ? event.arguments : '';
    if (!args.includes('browser-use')) return;
    browserBusy.add(view.sessionId);
    browserCalls.set(view.sessionId, callId);
    renderSessionItems();
    return;
  }
  if (!browserCalls.has(view.sessionId)) return;
  const expected = browserCalls.get(view.sessionId);
  if (expected != null && callId != null && expected !== callId) return;
  browserCalls.delete(view.sessionId);
  if (browserBusy.delete(view.sessionId)) renderSessionItems();
}

function clearBrowserUse(view: SessionView): void {
  if (!view.sessionId) return;
  browserCalls.delete(view.sessionId);
  if (browserBusy.delete(view.sessionId)) renderSessionItems();
}

/**
 * Engine-injected `<system-reminder>` messages are plumbing, not user input: they render as a small
 * centered gray note. Only a message made up entirely of such blocks qualifies; anything the user
 * actually typed keeps its bubble.
 */
function systemReminderText(text: string): string | null {
  const blocks = [...text.matchAll(/<system-reminder>([\s\S]*?)<\/system-reminder>/g)];
  if (!blocks.length) return null;
  if (text.replace(/<system-reminder>[\s\S]*?<\/system-reminder>/g, '').trim()) return null;
  return blocks.map((block) => block[1].trim()).filter(Boolean).join('\n');
}

interface TaskNotification {
  taskId: string | null;
  status: string;
  label: string | null;
  detail: string;
}

const TASK_STATUS_CLASS: Record<string, string> = {
  completed: 'done',
  done: 'done',
  success: 'done',
  failed: 'failed',
  error: 'failed',
  timeout: 'failed',
  cancelled: 'failed',
};

/** Engine-injected `<task-notification>` messages collapse to one small row; the payload stays hidden. */
function parseTaskNotifications(text: string): TaskNotification[] | null {
  const blocks = [...text.matchAll(/<task-notification>([\s\S]*?)<\/task-notification>/g)];
  if (!blocks.length) return null;
  if (text.replace(/<task-notification>[\s\S]*?<\/task-notification>/g, '').trim()) return null;
  return blocks.map((block) => taskNotificationOf(block[1]));
}

function taskNotificationOf(body: string): TaskNotification {
  return {
    taskId: xmlTag(body, 'task-id'),
    status: xmlTag(body, 'status') ?? 'done',
    label: xmlTag(body, 'tool') ?? xmlTag(body, 'task-type'),
    detail: xmlTag(body, 'result') ?? xmlTag(body, 'error') ?? body.trim(),
  };
}

function xmlTag(xml: string, tag: string): string | null {
  const match = new RegExp(`<${tag}>([\\s\\S]*?)</${tag}>`).exec(xml);
  const value = match?.[1].trim();
  return value ? value : null;
}

function taskNoteElement(notification: TaskNotification): HTMLElement {
  const note = el('div', 'task-note');
  if (notification.taskId) note.dataset.taskId = notification.taskId;
  const head = el('button', 'task-note-head') as HTMLButtonElement;
  const chevron = el('span', 'task-note-chevron', '▸');
  const state = TASK_STATUS_CLASS[notification.status];
  const title = el('span', state ? `task-note-title ${state}` : 'task-note-title', `Task ${notification.status}`);
  head.append(chevron, title);
  if (notification.label) head.append(el('span', 'task-note-label', notification.label));
  const body = el('div', 'task-note-body');
  body.hidden = true;
  body.append(el('pre', undefined, notification.detail));
  head.onclick = () => {
    body.hidden = !body.hidden;
    chevron.textContent = body.hidden ? '▸' : '▾';
  };
  note.append(head, body);
  return note;
}

/** Marks where the engine carried on after a restart; what it told the model opens on click. */
function continuationNoteElement(detail: string): HTMLElement {
  const note = el('div', 'task-note continuation-note');
  const head = el('button', 'task-note-head') as HTMLButtonElement;
  const chevron = el('span', 'task-note-chevron', '▸');
  head.append(chevron, el('span', 'task-note-title', 'Continued after restart'));
  const body = el('div', 'task-note-body');
  body.hidden = true;
  body.append(el('pre', undefined, detail));
  head.onclick = () => {
    body.hidden = !body.hidden;
    chevron.textContent = body.hidden ? '▸' : '▾';
  };
  note.append(head, body);
  return note;
}

/** Scheduled triggers are engine prompts, not something the user typed: one hint line, full input on click. */
function scheduledNoteElement(prompt: ScheduledTaskPrompt): HTMLElement {
  const note = el('div', 'task-note scheduled-note');
  const head = el(prompt.input ? 'button' : 'div', prompt.input ? 'task-note-head' : 'task-note-head static');
  const chevron = el('span', 'task-note-chevron', '▸');
  const title = el('span', 'task-note-title', 'Scheduled task');
  const label = el('span', 'task-note-label', prompt.name);
  head.append(chevron, title, label);
  const preview = prompt.input.replace(/\s+/g, ' ').trim();
  if (preview) head.append(el('span', 'scheduled-note-preview', preview));
  note.append(head);
  if (!prompt.input) {
    chevron.hidden = true;
    return note;
  }
  const body = el('div', 'task-note-body');
  body.hidden = true;
  body.append(el('pre', undefined, prompt.input));
  head.onclick = () => {
    body.hidden = !body.hidden;
    chevron.textContent = body.hidden ? '▸' : '▾';
  };
  note.append(body);
  return note;
}

/**
 * History stores one assistant message per model round while a live turn renders as a single
 * bubble. Reload folds consecutive assistant messages back into that same grouping, keeping each
 * round's text its own paragraph — the same shape the live transcript streams into.
 */
function renderHistoryMessages(view: SessionView, messages: Array<{ role?: string; text?: string }>): void {
  let segments: string[] = [];
  const flushAssistant = (): void => {
    if (!segments.length) return;
    addMessageBubble(view, 'assistant', segments.join('\n\n'));
    segments = [];
  };
  for (const message of messages) {
    if (message.role === 'user') {
      flushAssistant();
      addMessageBubble(view, 'user', message.text ?? '');
    } else {
      segments.push(message.text ?? '');
    }
  }
  flushAssistant();
}

/** Clipboard write with the selection fallback for a renderer without the async clipboard API. */
async function copyText(text: string): Promise<void> {
  if (navigator.clipboard?.writeText) {
    await navigator.clipboard.writeText(text);
    return;
  }
  const area = el('textarea');
  area.value = text;
  area.style.position = 'fixed';
  area.style.opacity = '0';
  document.body.append(area);
  area.select();
  const copied = document.execCommand('copy');
  area.remove();
  if (!copied) throw new Error('copy rejected');
}

/**
 * Copy action under a message bubble. The getter keeps the text current while a reply is still
 * streaming; history and user bubbles capture a fixed string.
 */
function attachMessageCopy(wrapper: HTMLElement, getText: () => string): void {
  if (wrapper.querySelector('.msg-actions')) return;
  const actions = el('div', 'msg-actions');
  const button = el('button', 'msg-action') as HTMLButtonElement;
  button.type = 'button';
  let reset: ReturnType<typeof setTimeout> | null = null;
  const paint = (copied: boolean): void => {
    button.replaceChildren(icon(copied ? 'check' : 'copy'), el('span', undefined, copied ? 'Copied' : 'Copy'));
    button.classList.toggle('copied', copied);
    button.title = copied ? 'Copied to clipboard' : 'Copy message';
    button.setAttribute('aria-label', copied ? 'Copied to clipboard' : 'Copy message');
  };
  paint(false);
  button.onclick = async () => {
    const text = getText();
    if (!text.trim()) return;
    try {
      await copyText(text);
    } catch {
      toast('Could not copy the message', 'error');
      return;
    }
    paint(true);
    if (reset != null) clearTimeout(reset);
    reset = setTimeout(() => paint(false), 1600);
  };
  actions.append(button);
  wrapper.append(actions);
  attachPluginMessageActions(wrapper);
}

/** Host-rendered message actions; the plugin contributes labels/actions, never DOM or scripts. */
function attachPluginMessageActions(wrapper: HTMLElement): void {
  const actions = wrapper.querySelector('.msg-actions') as HTMLElement | null;
  if (!actions) return;
  for (const action of slotActions(state.plugins, 'conversation.message.actions')) {
    const button = el('button', 'msg-action', action.title) as HTMLButtonElement;
    button.type = 'button';
    button.title = `${action.title} — ${action.pluginId}`;
    button.onclick = () => runPluginSlot(action);
    actions.append(button);
  }
}

/** The turn summary shares the message's action row (left of Copy) instead of taking a line of its own. */
function turnSummaryElement(text: string): HTMLElement {
  return el('div', 'turn-summary', text);
}

function appendTurnSummary(wrapper: HTMLElement, text: string): void {
  let actions = wrapper.querySelector('.msg-actions') as HTMLElement | null;
  if (!actions) {
    actions = el('div', 'msg-actions');
    wrapper.append(actions);
    attachPluginMessageActions(wrapper);
  }
  actions.prepend(turnSummaryElement(text));
}

function turnTailActions(): HTMLElement | null {
  const tail = el('div', 'turn-tail');
  for (const action of slotActions(state.plugins, 'conversation.turn.tail')) {
    const button = el('button', 'msg-action turn-tail-action', action.title) as HTMLButtonElement;
    button.type = 'button';
    button.title = `${action.title} — ${action.pluginId}`;
    button.onclick = () => runPluginSlot(action);
    tail.append(button);
  }
  return tail.children.length ? tail : null;
}

// ---------- record-backed transcript (reload) ----------

async function loadTranscript(view: SessionView, sessionId: string, beforeSeq?: number): Promise<boolean> {
  const params: Record<string, unknown> = { sessionId, turns: 30, maxRecords: 1000 };
  if (beforeSeq !== undefined) params.beforeSeq = beforeSeq;
  const page = await call('session/records', params) as TranscriptPage | null;
  if (!page || !Array.isArray(page.records)) return false;
  if (!view.transcriptData) {
    view.transcriptData = {
      records: [],
      seqs: new Set(),
      model: emptyModel(),
      nextBeforeSeq: null,
      partials: [],
      source: page.source ?? 'transcript',
    };
  }
  const data = view.transcriptData;
  if (beforeSeq === undefined) {
    data.records = page.records;
    data.partials = page.partialTurns ?? [];
  } else {
    data.records = [...page.records, ...data.records];
    const merged = new Map(data.partials.map((partial) => [partial.turnId, partial]));
    for (const partial of page.partialTurns ?? []) merged.set(partial.turnId, partial);
    const started = new Set(data.records.filter((record) => record.kind === 'turn_start').map((record) => record.turn_id));
    const sealed = new Set(data.records
      .filter((record) => record.kind === 'turn_complete' || (record.kind === 'error' && record.terminal === true))
      .map((record) => record.turn_id));
    data.partials = [...merged.values()].filter((partial) => {
      if (partial.side === 'head') return !started.has(partial.turnId);
      return !sealed.has(partial.turnId);
    });
  }
  data.seqs = new Set(data.records.map((record) => record.seq));
  data.model = reduceAll(data.records, data.partials);
  data.nextBeforeSeq = page.next_before_seq ?? null;
  const projected = data.records.some((record) => record.synthetic === true || record.seq < 0);
  const real = data.records.some((record) => record.synthetic !== true && record.seq >= 0
    && record.kind !== 'session_start' && record.kind !== 'rewind');
  data.source = projected ? (real ? 'mixed' : 'projection') : 'transcript';
  renderTranscript(view);
  return true;
}

async function loadEarlierTranscript(view: SessionView): Promise<void> {
  const data = view.transcriptData;
  if (!data || data.nextBeforeSeq == null || !view.sessionId) return;
  const height = view.transcript.scrollHeight;
  const top = view.transcript.scrollTop;
  const loaded = await loadTranscript(view, view.sessionId, data.nextBeforeSeq);
  if (loaded) view.transcript.scrollTop = view.transcript.scrollHeight - height + top;
}

function applyTranscriptRecord(view: SessionView, record: TranscriptRecord): void {
  const data = view.transcriptData;
  if (!data || data.seqs.has(record.seq)) return;
  data.seqs.add(record.seq);
  data.records.push(record);
  reduce(data.model, record);
}

function handleSessionRecord(params: any): void {
  const record = params?.record as TranscriptRecord | undefined;
  if (!record) return;
  tracePane?.onRecord(params.sessionId ?? state.sessionId, record.seq, record.kind);
  panelDock?.onRecord(params.sessionId ?? state.sessionId, record.seq, record.kind);
  const view = findSessionView(params.sessionId ?? state.sessionId);
  if (!view) return;
  if (!view.historyLoaded) {
    view.pendingRecords.push(record);
    return;
  }
  applyTranscriptRecord(view, record);
  if (record.kind !== 'turn_start') return;
  addContinuationInputs(view, record);
  view.steeredHere = false;
}

/** Nobody typed what a continued run starts from: the note, and a message the cut-off turn never got to read. */
function addContinuationInputs(view: SessionView, record: TranscriptRecord): void {
  const inputs = (Array.isArray(record.inputs) ? record.inputs : []) as TurnInput[];
  if (!inputs.some((input) => parseContinuationNotice(input.text) !== null)) return;
  for (const input of inputs) {
    const text = input.text ?? input.text_preview ?? '';
    // When only the engine restarted, the message is still on screen where the user sent it.
    if (view.steeredHere && parseContinuationNotice(text) === null) continue;
    addMessageBubble(view, 'user', text, transcriptAttachments(input.attachments ?? []), record.ts);
  }
}

function renderTranscript(view: SessionView): void {
  const data = view.transcriptData;
  if (!data) return;
  resetStreaming(view);
  stopTurnClock(view);
  view.toolMap.clear();
  view.taskMap.clear();
  view.pendingTaskStatus.clear();
  view.pendingMemoryRun = null;
  view.planBlock = null;
  view.cards = [];
  view.steeredHere = false;
  view.transcript.replaceChildren();
  if (data.source !== 'transcript') {
    view.transcript.append(el('div', 'notice transcript-projection',
      'From an older session — some details were reconstructed from the saved context.'));
  }
  if (data.nextBeforeSeq != null) {
    const button = el('button', 'load-earlier', 'Load earlier') as HTMLButtonElement;
    button.onclick = () => {
      if (view.status === 'running' || view.streaming) return;
      button.disabled = true;
      void loadEarlierTranscript(view).finally(() => { button.disabled = false; });
    };
    view.transcript.append(button);
  }
  for (const turn of data.model.turns) renderTranscriptTurn(view, turn);
  for (const item of data.model.orphans) {
    if (item.kind === 'custom') {
      renderTranscriptCustom(view, item);
      continue;
    }
    const text = item.kind === 'notice' || item.kind === 'text' ? item.text : undefined;
    if (text) view.transcript.append(el('div', 'notice', text));
  }
  refreshUserMessageCollapses(view);
}

function renderTranscriptTurn(view: SessionView, turn: Turn): void {
  const inputs = turn.items.filter((item): item is InputItem => item.kind === 'input');
  for (const input of inputs) {
    addMessageBubble(view, 'user', input.text ?? '', transcriptAttachments(input.attachments), input.ts);
  }
  const text = textItems(turn);
  const reasoning = reasoningItems(turn);
  const reasoningMs = turn.items.reduce((sum, item) => item.kind === 'reasoning' ? sum + (item.durationMs ?? 0) : sum, 0);
  const toolItems = turn.items.filter((item): item is ToolItem => item.kind === 'tool');
  const taskItems = turn.items.filter((item): item is TaskItem => item.kind === 'task');
  const compressions = turn.items.filter((item): item is CompressionItem => item.kind === 'compression');
  const notices = turn.items.filter((item): item is NoticeItem => item.kind === 'notice');
  const customs = turn.items.filter((item): item is CustomItem => item.kind === 'custom');
  const turnArtifacts: ArtifactEntry[] = [];
  const otherCustoms: CustomItem[] = [];
  for (const custom of customs) {
    if (view.backend === 'local' && custom.name === 'artifact') {
      const parsed = parseArtifactCustomData(custom.data);
      if (parsed) turnArtifacts.push(parsed);
      continue;
    }
    otherCustoms.push(custom);
  }
  const hasAssistant = text.length || reasoning.length || toolItems.length || taskItems.length
    || compressions.length || turn.memoryRuns.length || turnArtifacts.length;
  let assistantWrapper: HTMLElement | null = null;
  if (hasAssistant) {
    const wrapper = addMessageBubble(view, 'assistant', text.join('\n\n'), [], turn.startedAt);
    assistantWrapper = wrapper;
    const bubble = wrapper.querySelector('.bubble') as HTMLElement | null;
    if (bubble) {
      addAssistantChips(bubble, {
        reasoning,
        reasoningDurationMs: reasoningMs,
        tools: toolItems,
        onLoadFull: view.backend === 'local'
          ? (row, seq, field, className) => addTranscriptFullButton(view, row, seq, field, className)
          : undefined,
        extra: (chips, panels) => {
          if (compressions.length) addTranscriptCompressions(chips, panels, compressions);
          if (turn.memoryRuns.length) addTranscriptMemory(chips, panels, turn);
          if (taskItems.length) addTranscriptTasks(chips, panels, taskItems);
        },
      });
      if (view.backend === 'local') syncBubbleArtifacts(bubble, dedupeInlineArtifacts(turnArtifacts));
    }
  }
  if (turn.plan) view.transcript.append(planBlockEl(turn.plan));
  for (const custom of otherCustoms) renderTranscriptCustom(view, custom);
  for (const notice of notices) renderTranscriptNotice(view, notice);
  const cancelBanner = cancelHeadline(turn.summary?.cancelReason, turn.summary?.cancelDetail);
  if (cancelBanner) {
    const banner = el('div', 'notice approval-cancel-notice', cancelBanner);
    if (assistantWrapper) assistantWrapper.append(banner);
    else view.transcript.append(banner);
  }
  const summary = summaryText(turn.summary);
  if (summary.length) {
    if (assistantWrapper) appendTurnSummary(assistantWrapper, summary.join(' · '));
    else view.transcript.append(turnSummaryElement(summary.join(' · ')));
  }
  const turnTail = view.backend === 'local' ? turnTailActions() : null;
  if (turnTail) view.transcript.append(turnTail);
  // A turn that is still running has no end to load yet.
  if (turn.partial === 'head' || (turn.partial === 'tail' && view.status !== 'running')) {
    view.transcript.append(el('div', 'notice', 'Part of this turn was not loaded yet.'));
  }
}

interface RemoteHistoryAttachment {
  name: string;
  size: number;
  preview: string | null;
  descriptor?: { url: string; contentType: string };
}

type RemoteHistoryMessage = RemoteMessage & { attachments?: RemoteHistoryAttachment[] };

function remoteAttachmentRecords(message: RemoteHistoryMessage): RecordAttachment[] {
  return (message.attachments ?? []).map((attachment) => ({
    filename: attachment.name,
    mediaType: attachment.descriptor?.contentType ?? '',
    size: attachment.size,
    url: attachment.preview ?? attachment.descriptor?.url,
    preview: attachment.preview,
  }));
}

function remotePlanOf(events: RemoteEventRecord[]): unknown[] | null {
  for (const event of events) {
    const name = String(event.name ?? '');
    if (!name.includes('plan') && !name.includes('todo')) continue;
    try {
      const parsed = typeof event.data === 'string' ? JSON.parse(event.data) : event.data;
      const todos = (parsed as { todos?: unknown } | null)?.todos;
      if (Array.isArray(todos)) return todos;
    } catch {
      // A malformed event must not hide the rest of the history.
    }
  }
  return null;
}

/**
 * Server history is one aggregate row per agent message, not local transcript records. Fold it into
 * the same Turn/Item model the local renderer consumes, so both backends use one transcript view.
 */
function remoteHistoryModel(messages: RemoteHistoryMessage[]): TranscriptModel {
  const turns: Turn[] = [];
  let current: Turn | null = null;
  let seq = 0;
  for (const message of messages) {
    seq = typeof message.seq === 'number' ? message.seq : seq + 1;
    const ts = message.timestamp ? Date.parse(message.timestamp) || undefined : undefined;
    if (message.role === 'user') {
      current = {
        turnId: `remote-${seq}`,
        sortSeq: seq,
        origin: 'projection',
        kind: 'user',
        items: [{
          seq,
          key: `${seq}:0`,
          kind: 'input',
          text: message.content,
          attachments: remoteAttachmentRecords(message),
          steering: false,
          ts,
        }],
        plan: null,
        summary: null,
        open: false,
        partial: 'none',
        memoryRuns: [],
        startedAt: ts,
      };
      turns.push(current);
      continue;
    }
    if (!current) {
      current = {
        turnId: `remote-${seq}`,
        sortSeq: seq,
        origin: 'projection',
        kind: 'user',
        items: [],
        plan: null,
        summary: null,
        open: false,
        partial: 'none',
        memoryRuns: [],
        startedAt: ts,
      };
      turns.push(current);
    }
    const blocks = message.thinkingBlocks?.length
      ? message.thinkingBlocks
      : message.thinking ? [{ text: message.thinking }] : [];
    blocks.forEach((block, index) => {
      current!.items.push({
        seq,
        key: `${seq}:r${index}`,
        kind: 'reasoning',
        text: block.text,
        durationMs: block.durationMs,
      });
    });
    (message.tools ?? []).forEach((tool, index) => {
      const name = tool.name ?? 'tool';
      current!.items.push({
        seq,
        key: `${seq}:t${index}`,
        kind: 'tool',
        callId: tool.callId ?? '',
        name,
        useKind: toolUseKind(name, tool.toolType),
        status: tool.status ?? 'done',
        approval: null,
        arguments: tool.arguments,
        result: tool.result,
        durationMs: tool.durationMs,
        toolType: tool.toolType ?? null,
        parentCallId: tool.parentCallId ?? null,
      });
    });
    if (message.content) {
      current.items.push({ seq, key: `${seq}:text`, kind: 'text', text: message.content });
    }
    const events = message.events ?? [];
    const plan = remotePlanOf(events);
    if (plan) current.plan = plan;
    events.forEach((event, index) => {
      const name = String(event.name ?? '');
      if (name.includes('plan') || name.includes('todo')) return;
      current!.items.push({
        seq,
        key: `${seq}:e${index}`,
        kind: 'custom',
        name: name || 'custom',
        data: event.data,
        card: event.card,
        callId: event.callId ?? null,
      });
    });
  }
  return { turns, taskIndex: {}, pendingTaskStatus: {}, orphans: [] };
}

function renderRemoteHistory(view: SessionView, messages: RemoteMessage[], before?: HTMLElement | null): void {
  resetStreaming(view);
  stopTurnClock(view);
  view.toolMap.clear();
  view.taskMap.clear();
  view.pendingTaskStatus.clear();
  view.pendingMemoryRun = null;
  view.planBlock = null;
  view.cards = [];
  view.transcript.replaceChildren();
  if (before) view.transcript.append(before);
  for (const turn of remoteHistoryModel(messages as RemoteHistoryMessage[]).turns) {
    renderTranscriptTurn(view, turn);
  }
  refreshUserMessageCollapses(view);
}

function addTranscriptCompressions(chips: HTMLElement, panels: HTMLElement, compressions: CompressionItem[]): void {
  const body = el('div');
  for (const compression of compressions) body.append(compressionRow(compression));
  addTranscriptToggle(chips, panels, `Compression (${compressions.length})`, body);
}

function addTranscriptMemory(chips: HTMLElement, panels: HTMLElement, turn: Turn): void {
  const body = el('div');
  for (const run of turn.memoryRuns) {
    const block = el('div', 'memory-run');
    block.append(el('div', 'memory-meta', `${run.trigger ?? 'memory'} · ${run.running ? 'extracting…' : 'completed'}`));
    for (const path of run.added) block.append(el('div', 'memory-row', `added ${path}`));
    for (const path of run.updated) block.append(el('div', 'memory-row', `updated ${path}`));
    if (run.note) block.append(el('pre', 'memory-note', run.note));
    body.append(block);
  }
  addTranscriptToggle(chips, panels, `Memory (${turn.memoryRuns.length})`, body);
}

/** The Tasks chip reuses the record-tool status colors, whose classes are success/failure. */
const TASK_ROW_STATUS_CLASS: Record<string, string> = {
  completed: 'success',
  done: 'success',
  success: 'success',
  cancelled: 'failure',
  failed: 'failure',
  error: 'failure',
  timeout: 'failure',
};

function addTranscriptTasks(chips: HTMLElement, panels: HTMLElement, tasks: TaskItem[]): void {
  const body = el('div');
  for (const task of tasks) {
    const row = el('div', 'record-tool');
    row.append(el('span', 'record-tool-name', task.toolName ?? task.taskId));
    row.append(el('span', `record-tool-status ${TASK_ROW_STATUS_CLASS[task.status] ?? task.status}`, task.status));
    body.append(row);
  }
  addTranscriptToggle(chips, panels, `Tasks (${tasks.length})`, body);
}

function renderTranscriptNotice(view: SessionView, notice: NoticeItem): void {
  const text = notice.text ?? notice.textPreview;
  if (!text) return;
  view.transcript.append(el('div', `notice ${notice.level ?? ''}`, text));
}

function parseRecordJson(text: string | undefined): Record<string, unknown> {
  if (!text) return {};
  try {
    const parsed: unknown = JSON.parse(text);
    return parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed)
      ? parsed as Record<string, unknown>
      : {};
  } catch {
    return {};
  }
}

function renderTranscriptCustom(view: SessionView, item: CustomItem): void {
  if (view.backend === 'local' && item.name === 'artifact') {
    const parsed = parseArtifactCustomData(item.data);
    if (parsed && state.workspace && state.artifactBase) {
      const strip = el('div', 'turn-artifacts orphan');
      strip.append(buildInlineArtifactItem(parsed));
      view.transcript.append(strip);
    }
    return;
  }
  const data = parseRecordJson(item.data);
  if (item.name === 'quick_replies') {
    const options = Array.isArray(data.options) ? data.options : [];
    const row = el('div', 'record-quick-replies');
    for (const option of options) {
      if (option === null || typeof option !== 'object') continue;
      const value = option as Record<string, unknown>;
      const label = String(value.label ?? value.value ?? '');
      if (!label) continue;
      const button = el('button', 'quick-reply', label) as HTMLButtonElement;
      button.disabled = true;
      row.append(button);
    }
    if (row.childElementCount) view.transcript.append(row);
    return;
  }
  const card = parseRichCard(item.card);
  if (card) {
    const handle = createRichCard(card, {
      openLink: (url, event) => void openChatLink(url, event),
      resolveImage: (url) => resolveCardImageUrl(url),
      send: () => undefined,
    }, true);
    if (handle) {
      handle.setBusy(true);
      view.transcript.append(handle.root);
    }
  }
}

function transcriptAttachments(attachments: RecordAttachment[]): PendingAttachment[] {
  return attachments.map((attachment, index) => {
    const mediaType = attachment.mediaType ?? '';
    const kind: PendingAttachment['kind'] = mediaType.startsWith('image/')
      ? 'image'
      : mediaType === 'application/pdf' ? 'pdf' : 'file';
    return {
      path: attachment.url ?? attachment.blob_ref ?? `attachment-${index}`,
      name: attachment.filename ?? 'attachment',
      kind,
      size: attachment.size ?? 0,
      preview: attachment.preview ?? undefined,
    };
  });
}

function addTranscriptFullButton(view: SessionView, parent: HTMLElement, seq: number,
                                 field: string, className: string): void {

  const button = el('button', 'record-load-full', 'Load full') as HTMLButtonElement;
  button.onclick = () => {
    button.disabled = true;
    void (async () => {
      const payload = await call('session/recordPayload', { sessionId: view.sessionId, seq, field });
      if (!payload) return;
      if (typeof payload.text === 'string') {
        const body = transcriptPre(payload.text, className);
        const existing = parent.querySelector(`.${className}`);
        if (existing) existing.replaceWith(body); else parent.append(body);
        button.remove();
      } else if (typeof payload.path === 'string' && view.sessionId) {
        await window.coreai.transcriptOpenBlob(view.sessionId, payload.path);
      }
    })().finally(() => { button.disabled = false; });
  };
  parent.append(button);
}

const messageMeasurers = new WeakMap<HTMLElement, () => void>();

/** Re-measures the folded user messages of one view; line count changes with the transcript width. */
function refreshUserMessageCollapses(view: SessionView): void {
  for (const body of view.transcript.querySelectorAll<HTMLElement>('.msg-text')) {
    messageMeasurers.get(body)?.();
  }
}

/**
 * Long user input folds to a five-line preview (`.msg-text.clamped`). Whether the text actually
 * overflows needs layout, so the toggle is measured on append, on view mount and on width changes;
 * a short message never grows the toggle.
 */
function attachUserMessageCollapse(bubble: HTMLElement, body: HTMLElement): () => void {
  const toggle = el('button', 'msg-more') as HTMLButtonElement;
  toggle.type = 'button';
  toggle.hidden = true;
  bubble.append(toggle);
  let expanded = false;
  const measure = (): void => {
    if (expanded) {
      toggle.hidden = false;
      bubble.classList.remove('is-clamped');
      return;
    }
    const overflowing = body.scrollHeight - body.clientHeight > 1;
    toggle.hidden = !overflowing;
    bubble.classList.toggle('is-clamped', overflowing);
  };
  const paint = (): void => {
    body.classList.toggle('clamped', !expanded);
    toggle.textContent = expanded ? 'Show less' : 'Show more';
    toggle.setAttribute('aria-expanded', String(expanded));
    measure();
  };
  toggle.onclick = (event) => {
    event.stopPropagation();
    expanded = !expanded;
    paint();
  };
  bubble.addEventListener('click', (event) => {
    // Only a folded message expands on a bubble click; "Show less" is the way back.
    if (expanded || !bubble.classList.contains('is-clamped')) return;
    const target = event.target instanceof Element ? event.target : null;
    if (target?.closest('.msg-more, .attachment-row')) return;
    const selection = window.getSelection();
    if (selection?.anchorNode && bubble.contains(selection.anchorNode) && selection.toString()) return;
    expanded = true;
    paint();
  });
  messageMeasurers.set(body, measure);
  paint();
  return measure;
}

/**
 * Time under a message's role label. Projected legacy records have no trustworthy time, so the
 * bubble simply renders without one.
 */
function messageTime(ts: number | undefined): HTMLElement | null {
  if (ts === undefined) return null;
  const formatted = messageTimeLabel(ts);
  if (!formatted) return null;
  const stamp = el('time', 'msg-time', formatted.label);
  stamp.dateTime = new Date(ts).toISOString();
  stamp.title = formatted.title;
  return stamp;
}

function messageRoleLine(role: 'user' | 'assistant', ts?: number, label?: string | null): HTMLElement {
  const line = el('div', 'role');
  if (role === 'assistant' && label) {
    line.append(el('span', 'role-agent-name', label));
  } else {
    line.append(el('span', 'sr-only', label ?? role));
  }
  const stamp = messageTime(ts);
  if (stamp) line.append(stamp);
  return line;
}

function addMessageBubble(view: SessionView, role: 'user' | 'assistant', text: string,
                          attachments: PendingAttachment[] = [], ts?: number): HTMLElement {
  dismissBlankHint(view);
  if (role === 'user') {
    const notifications = parseTaskNotifications(text);
    if (notifications) {
      const notes = notifications.map((notification) => taskNoteElement(notification));
      for (const note of notes) view.transcript.append(note);
      return notes[notes.length - 1];
    }
    const continuation = parseContinuationNotice(text);
    if (continuation !== null) {
      const note = continuationNoteElement(continuation);
      view.transcript.append(note);
      return note;
    }
    const reminder = systemReminderText(text);
    if (reminder !== null) {
      const note = el('div', 'system-note', reminder);
      view.transcript.append(note);
      return note;
    }
    const scheduled = attachments.length ? null : parseScheduledTaskPrompt(text);
    if (scheduled) {
      const note = scheduledNoteElement(scheduled);
      view.transcript.append(note);
      return note;
    }
  }
  const wrapper = el('div', `msg ${role}`);
  wrapper.append(messageRoleLine(role, ts, role === 'assistant' ? view.agentLabel : null));
  const bubble = el('div', 'bubble');
  let measure: (() => void) | null = null;
  if (role === 'assistant') {
    bubble.classList.add('md');
    const body = el('div', 'md-body');
    renderMarkdownInto(body, text);
    bubble.append(body);
    if (view.backend === 'local') syncBubbleArtifacts(bubble, []);
  } else {
    const body = text ? el('div', 'msg-text') : null;
    if (body) {
      body.textContent = text;
      bubble.append(body);
    }
    if (attachments.length) {
      const row = el('div', 'attachment-row');
      for (const attachment of attachments) row.append(attachmentChipEl(attachment, false));
      bubble.append(row);
    }
    if (body) measure = attachUserMessageCollapse(bubble, body);
  }
  wrapper.append(bubble);
  view.transcript.append(wrapper);
  measure?.();
  if (text.trim()) attachMessageCopy(wrapper, () => text);
  if (role === 'user' && ts) {
    const stamp = messageTime(ts);
    if (stamp) {
      let actions = wrapper.querySelector('.msg-actions') as HTMLElement | null;
      if (!actions) {
        actions = el('div', 'msg-actions');
        wrapper.append(actions);
      }
      actions.prepend(stamp);
    }
  }
  return wrapper;
}

/**
 * Pins the transcript to the bottom while content streams in. Stops following when the user
 * scrolls up to read (stick turns off), resumes when they return to the bottom; `force` is for
 * explicit user actions like sending a message. Off-screen views have no layout to scroll.
 */
function scrollTranscript(view: SessionView, force = false): void {
  if (force) view.stick = true;
  if (!view.stick) return;
  // A view that is not in the document has no layout to scroll; remote conversations are mounted
  // through their own screen rather than showSessionView, so connectedness is the real check.
  if (!view.root.isConnected) return;
  view.transcript.scrollTop = view.transcript.scrollHeight;
}

function appendNotice(text: string, kind = '', parent?: HTMLElement | null): void {
  const notice = el('div', `notice ${kind}`, text);
  (parent ?? activeSessionView()?.transcript)?.append(notice);
}

function manageUsageButton(): HTMLElement {
  const button = el('button', 'btn small notice-action', 'Manage usage') as HTMLButtonElement;
  button.type = 'button';
  button.onclick = () => void window.coreai.openExternal(CHATGPT_USAGE_URL);
  return button;
}

/**
 * Sized and aligned like the assistant messages; the session owns one plan card — write_todos
 * re-emits the whole list on every update, so the same block is rewritten and kept at the newest
 * position instead of stacking a new box per update or per turn.
 */
function renderPlanUpdate(view: SessionView, event: any): void {
  const todos: any[] = Array.isArray(event.todos) ? event.todos : [];
  if (!todos.length) return;
  let block = view.planBlock;
  // Parentage, not isConnected: a session the user switched away from is a detached DOM subtree,
  // where isConnected is false for every node — checking it would mint a fresh card per update
  // that arrives in the background and stack duplicates that all show on remount.
  if (!block || block.parentElement !== view.transcript) {
    block = el('div', 'plan-block');
    view.planBlock = block;
  }
  fillPlanBlock(block, todos);
  // Appending an existing node moves it: the card tracks the newest activity instead of being
  // stranded at the position its first update created it in.
  if (view.transcript.lastElementChild !== block) view.transcript.append(block);
  scrollTranscript(view);
}

async function sendCurrent(override?: { text: string }): Promise<void> {
  const text = override?.text ?? composerInput?.value ?? '';
  // A card reply answers the card only: a draft and its staged attachments stay for the user's own message.
  const attachments = override ? [] : [...pendingAttachments];
  if (!override && [...arriving].some((arrival) => arrival.sessionId === state.sessionId)) {
    toast('Attachments are still being copied — wait for them to finish');
    return;
  }
  if (!text.trim() && attachments.length === 0) return;
  if (isChristmasEnabled() && hasChristmasKeyword(text)) {
    triggerChristmasBurst('Merry Christmas! Wishing you a magical holiday!');
  }
  if (hasNoProvidersConfigured() || (state.workspace && state.connections.length === 0 && state.models.length === 0)) {
    toast('No provider configured — open Settings → Model providers or sign in', 'error');
    return;
  }
  const creatingSession = state.sessionId == null;
  if (creatingSession && draftSessionCreation) return;
  const view = ensureSessionView(state.sessionId);
  sendingViews.add(view);
  if (!override) {
    composerInput!.value = '';
    composerAutoGrow?.();
    surface.draft = '';
    clearPendingAttachments();
  }
  const sentAt = Date.now();
  const userBubble = addMessageBubble(view, 'user', text.trim(), attachments, sentAt);
  scrollTranscript(view, true);
  // A message typed while the turn runs steers it: seal the current assistant bubble and continue
  // in a new one below the user message, but keep the turn's original start time.
  const steering = view.status === 'running' || state.status === 'running';
  const startedAt = steering && view.turnClock ? view.turnClock.startedAt : sentAt;
  const waitingMs = steering && view.turnClock ? view.turnClock.waitingMs : 0;
  if (steering && view.turnClock?.chip) {
    view.turnClock.chip.textContent = `Steered · ${formatElapsed(Date.now() - startedAt)}`;
    view.turnClock.chip.classList.remove('busy');
  }
  resetStreaming(view);
  stopTurnClock(view);
  view.turnClock = { startedAt, tick: null, chip: null, waitingMs };
  // Open the turn bubble right away: the first engine event can be a full model round trip away, and
  // until then the ticking "Running · Ns" chip is the only sign of life (the CLI spinner works the same way).
  ensureStreaming(view);
  const parts: Array<{ type: string; text?: string; path?: string }> = [];
  if (text.trim()) parts.push({ type: 'text', text: text.trim() });
  for (const attachment of attachments) parts.push({ type: attachment.kind, path: attachment.path });

  const rollback = (): void => {
    discardEmptyTurnBubble(view);
    resetStreaming(view);
    stopTurnClock(view);
    userBubble.remove();
    if (creatingSession && state.sessionId == null && view === activeSessionView() && view.transcript.childElementCount === 0) {
      showBlankHint();
    }
    if (override || mountedView !== view || activeSessionView() !== view) return;
    if (composerInput && !composerInput.value.trim() && text.trim()) {
      composerInput.value = text;
      composerAutoGrow?.();
      surface.draft = text;
    }
    if (attachments.length) {
      for (const attachment of attachments) {
        if (!pendingAttachments.some((entry) => entry.path === attachment.path)) pendingAttachments.push(attachment);
      }
      renderComposerAttachments();
    }
  };

  try {
    let targetSessionId = state.sessionId;
    if (creatingSession) {
      targetSessionId = await startNewSession(text.trim() || baseNameOf(attachments[0]?.path ?? ''));
    }
    if (!targetSessionId) {
      rollback();
      return;
    }
    const sent = await call('session/send', { sessionId: targetSessionId, parts, turnId: `d-${crypto.randomUUID()}` });
    if (!sent) {
      rollback();
      return;
    }
    if (steering) view.steeredHere = true;
    syncSendButton();
  } catch (error) {
    rollback();
    toast(`✗ send failed: ${error instanceof Error ? error.message : String(error)}`, 'error');
  } finally {
    sendingViews.delete(view);
  }
}

// ---------- live events ----------

function ensureStreaming(view: SessionView): StreamingState {
  if (!view.streaming) {
    const wrapper = el('div', 'msg assistant');
    wrapper.append(messageRoleLine('assistant', view.turnClock?.startedAt ?? Date.now(), view.agentLabel));
    const bubble = el('div', 'bubble md');
    const body = el('div', 'md-body');
    bubble.append(body);
    wrapper.append(bubble);
    view.transcript.append(wrapper);
    view.streaming = { view, text: '', renderedText: '', renderTimer: null, bubble, body, reasoningToggle: null, reasoningScroller: null, reasoningBlocks: [], activeReasoning: null, reasoningTotalMs: 0, reasoningTick: null, reasoningLiveStart: null, chips: null, panels: null, toolsPanel: null, toolsToggle: null, tools: [], compressionToggle: null, compressionRows: 0, taskToggle: null, toolUses: null, artifacts: [] };
    ensureAssistBlock(view.streaming);
    // A rich card emitted mid-turn seals the bubble it arrived under; the turn status rides along
    // onto this new message's role line so "Running · Ns" keeps ticking next to the live output.
    const clockChip = view.turnClock?.chip;
    const role = wrapper.querySelector('.role');
    if (clockChip && !clockChip.isConnected && role) role.append(clockChip);
    scrollTranscript(view);
  }
  return view.streaming;
}

/**
 * Re-renders the markdown body on a coalescing timer while text streams in. Deliberately not
 * requestAnimationFrame: Chromium produces no frames for a window it treats as occluded (Windows
 * native occlusion tracking can flag even a visible window), so a frame-gated render strands the tail
 * of a reply until the window is switched away and back. Timers keep running in that state and the
 * turn-end flush repaints the final text synchronously.
 */
function renderStreamingMarkdown(current: StreamingState): void {
  if (current.renderTimer != null) return;
  current.renderTimer = setTimeout(() => {
    current.renderTimer = null;
    flushStreamingMarkdown(current);
  }, STREAM_RENDER_INTERVAL_MS);
}

/** Paints all accumulated text now; also the end-of-turn path, so the last chunks can never be lost. */
function flushStreamingMarkdown(current: StreamingState, final = false): void {
  if (current.renderTimer != null) {
    clearTimeout(current.renderTimer);
    current.renderTimer = null;
  }
  if (current.renderedText === current.text && (!final || !current.renderedStreaming)) return;
  renderMarkdownInto(current.body, current.text, { streaming: !final });
  current.renderedText = current.text;
  current.renderedStreaming = !final;
  if (current.view.backend === 'local') syncBubbleArtifacts(current.bubble, current.artifacts);
  const wrapper = current.bubble.parentElement;
  if (wrapper && current.text.trim()) attachMessageCopy(wrapper, () => current.text);
  scrollTranscript(current.view);
}

/** Focus/visibility is where Chromium resumes producing frames — repaint anything still buffered. */
function flushLiveRenders(): void {
  for (const view of views.values()) {
    const current = view.streaming;
    if (!current) continue;
    for (const block of current.reasoningBlocks) flushReasoningRender(block);
    flushStreamingMarkdown(current);
  }
}

/**
 * Tools chip spins while any tool in this message still runs. Recomputed from the DOM so it
 * stays right across turns, cancellations, and interleaved text.
 */
function refreshToolsBusy(sample: HTMLElement | null | undefined): void {
  const msg = sample?.closest('.msg');
  const chip = msg?.querySelector('.tools-chip');
  if (!chip) return;
  chip.classList.toggle('busy', Boolean(msg?.querySelector('.tool-entry .tool-status.running')));
}

/** A tool still "running" at turn end was interrupted (cancel/deny) — no result will arrive. */
function resolveStaleToolStatuses(wrapper: HTMLElement | null): void {
  if (!wrapper) return;
  for (const status of wrapper.querySelectorAll('.tool-status.running')) {
    status.textContent = 'cancelled';
    status.className = 'tool-status';
  }
  refreshToolsBusy(wrapper);
}

/** The chips row stays pinned at the top of the bubble; expanded content renders below it. */
function ensureAssistBlock(current: StreamingState): { chips: HTMLElement; panels: HTMLElement } {
  if (!current.chips || !current.panels) {
    const bubble = current.bubble;
    current.chips = el('div', 'assist-chips');
    current.panels = el('div', 'assist-panels');
    bubble.prepend(current.panels);
    bubble.prepend(current.chips);
    ensureTurnStatusChip(current);
  }
  return { chips: current.chips, panels: current.panels };
}

/** The turn status sits on the assistant role line, next to the timestamp: it describes the whole turn, not a content chip. */
function ensureTurnStatusChip(current: StreamingState): void {
  const clock = activeTurnClock(current.view);
  if (clock.chip) return;
  const chip = el('span', 'turn-status busy');
  clock.chip = chip;
  const role = current.bubble.parentElement?.querySelector('.role');
  if (role) role.append(chip);
  startTurnTick(current.view, clock);
}

/**
 * A chip toggle with its panel. The collapse footer stays at the end of the expanded content, so a
 * long panel (thinking, tool output) can be closed without scrolling back up to the chip.
 */
function formatSeconds(ms: number): string {
  if (ms >= 60000) return formatElapsed(ms);
  const seconds = ms / 1000;
  return seconds >= 10 ? `${Math.round(seconds)}s` : `${Math.round(seconds * 10) / 10}s`;
}

/**
 * Desktop stays shallow: tool calls accumulate behind one "Tool use (n)" chip next to the
 * thinking chip instead of one transcript row per call; each tool is a single expandable line.
 */
function ensureToolPanel(current: StreamingState): HTMLElement {
  if (!current.toolsPanel) {
    const { chips, panels } = ensureAssistBlock(current);
    const toggle = createAssistToggle('Tool use');
    toggle.chip.classList.add('tools-chip');
    current.toolsToggle = toggle;
    current.toolsPanel = toggle.body;
    chips.append(toggle.chip);
    panels.append(toggle.panel);
  }
  return current.toolsPanel;
}

/** "Tool use (n · k nested) · 12m" — roots are the time axis; nested calls ride inside their parent's duration. */
function updateToolsLabel(view: SessionView): void {
  const current = view.streaming;
  if (!current?.toolsToggle) return;
  const callIds = new Set(current.tools.map((tool) => tool.callId));
  const roots = current.tools.filter((tool) => !tool.parentCallId || !callIds.has(tool.parentCallId));
  const nested = current.tools.length - roots.length;
  const now = Date.now();
  let total = 0;
  for (const tool of roots) {
    total += tool.durationMs ?? (tool.status === 'running' && tool.startedAt ? now - tool.startedAt : 0);
  }
  for (const tool of current.tools) {
    if (tool.status === 'running' && tool.startedAt && tool.durationNode) {
      tool.durationNode.textContent = formatSpan(now - tool.startedAt);
    }
  }
  const nestedLabel = nested ? ` · ${nested} nested` : '';
  current.toolsToggle.setLabel(`Tool use (${roots.length}${nestedLabel})${total > 0 ? ` · ${formatSpan(total)}` : ''}`);
}

function appendToolStart(view: SessionView, event: any): void {
  const current = ensureStreaming(view);
  const parentCallId = typeof event.parentCallId === 'string' && event.parentCallId ? event.parentCallId : null;
  const parent = parentCallId ? view.toolMap.get(parentCallId) : undefined;
  const tool: UiTool = {
    callId: event.callId,
    name: event.toolName ?? 'tool',
    status: 'running',
    startedAt: Date.now(),
    parentCallId,
  };
  const entry = liveToolEntryView(tool.name, event.arguments, event.toolType);
  tool.node = entry.node;
  tool.statusNode = entry.statusNode;
  tool.resultNode = entry.resultNode;
  tool.durationNode = entry.durationNode;
  tool.childrenNode = entry.childrenNode;
  tool.setChildCount = entry.setChildCount;
  if (parent?.childrenNode) {
    const childrenNode = parent.childrenNode;
    const panel = parent.node?.closest('.assist-panel-body') as HTMLElement | null;
    const append = (): void => {
      childrenNode.hidden = false;
      childrenNode.append(entry.node);
    };
    if (panel) appendFollowing(panel, append);
    else append();
    parent.childCount = (parent.childCount ?? 0) + 1;
    parent.setChildCount?.(parent.childCount);
    tool.node.classList.add('tool-entry-child');
    // A background subagent can outlive its own turn: its later calls nest under the old row but
    // must not inflate the current bubble's count.
    if (parent.node?.closest('.assist-panel-body') === current.toolsPanel) current.tools.push(tool);
  } else {
    if (parentCallId) tool.node.classList.add('tool-entry-orphan');
    const panel = ensureToolPanel(current);
    appendFollowing(panel, () => panel.append(entry.node));
    current.tools.push(tool);
  }
  refreshToolsBusy(entry.node);
  updateToolsLabel(view);
  const useKind = toolUseKind(tool.name, event.toolType);
  if (useKind) recordToolUse(current, useKind, toolUseLabel(useKind, tool.name, event.arguments));
  view.toolMap.set(tool.callId, tool);
  scrollTranscript(view);
}

/** One chip per tool origin next to thinking / tool use; expanding lists everything called this turn. */
function recordToolUse(current: StreamingState, kind: ToolUseKind, text: string): void {
  const { chips, panels } = ensureAssistBlock(current);
  if (!current.toolUses) current.toolUses = new Map();
  recordToolUseChip(chips, panels, current.toolUses, kind, text);
}

interface CompressionFacts {
  beforeCount: number;
  afterCount: number;
  contextTokens?: number;
  afterContextTokens?: number;
  maxContextTokens?: number;
  triggerThreshold?: number;
}

function compressionRowText(facts: CompressionFacts): string {
  const parts = [`${facts.beforeCount.toLocaleString()} → ${facts.afterCount.toLocaleString()} messages`];
  if (facts.contextTokens !== undefined && facts.maxContextTokens) {
    const used = Math.round(facts.contextTokens / facts.maxContextTokens * 100);
    if (facts.afterContextTokens !== undefined) {
      const afterUsed = Math.round(facts.afterContextTokens / facts.maxContextTokens * 100);
      parts.push(`${facts.contextTokens.toLocaleString()} → ${facts.afterContextTokens.toLocaleString()} tokens`);
      parts.push(`${used}% → ${afterUsed}% of ${facts.maxContextTokens.toLocaleString()}`);
    } else {
      parts.push(`${facts.contextTokens.toLocaleString()} / ${facts.maxContextTokens.toLocaleString()} tokens`);
      parts.push(`${used}%`);
    }
    if (facts.triggerThreshold !== undefined) {
      parts[parts.length - 1] += ` (trigger ${Math.round(facts.triggerThreshold * 100)}%)`;
    }
  }
  return parts.join(' · ');
}

function compressionRow(facts: CompressionFacts): HTMLElement {
  return el('div', 'compression-row', compressionRowText(facts));
}

/** Compression is turn metadata: it rides in the chips row next to Thinking / Tool use, not as a notice line. */
function appendCompression(view: SessionView, event: any): void {
  const current = ensureStreaming(view);
  if (!current.compressionToggle) {
    const { chips, panels } = ensureAssistBlock(current);
    const toggle = createAssistToggle('Compression');
    toggle.chip.classList.add('compression-chip');
    current.compressionToggle = toggle;
    chips.append(toggle.chip);
    panels.append(toggle.panel);
  }
  current.compressionRows += 1;
  current.compressionToggle.body.append(compressionRow({
    beforeCount: Number(event.before_count),
    afterCount: Number(event.after_count),
    contextTokens: numeric(event.context_tokens),
    afterContextTokens: numeric(event.after_context_tokens),
    maxContextTokens: numeric(event.max_context_tokens),
    triggerThreshold: numeric(event.trigger_threshold),
  }));
  current.compressionToggle.setLabel(`Compression (${current.compressionRows})`);
  scrollTranscript(view);
}

function numeric(value: unknown): number | undefined {
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : undefined;
}

/** Where a memory report lands: the view's live message, else its newest assistant message. */
function memoryWrapper(view: SessionView): HTMLElement | null {
  if (view.streaming) return view.streaming.bubble.parentElement;
  const messages = view.transcript.querySelectorAll('.msg.assistant');
  return messages.length ? (messages[messages.length - 1] as HTMLElement) : null;
}

/** Creates the chips row and panel for a message that has none yet (history-loaded messages). */
function ensureMemoryUi(wrapper: HTMLElement): MemoryUi {
  const existing = memoryUi.get(wrapper);
  if (existing) return existing;
  let chips = wrapper.querySelector('.assist-chips') as HTMLElement | null;
  let panels = wrapper.querySelector('.assist-panels') as HTMLElement | null;
  if (!chips || !panels) {
    const bubble = (wrapper.querySelector('.bubble') as HTMLElement | null) ?? wrapper;
    panels = el('div', 'assist-panels');
    chips = el('div', 'assist-chips');
    bubble.prepend(panels);
    bubble.prepend(chips);
  }
  const toggle = createAssistToggle('Memory');
  toggle.chip.classList.add('memory-chip');
  chips.append(toggle.chip);
  panels.append(toggle.panel);
  const list = el('div', 'memory-runs');
  toggle.body.append(list);
  const ui: MemoryUi = { toggle, list, runs: [] };
  memoryUi.set(wrapper, ui);
  return ui;
}

function memoryRunMeta(run: MemoryRun): string {
  const parts: string[] = [run.trigger === 'EXPLICIT' ? 'requested' : 'automatic'];
  if (run.running) {
    parts.push('running…');
  } else if (run.durationMs != null) {
    parts.push(formatSpan(run.durationMs));
  }
  if (!run.running && run.cursor != null) parts.push(`cursor ${run.cursor}`);
  return `Memory extraction · ${parts.join(' · ')}`;
}

function memoryRow(action: 'added' | 'updated', path: string): HTMLElement {
  const row = el('div', 'memory-row');
  row.append(el('span', `memory-badge ${action}`, action));
  row.append(el('span', 'memory-path', path));
  return row;
}

function renderMemoryRuns(ui: MemoryUi): void {
  ui.list.replaceChildren();
  for (const run of ui.runs) {
    const block = el('div', 'memory-run');
    block.append(el('div', 'memory-meta', memoryRunMeta(run)));
    if (run.running) {
      block.append(el('div', 'memory-empty', 'Extracting…'));
    } else if (!run.added.length && !run.updated.length) {
      block.append(el('div', 'memory-empty', 'No knowledge changes.'));
    } else {
      for (const path of run.added) block.append(memoryRow('added', path));
      for (const path of run.updated) block.append(memoryRow('updated', path));
    }
    if (run.note) {
      block.append(el('div', 'memory-section', 'Summary'));
      block.append(el('pre', 'memory-note', run.note));
    }
    ui.list.append(block);
  }
  const extracted = ui.runs.reduce((sum, run) => sum + run.added.length + run.updated.length, 0);
  const running = ui.runs.some((run) => run.running);
  ui.toggle.setLabel(extracted > 0 && !running ? `Memory (${extracted})` : 'Memory');
  ui.toggle.chip.classList.toggle('busy', running);
}

function memoryPathList(value: unknown): string[] {
  return Array.isArray(value) ? value.filter((entry): entry is string => typeof entry === 'string') : [];
}

/**
 * Engine event for a memory extraction run: the chip appears when the run starts and is filled
 * with the kept knowledge files when it completes.
 */
function handleMemoryEvent(view: SessionView, event: any): void {
  let data: any;
  try {
    data = JSON.parse(event.data ?? '{}');
  } catch {
    return;
  }
  const runId = String(data.runId ?? '');
  const phase = String(data.phase ?? '').toUpperCase();
  const trigger = String(data.trigger ?? '').toUpperCase();
  if (phase === 'STARTED') {
    const wrapper = memoryWrapper(view);
    if (!wrapper) return;
    const ui = ensureMemoryUi(wrapper);
    const run: MemoryRun = {
      runId,
      trigger,
      running: true,
      durationMs: null,
      cursor: null,
      added: [],
      updated: [],
      note: null,
    };
    ui.runs.push(run);
    view.pendingMemoryRun = { wrapper, ui, run };
    renderMemoryRuns(ui);
    scrollTranscript(view);
    return;
  }
  if (phase !== 'COMPLETED') return;
  let entry = view.pendingMemoryRun && view.pendingMemoryRun.run.runId === runId ? view.pendingMemoryRun : null;
  // the message the run started on is gone (session reopened): attach to the current last message
  if (entry && !view.transcript.contains(entry.wrapper)) entry = null;
  if (!entry) {
    const wrapper = memoryWrapper(view);
    if (!wrapper) return;
    const ui = ensureMemoryUi(wrapper);
    const run: MemoryRun = {
      runId,
      trigger: '',
      running: true,
      durationMs: null,
      cursor: null,
      added: [],
      updated: [],
      note: null,
    };
    ui.runs.push(run);
    entry = { wrapper, ui, run };
  }
  const run = entry.run;
  run.running = false;
  run.trigger = trigger || run.trigger;
  run.durationMs = typeof data.durationMs === 'number' ? data.durationMs : null;
  run.cursor = typeof data.cursor === 'number' && data.cursor >= 0 ? data.cursor : null;
  run.added = memoryPathList(data.added);
  run.updated = memoryPathList(data.updated);
  run.note = typeof data.note === 'string' && data.note ? data.note : null;
  if (view.pendingMemoryRun === entry) view.pendingMemoryRun = null;
  renderMemoryRuns(entry.ui);
  scrollTranscript(view);
}

// ---------- tasks: background lifecycles and scheduled creations ----------
// Recognized tool results become rows under the message's "Tasks" chip, the same shape as tool use:
// a background task (task / run_bash_command with run_in_background) starts "running" and the chip
// spins until its terminal task_status arrives — possibly turns later — then the row is resolved in
// place. A scheduled-task creation is a static record ("scheduled" + next run), never a spinner:
// the task fires later or on another day, so there is nothing running in this conversation.

const TASK_ENTRY_STATUS_CLASS: Record<string, string> = {
  running: 'running',
  completed: 'success',
  failed: 'failure',
};

function ensureTaskToggle(current: StreamingState): AssistToggle {
  if (!current.taskToggle) {
    const { chips, panels } = ensureAssistBlock(current);
    const toggle = createAssistToggle('Tasks');
    toggle.chip.classList.add('tasks-chip');
    current.taskToggle = toggle;
    chips.append(toggle.chip);
    panels.append(toggle.panel);
  }
  return current.taskToggle;
}

function taskStatusClass(status: string): string {
  return TASK_ENTRY_STATUS_CLASS[status] ?? '';
}

/** The chip spins while any row in this message is still running (same rule as the tools chip). */
function refreshTasksBusy(sample: HTMLElement | null | undefined): void {
  const msg = sample?.closest('.msg');
  const chip = msg?.querySelector('.tasks-chip');
  if (!chip) return;
  chip.classList.toggle('busy', Boolean(msg?.querySelector('.task-entry .task-status.running')));
}

function applyTaskStatus(task: UiTask, status: string): void {
  task.status = status;
  task.statusNode.textContent = status;
  task.statusNode.className = `task-status ${taskStatusClass(status)}`.trim();
  refreshTasksBusy(task.node);
}

function appendTaskEntry(view: SessionView, name: string, desc: string, status: string, detail: string): UiTask {
  const current = ensureStreaming(view);
  const toggle = ensureTaskToggle(current);
  const entry = el('div', 'task-entry');
  const head = el('button', 'task-entry-head') as HTMLButtonElement;
  const chevron = el('span', 'tool-chevron', '▸');
  head.append(chevron, el('span', 'tool-name', name));
  if (desc) head.append(el('span', 'tool-desc', desc));
  const statusNode = el('span', `task-status ${taskStatusClass(status)}`.trim(), status);
  head.append(statusNode);
  const body = el('div', 'tool-entry-body');
  body.hidden = true;
  if (detail) body.append(el('pre', undefined, detail));
  head.onclick = () => {
    body.hidden = !body.hidden;
    chevron.textContent = body.hidden ? '▸' : '▾';
  };
  entry.append(head, body);
  toggle.body.append(entry);
  toggle.setLabel(`Tasks (${toggle.body.childElementCount})`);
  const task: UiTask = { status, node: entry, statusNode };
  refreshTasksBusy(entry);
  return task;
}

/** Resolves the async launch (status async_launched whose payload names the task and its output). */
function recognizeAsyncLaunch(view: SessionView, result: string): void {
  if (!result.includes('<task-notification>')) return;
  const taskId = xmlTag(result, 'task-id');
  if (!taskId || view.taskMap.has(taskId)) return;
  const detail = [
    `task id: ${taskId}`,
    xmlTag(result, 'output-ref') ? `output: ${xmlTag(result, 'output-ref')}` : null,
  ].filter(Boolean).join('\n');
  const task = appendTaskEntry(view, xmlTag(result, 'task-type') ?? 'task', xmlTag(result, 'task-description') ?? '', 'running', detail);
  view.taskMap.set(taskId, task);
  downgradeDuplicateTaskNotes(view, taskId);
  // the task can finish before its launch result arrives — apply the parked terminal status
  const pending = view.pendingTaskStatus.get(taskId);
  if (pending) {
    view.pendingTaskStatus.delete(taskId);
    applyTaskStatus(task, pending);
  }
}

/** Parses the "key: value" lines of a tool result (continuation lines belong to the last key). */
function textFields(text: string): Record<string, string> {
  const fields: Record<string, string> = {};
  let lastKey: string | null = null;
  for (const line of text.split(/\r?\n/)) {
    const match = /^([a-z_]+): ?(.*)$/.exec(line);
    if (match && !(match[1] in fields)) {
      fields[match[1]] = match[2];
      lastKey = match[1];
    } else if (lastKey && line.trim()) {
      fields[lastKey] += `\n${line}`;
    }
  }
  return fields;
}

/** Resolves a scheduled_task creation into a static record: name + cron, next run in the details. */
function recognizeScheduledCreation(view: SessionView, result: string): void {
  const fields = textFields(result);
  const id = fields.id ?? '';
  if (id && view.taskMap.has(`scheduled:${id}`)) return;
  const detail = [
    id ? `id: ${id}` : null,
    fields.next_run_at ? `next run: ${fields.next_run_at}` : null,
    fields.timezone ? `timezone: ${fields.timezone}` : null,
    fields.input ? `input: ${fields.input}` : null,
  ].filter(Boolean).join('\n');
  const task = appendTaskEntry(view, fields.name ?? 'scheduled task', fields.cron_expression ?? '', 'scheduled', detail);
  if (id) view.taskMap.set(`scheduled:${id}`, task);
}

/** Terminal task_status: resolve the row its launch created, or park it until that launch arrives. */
function handleTaskStatusEvent(view: SessionView, event: any): void {
  const taskId = typeof event.taskId === 'string' ? event.taskId : '';
  const status = typeof event.status === 'string' ? event.status : '';
  if (!taskId || !status) return;
  const task = view.taskMap.get(taskId);
  if (!task) {
    view.pendingTaskStatus.set(taskId, status);
    return;
  }
  applyTaskStatus(task, status);
  downgradeDuplicateTaskNotes(view, taskId);
}

/** A dead engine took its background tasks down: no terminal status will ever arrive. */
function resolveStaleTaskStatuses(view: SessionView): void {
  for (const statusNode of view.root.querySelectorAll('.task-entry .task-status.running')) {
    statusNode.textContent = 'cancelled';
    statusNode.className = 'task-status';
  }
  for (const chip of view.root.querySelectorAll('.tasks-chip.busy')) chip.classList.remove('busy');
}

/**
 * The terminal notification would show twice once this view holds the task's live row (history
 * rendering and buffered event replay can overlap): keep the row, drop the duplicate note.
 */
function downgradeDuplicateTaskNotes(view: SessionView, taskId: string): void {
  for (const note of view.transcript.querySelectorAll('.task-note')) {
    if ((note as HTMLElement).dataset.taskId === taskId) note.remove();
  }
}

function updateToolResult(view: SessionView, event: any): void {
  if (view.backend === 'local') {
    if (event.status === 'async_launched' && typeof event.result === 'string') {
      recognizeAsyncLaunch(view, event.result);
    } else if (event.toolName === 'scheduled_task' && typeof event.result === 'string' && event.result.startsWith('Scheduled task created')) {
      recognizeScheduledCreation(view, event.result);
    }
  }
  const tool = view.toolMap.get(event.callId);
  if (!tool) return;
  tool.status = event.status ?? 'done';
  if (typeof event.durationMs === 'number') {
    tool.durationMs = event.durationMs;
    if (tool.durationNode) tool.durationNode.textContent = formatSpan(event.durationMs);
  }
  if (tool.statusNode) {
    tool.statusNode.textContent = tool.status;
    tool.statusNode.className = `tool-status ${tool.status === 'success' ? 'success' : tool.status === 'failure' ? 'failure' : ''}`;
  }
  refreshToolsBusy(tool.node);
  if (tool.resultNode && event.result) {
    const resultNode = tool.resultNode;
    const result = event.result;
    const append = (): void => {
      resultNode.textContent = prettyJson(result);
      resultNode.style.display = 'block';
    };
    const panel = tool.node?.closest('.assist-panel-body') as HTMLElement | null;
    if (panel) appendFollowing(panel, append);
    else append();
  }
  updateToolsLabel(view);
  const artifact = view.backend === 'local' ? artifactByCallId.get(event.callId) : undefined;
  if (artifact) appendToolThumbnail(tool, artifact);
  scrollTranscript(view);
}

/** A generated image/video preview inside its tool card, once the artifact event has named it. */
function appendToolThumbnail(tool: UiTool, entry: ArtifactEntry): void {
  const body = tool.resultNode?.parentElement;
  if (!body || body.querySelector('.tool-artifact-thumb')) return;
  const thumb = el('div', 'tool-artifact-thumb');
  const type = artifactContentType(entry);
  if (type.startsWith('image/') && type !== 'image/svg+xml') {
    const url = artifactUrl(entry.path, artifactVersion(entry));
    const img = el('img') as HTMLImageElement;
    img.src = url;
    img.alt = entry.name;
    img.loading = 'lazy';
    img.dataset.artifactPath = entry.path;
    img.dataset.imageName = entry.name;
    img.dataset.imageSize = String(entry.size || 0);
    img.onerror = () => {
      if (img.isConnected) img.replaceWith(el('span', 'tool-artifact-icon', '▤'));
    };
    thumb.append(img);
    thumb.onclick = () => openImageLightbox({
      src: img.currentSrc || url,
      name: entry.name,
      size: entry.size,
      workspace: state.workspace,
      relativePath: entry.path,
      imgEl: img,
    }, imageViewerCallbacks(true));
  } else {
    thumb.append(el('span', 'tool-artifact-icon', entry.kind === 'video' ? '▶' : '▤'), el('span', undefined, entry.name));
    thumb.onclick = () => openArtifactInDock(entry);
  }
  body.append(thumb);
}

function approvalsOf(sessionId: string | null): WaitingApproval[] {
  return waitingApprovals.filter((approval) => sameWorkspacePath(approval.workspace, state.workspace) && approval.sessionId === sessionId);
}

/** Shows the session's oldest waiting approval, one at a time; answering it brings up the next. */
function renderApprovalBar(view: SessionView): void {
  if (view.backend !== 'local') return;
  const waiting = approvalsOf(view.sessionId);
  if (view.approvalBar?.id !== waiting[0]?.id) {
    view.approvalBar?.root.remove();
    view.approvalBar = waiting[0] ? buildApprovalBar(waiting[0]) : null;
    if (view.approvalBar) view.root.append(view.approvalBar.root);
  }
  if (view.approvalBar) view.approvalBar.position.textContent = waiting.length > 1 ? `1 of ${waiting.length}` : '';
  if (view.sessionId === state.sessionId) syncTraceApproval();
}

function buildApprovalBar(approval: WaitingApproval): NonNullable<SessionView['approvalBar']> {
  const root = el('div', 'approval-bar');
  const asker = approval.taskName ?? approval.taskId;
  const rule = approval.suggestedPattern ? ` · suggested rule ${approval.suggestedPattern}` : '';
  const title = el('div', 'approval-title', `⚠ ${asker ? `Subagent “${asker}” · ` : ''}${approval.toolName} needs approval${rule}`);
  const position = el('span', 'approval-position');
  title.append(position);
  const actions = el('div', 'approval-actions');
  const setDisabled = (disabled: boolean): void => {
    for (const button of actions.querySelectorAll('button')) button.disabled = disabled;
  };
  const sessionLabel = approval.toolName === 'write_file' || approval.toolName === 'edit_file'
    ? 'Allow file edits for session'
    : `Allow ${approval.toolName} for session`;
  const choices: Array<[string, string]> = [
    ['Allow once', 'APPROVE'],
    [sessionLabel, 'APPROVE_SESSION'],
    ['Always allow', 'APPROVE_ALWAYS'],
    ['Deny', 'DENY'],
    ['Always deny', 'DENY_ALWAYS'],
  ];
  for (const [label, decision] of choices) {
    const button = el('button', `btn small${decision.startsWith('DENY') ? ' danger' : ''}`, label);
    button.onclick = async () => {
      setDisabled(true);
      const payload: Record<string, unknown> = { sessionId: approval.sessionId, callId: approval.callId, decision };
      if (approval.approvalId) payload.approvalId = approval.approvalId;
      const answered = await call('session/approve', payload);
      if (!answered) setDisabled(false);
    };
    actions.append(button);
  }
  root.append(title, el('pre', undefined, prettyJson(approval.arguments)), actions);
  // The next request lands where the last one was answered: a double click must not answer both.
  setDisabled(true);
  setTimeout(() => setDisabled(false), APPROVAL_ARM_MS);
  return { id: approval.id, root, position };
}

function syncTraceApproval(): void {
  const waiting = approvalsOf(state.sessionId);
  tracePane?.setApproval(waiting[0]?.toolName ?? null, waiting.length - 1);
}

/** Mirrors the setting, so texts about restarts tell what will really happen. */
let continueInterrupted = true;
/** Newest report already shown; the pushed event and the start-up query deliver the same one. */
let lastResumeReport = 0;

function showInterruptedBar(view: SessionView, taskRunId: string): void {
  removeInterruptedBar(view);
  const bar = el('div', 'interrupted-bar');
  const button = el('button', 'btn small', 'Continue') as HTMLButtonElement;
  button.onclick = async () => {
    button.disabled = true;
    const result = await call('session/continue', { sessionId: view.sessionId, taskRunId, manual: true });
    if (result?.status === 'continued' || result?.reason === 'superseded') removeInterruptedBar(view);
    else button.disabled = false;
  };
  bar.append(el('span', undefined, 'This session was still working when core-ai stopped.'), button);
  view.interruptedBar = bar;
  view.root.append(bar);
}

function removeInterruptedBar(view: SessionView): void {
  view.interruptedBar?.remove();
  view.interruptedBar = null;
}

function showResumeReport(report: ResumeReport | null): void {
  if (!report || report.id <= lastResumeReport) return;
  lastResumeReport = report.id;
  const name = (run: { title: string | null; sessionId: string }): string => run.title || run.sessionId;
  if (report.failed.length) {
    toast(report.failed.length === 1
      ? `Could not continue “${name(report.failed[0])}”: ${report.failed[0].error}`
      : `Could not continue ${report.failed.length} interrupted sessions`, 'error');
  } else if (report.continued.length) {
    toast(report.continued.length === 1
      ? `Continuing “${name(report.continued[0])}”`
      : `Continuing ${report.continued.length} interrupted sessions`);
  }
}

function applyComposerStatus(status: string): void {
  const wasRunning = state.status === 'running';
  state.status = status.toLowerCase();
  const isRunning = state.status === 'running';
  tracePane?.setRunning(state.sessionId, isRunning);
  syncSendButton();
  if (wasRunning !== isRunning) {
    renderComposerControls();
    updateChatHeader();
  }
}

/** The composer mirrors whichever session window is on screen. */
function setViewStatus(view: SessionView, status: string): void {
  view.status = status.toLowerCase();
  // Cards answer with the next user message: a running turn must not accept them (the web renderer
  // disables the same controls), and an idle view must give them back.
  const busy = view.status === 'running';
  if (busy) removeInterruptedBar(view);
  for (const card of view.cards) card.setBusy(busy);
  if (view === mountedView) applyComposerStatus(view.status);
}

/** Moves a row to the top of the sidebar; true when it was not already there. */
function promoteSessionRow(row: SessionRow): boolean {
  const index = state.sessions.indexOf(row);
  if (index <= 0) return false;
  state.sessions.splice(index, 1);
  state.sessions.unshift(row);
  restoredRows.delete(row.sessionId);
  return true;
}

/** Updates the sidebar row of whichever session the event belongs to; the viewed one drives the chip. */
function handleStatusEvent(event: any): void {
  const status = String(event.status ?? 'idle').toLowerCase();
  let rowChanged = false;
  if (event.sessionId) {
    sessionStatus.set(event.sessionId, status);
    const row = state.sessions.find((session) => session.sessionId === event.sessionId);
    if (row && row.status !== status) {
      row.status = status;
      rowChanged = true;
    }
    // A starting turn is a session's newest activity, but its snapshot is only dated when the turn
    // saves: promote the row now instead of waiting for the listing refresh at turn end.
    if (row && status === 'running') rowChanged = promoteSessionRow(row) || rowChanged;
  }
  const view = findSessionView(typeof event.sessionId === 'string' ? event.sessionId : state.sessionId);
  if (view) setViewStatus(view, status);
  // A fresh turn re-arms the artifact & browser auto-expand, even if the user collapsed them last turn.
  if (status === 'running' && typeof event.sessionId === 'string') {
    const targetSurface = surfaces.get(event.sessionId);
    targetSurface.artifactDismissedForTurn = false;
    targetSurface.browserDismissedForTurn = false;
  }
  if (rowChanged) {
    renderSessionItems();
  }
}

/** Mirrors the CLI cost format: trailing zeros trimmed ($0.003, $1.25). */
function formatCostUsd(cost: number): string {
  return `$${cost.toFixed(6).replace(/0+$/, '').replace(/\.$/, '')}`;
}

function handleSessionEvent(event: any): void {
  if (!event) return;
  // status changes are tracked for EVERY session in this workspace, so the sidebar can
  // spin the rows of sessions still working while the user looks at another one
  if (event.type === 'status_change') {
    handleStatusEvent(event);
    return;
  }
  // Events route to the session's own view — a background session keeps streaming, counting its
  // tools and ticking its clock while the user is looking somewhere else.
  const view = findSessionView(typeof event.sessionId === 'string' ? event.sessionId : state.sessionId);
  if (!view) return;
  if (!view.historyLoaded) {
    // the view is still loading its back-history; replay in order once it is rendered
    view.pendingEvents.push(event);
    return;
  }
  applySessionEvent(view, event);
}

let waitingApprovals: WaitingApproval[] = [];
const APPROVAL_ARM_MS = 500;

/** An unanswered approval ends its turn after a few minutes, so sessions that are not on screen stay listed. */
function renderApprovalNotice(): void {
  const chatVisible = state.nav === 'sessions' && state.sessionsTab === 'local';
  const waiting = waitingApprovals.filter((approval) => !chatVisible || !sameWorkspacePath(approval.workspace, state.workspace)
    || approval.sessionId !== state.sessionId);
  document.getElementById('approval-notice')?.remove();
  if (!waiting.length) return;
  const notice = el('div', 'approval-notice');
  notice.id = 'approval-notice';
  const listed = new Set<string>();
  for (const approval of waiting) {
    const wsKey = approval.workspaceKey ?? normalizeWorkspaceForMatch(approval.workspace);
    const session = `${wsKey}\n${approval.sessionId}`;
    if (listed.has(session)) continue;
    listed.add(session);
    const others = waiting.filter((other) => sameWorkspacePath(other.workspace, approval.workspace)
      && other.sessionId === approval.sessionId).length - 1;
    const local = sameWorkspacePath(approval.workspace, state.workspace);
    const row = el('button', 'approval-notice-row') as HTMLButtonElement;
    row.type = 'button';
    row.append(el('span', 'approval-notice-title', approval.title || 'A session'),
      el('span', 'approval-notice-detail', `${approval.toolName} needs approval${others ? ` · ${others} more` : ''}${local ? '' : ` · ${projectDisplayName(approval.workspace)}`}`));
    row.onclick = () => void openWorkspaceSession(approval.workspace, approval.sessionId);
    notice.append(row);
  }
  (document.getElementById('main') ?? document.body).append(notice);
}

function applySessionEvent(view: SessionView, event: any): void {
  switch (event.type) {
    case 'text_chunk': {
      const current = ensureStreaming(view);
      current.text += event.chunk ?? '';
      renderStreamingMarkdown(current);
      break;
    }
    case 'reasoning_chunk': {
      const current = ensureStreaming(view);
      let block = current.activeReasoning;
      if (!block) {
        block = beginReasoningBlock(current);
        current.activeReasoning = block;
        current.reasoningLiveStart = Date.now();
        startReasoningTick(current);
      }
      block.text += event.chunk ?? '';
      // The server may close a section with a flag on the same chunk stream; use its full text
      // only when a non-streaming provider never sent the body.
      const complete = typeof event.reasoning === 'string' ? event.reasoning : '';
      if (complete && block.text.length < complete.length && complete.startsWith(block.text)) {
        block.text = complete;
      }
      queueReasoningRender(block);
      if (event.final === true) {
        stopReasoningTick(current);
        sealActiveReasoning(current, typeof event.durationMs === 'number' ? event.durationMs : 0);
      }
      scrollTranscript(view);
      break;
    }
    case 'reasoning_complete': {
      const current = view.streaming;
      if (!current) break;
      const block = current.activeReasoning;
      if (!block) break;
      // The complete event carries the whole block; use it only to fill text that never streamed
      // (non-streaming providers). It must never replace an earlier block of the same turn.
      const complete = typeof event.reasoning === 'string' ? event.reasoning : '';
      if (complete && block.text.length < complete.length && complete.startsWith(block.text)) {
        block.text = complete;
      }
      stopReasoningTick(current);
      sealActiveReasoning(current, typeof event.durationMs === 'number' ? event.durationMs : 0);
      scrollTranscript(view);
      break;
    }
    case 'llm_first_token': {
      const clock = view.turnClock;
      const ttft = Number(event.ttft_ms ?? event.ttftMs);
      if (!clock || !Number.isFinite(ttft) || ttft <= 0) break;
      clock.waitingMs += ttft;
      renderTurnStatus(view);
      break;
    }
    case 'tool_start':
      if (view.backend === 'local') {
        trackBrowserUse(view, event);
        maybeAutoStartBrowser(view, event);
      }
      appendToolStart(view, event);
      break;
    case 'tool_result':
      if (view.backend === 'local') trackBrowserUse(view, event);
      updateToolResult(view, event);
      break;
    case 'turn_complete': {
      const assistantWrapper = view.streaming?.bubble.parentElement ?? null;
      if (view.backend === 'local') clearBrowserUse(view);
      resolveStaleToolStatuses(assistantWrapper);
      const hasContent = hasAssistantContent(assistantWrapper, view.streaming);
      finishTurnStatus(view, event);
      resetStreaming(view);
      // A turn that produced nothing leaves no bubble behind — the send-time placeholder goes away
      // and its summary (if any) falls back to a transcript line.
      if (assistantWrapper && !hasContent) assistantWrapper.remove();
      const keptWrapper = hasContent ? assistantWrapper : null;
      const cancelReason = typeof event.cancel_reason === 'string' && event.cancel_reason ? event.cancel_reason : undefined;
      const cancelDetail = typeof event.cancel_detail === 'string' && event.cancel_detail ? event.cancel_detail : undefined;
      const cancelText = cancelHeadline(cancelReason, cancelDetail);
      if (cancelText) {
        const banner = el('div', 'notice approval-cancel-notice', cancelText);
        if (keptWrapper) keptWrapper.append(banner);
        else view.transcript.append(banner);
      }
      const parts: string[] = [];
      if (event.interrupted) parts.push('interrupted by a restart');
      else if (cancelText) parts.push(cancelText);
      else if (event.cancelled) parts.push('turn cancelled');
      if (event.max_turns_reached) parts.push('max turns reached');
      const bits: string[] = [];
      if (typeof event.duration_ms === 'number') bits.push(formatElapsed(event.duration_ms));
      if (typeof event.waiting_ms === 'number' && event.waiting_ms > 0) bits.push(`Waiting · ${formatElapsed(event.waiting_ms)}`);
      if (event.input_tokens || event.output_tokens) {
        const input = Number(event.input_tokens ?? 0);
        const output = Number(event.output_tokens ?? 0);
        const cached = Number(event.cached_tokens ?? 0);
        bits.push(`${(input + output).toLocaleString()} tokens (↑ ${input.toLocaleString()} ↓ ${output.toLocaleString()}${cached > 0 ? ` ~${cached.toLocaleString()}` : ''})`);
      }
      if (event.cost_usd) bits.push(formatCostUsd(Number(event.cost_usd)));
      if (bits.length) parts.push(`✦ ${bits.join(' | ')}`);
      if (parts.length) {
        if (keptWrapper) appendTurnSummary(keptWrapper, parts.join(' · '));
        else view.transcript.append(turnSummaryElement(parts.join(' · ')));
        scrollTranscript(view);
      }
      if (view.backend === 'local') {
        const turnTail = turnTailActions();
        if (turnTail) (keptWrapper ?? view.transcript).append(turnTail);
        void refreshSessionList();
        void loadSummaries();
        // Artifact events are live-only; a turn can register files whose event never reached this
        // window (subagent run, rejected emission). Re-read the scan at the end of the visible turn
        // so the pane cannot stay one submission behind; an unchanged list does not re-render.
        if (view === mountedView && surface.dock === 'artifacts') void refreshArtifactBaseline();
        maybeApplyPendingEngineRestart(view);
      }
      break;
    }
    case 'compression':
      if (event.completed !== false) appendCompression(view, event);
      break;
    case 'plan_update': {
      renderPlanUpdate(view, event);
      break;
    }
    case 'custom':
      handleCustomEvent(view, event);
      break;
    case 'task_status':
      handleTaskStatusEvent(view, event);
      break;
    case 'environment_output_chunk': {
      const tool = view.toolMap.get(event.callId);
      if (tool?.resultNode) {
        tool.resultNode.style.display = 'block';
        tool.resultNode.textContent += event.chunk ?? '';
      }
      break;
    }
    case 'error': {
      // A failed turn ends with an error event instead of a turn_complete: end its UI state here,
      // or the turn chip keeps spinning and its tools stay "running" for a turn that never resumes.
      const assistantWrapper = view.streaming?.bubble.parentElement ?? null;
      if (view.backend === 'local') clearBrowserUse(view);
      resolveStaleToolStatuses(assistantWrapper);
      const hasContent = hasAssistantContent(assistantWrapper, view.streaming);
      failTurnStatus(view);
      resetStreaming(view);
      if (assistantWrapper && !hasContent) assistantWrapper.remove();
      appendNotice(`✗ ${event.message ?? 'error'}`, 'error', view.transcript);
      if (String(event.message ?? '').includes(CHATGPT_USAGE_URL)) view.transcript.lastElementChild?.append(manageUsageButton());
      if (view.backend === 'local') {
        void refreshSessionList();
        void loadSummaries();
        maybeApplyPendingEngineRestart(view);
      }
      break;
    }
    default:
      break;
  }
}

/**
 * A deferred engine reload (a setting changed mid-turn) waits for the viewed turn to end;
 * reloading while a background turn runs would kill it.
 */
function maybeApplyPendingEngineRestart(view: SessionView): void {
  if (!state.pendingEngineRestart) return;
  if (view !== mountedView) return;
  state.pendingEngineRestart = false;
  void restartWorkspaceEngine();
}

function handleCustomEvent(view: SessionView, event: any): void {
  if (view.backend === 'remote') {
    // Remote custom events are server-rendered cards; actions still travel as the next message,
    // which the remote composer owns, so the transcript side stays read-only.
    const card = parseRichCard(event.card);
    if (!card) return;
    const handle = createRichCard(card, {
      openLink: (url, event) => void openChatLink(url, event),
      resolveImage: (url) => resolveCardImageUrl(url),
      send: () => undefined,
    }, true);
    if (!handle) return;
    handle.setBusy(true);
    view.cards.push(handle);
    view.transcript.append(handle.root);
    scrollTranscript(view);
    return;
  }
  if (event.name === 'persistence') {
    handlePersistenceEvent(view, event);
    return;
  }
  if (event.name === 'artifact') {
    applyArtifactEvent(view, event);
    return;
  }
  if (event.name === 'memory') {
    handleMemoryEvent(view, event);
    return;
  }
  if (event.name === 'quick_replies') {
    renderQuickReplies(view, event);
    return;
  }
  // Any other event may carry the platform's generic card; without one it renders nothing here.
  const card = parseRichCard(event.card);
  if (!card) return;
  const handle = createRichCard(card, {
    openLink: (url, event) => void openChatLink(url, event),
    resolveImage: (url) => resolveCardImageUrl(url),
    send: (value) => sendCardResponse(view, value),
  }, view.status === 'running');
  if (!handle) return;
  // A card is a transcript block, not part of the reply: seal the bubble it interrupted so text that
  // follows starts below the card, and drop that bubble when the card was the turn's first output.
  const interrupted = view.streaming;
  if (interrupted) {
    const wrapper = interrupted.bubble.parentElement;
    const empty = !hasAssistantContent(wrapper, interrupted);
    resetStreaming(view);
    if (wrapper && empty) wrapper.remove();
  }
  view.cards.push(handle);
  view.transcript.append(handle.root);
  scrollTranscript(view);
}

/** A save failed (or recovered): keep the session-row marker and tell the user once. */
function handlePersistenceEvent(view: SessionView, event: any): void {
  let payload: any;
  try {
    payload = JSON.parse(event.data ?? '{}');
  } catch {
    return;
  }
  const row = state.sessions.find((session) => session.sessionId === view.sessionId);
  if (payload.status === 'failed') {
    if (row) row.persistenceFailed = true;
    renderSessionItems();
    toast(`Session not saved: ${payload.error ?? payload.reason ?? 'unknown error'}`, 'error');
  } else if (payload.status === 'ok') {
    if (row?.persistenceFailed) {
      row.persistenceFailed = false;
      renderSessionItems();
    }
  }
}

/** Standard quick-reply buttons: clicking one sends its value as the next user message. */
function renderQuickReplies(view: SessionView, event: any): void {
  let payload: any;
  try {
    payload = JSON.parse(event.data ?? '{}');
  } catch {
    return;
  }
  const options: any[] = Array.isArray(payload.options) ? payload.options : [];
  if (!options.length) return;
  const row = el('div', 'quick-replies');
  const buttons: HTMLButtonElement[] = [];
  for (const option of options) {
    const label = typeof option === 'string' ? option : (option.label ?? option.text ?? option.value ?? '');
    const value = typeof option === 'string' ? option : (option.value ?? option.label ?? option.text ?? '');
    if (!label) continue;
    const button = el('button', 'btn small', String(label));
    button.onclick = () => sendCardResponse(view, String(value));
    buttons.push(button);
    row.append(button);
  }
  if (!buttons.length) return;
  const busy = view.status === 'running';
  for (const button of buttons) button.disabled = busy;
  view.cards.push({ setBusy: (value) => { for (const button of buttons) button.disabled = value; } });
  view.transcript.append(row);
  scrollTranscript(view);
}

/** A card/quick-reply answer is the next user message — same send path as typed text, no attachments. */
function sendCardResponse(view: SessionView, value: string): void {
  if (!value.trim()) return;
  if (view !== mountedView || view.status === 'running') return;
  void sendCurrent({ text: value });
}

/**
 * Only the in-app protocol and https can load under the renderer CSP. A workspace path is rewritten
 * to the artifact protocol so an agent can point a card at an image it just generated.
 */
function resolveCardImageUrl(raw: string): string | null {
  const url = raw.trim();
  if (!url) return null;
  if (/^coreai-artifact:/i.test(url)) return url;
  if (/^data:image\//i.test(url)) return url;
  if (/^https:\/\//i.test(url)) return url;
  if (!state.workspace || !state.artifactBase) return null;
  const relative = workspaceRelativePath(state.workspace, decodePathRef(url));
  return relative ? artifactUrl(relative) : null;
}

// ---------- panels ----------

function panel(title: string, hint: string): { root: HTMLElement; body: HTMLElement } {
  const root = el('div', 'panel');
  root.append(el('h2', undefined, title));
  root.append(el('div', 'hint', hint));
  const body = el('div');
  root.append(body);
  return { root, body };
}

/** Muted one-liner with a spinner: panels paint this before their engine round trip settles. */
function loadingLine(text: string): HTMLElement {
  return el('div', 'loading-line', text);
}

const PANEL_TITLES: Record<string, string> = {
  schedules: 'Scheduled tasks',
  hub: 'Hub',
  skills: 'Skills',
  memory: 'Memory',
  plugins: 'Plugins',
  usage: 'Usage',
  settings: 'Settings',
};

/** The shell shown when a panel takes long enough for the click to feel unacknowledged. */
function loadingPanel(title: string): HTMLElement {
  const root = el('div', 'panel');
  root.append(el('h2', undefined, title));
  root.append(loadingLine('Loading…'));
  return root;
}

// ---------- scheduled tasks ----------

interface ScheduledTaskView {
  id: string;
  sessionId: string;
  sessionTitle?: string;
  workspace?: string;
  name?: string;
  cronExpression?: string;
  timezone?: string;
  input?: string;
  enabled?: boolean;
  nextRunAt?: string;
  lastRunAt?: string;
  lastRunStatus?: string;
  runCount?: number;
  disabledReason?: string;
  runs?: Array<Record<string, unknown>>;
}

let scheduleFilterWorkspace = 'all';
let scheduleEnabledOnly = false;
let selectedScheduleId: string | null = null;

async function renderSchedulesPanel(): Promise<HTMLElement> {
  const { root, body } = panel('Scheduled tasks', 'Session-bound tasks from every workspace. They execute while core-ai-desktop is running.');
  const controls = el('div', 'schedule-controls');
  const workspaceFilter = el('select', 'input');
  for (const [value, label] of [['all', 'All workspaces'], ['current', 'This workspace']]) {
    const option = el('option', undefined, label);
    option.value = value;
    workspaceFilter.append(option);
  }
  workspaceFilter.value = scheduleFilterWorkspace;
  workspaceFilter.onchange = () => { scheduleFilterWorkspace = workspaceFilter.value; void renderContent(); };
  controls.append(workspaceFilter);
  const enabledLabel = el('label', 'schedule-filter');
  const enabled = el('input') as HTMLInputElement;
  enabled.type = 'checkbox';
  enabled.checked = scheduleEnabledOnly;
  enabled.onchange = () => { scheduleEnabledOnly = enabled.checked; void renderContent(); };
  enabledLabel.append(enabled, document.createTextNode('Enabled only'));
  controls.append(enabledLabel);
  body.append(controls);
  const backgroundSettings = await window.coreai.getSettings();
  state.info.backgroundScheduling = backgroundSettings?.backgroundScheduling === true;
  if (!state.info.backgroundScheduling) {
    const notice = el('div', 'notice');
    notice.append(document.createTextNode('Background scheduling is off, so idle workspaces are not woken to run due tasks. '));
    const settingsButton = el('button', 'btn small', 'Enable background scheduling');
    settingsButton.onclick = () => openSettingsView('general');
    notice.append(settingsButton);
    body.append(notice);
  }
  const response = await callEnvelope('schedules/list', { scope: 'all' });
  if (!response.ok) {
    body.append(el('div', 'notice error', response.error?.message ?? 'Could not load scheduled tasks'));
    return root;
  }
  const raw = response.result as any;
  let tasks: ScheduledTaskView[] = Array.isArray(raw) ? raw : (raw?.tasks ?? []);
  if (scheduleFilterWorkspace === 'current') tasks = tasks.filter((task) => task.workspace === state.workspace);
  if (scheduleEnabledOnly) tasks = tasks.filter((task) => task.enabled);
  if (!tasks.length) {
    body.append(el('div', 'empty-state', 'No scheduled tasks found. Create one in a conversation with the scheduled_task tool.'));
    return root;
  }
  const table = el('table', 'schedule-table');
  const head = el('thead');
  const headerRow = el('tr');
  for (const label of ['Status', 'Name', 'Next run', 'Last run', 'Session', 'Workspace']) {
    headerRow.append(el('th', undefined, label));
  }
  head.append(headerRow);
  table.append(head);
  const rows = el('tbody');
  for (const task of tasks) {
    const row = el('tr', selectedScheduleId === task.id ? 'selected' : '');
    const status = el('td');
    status.append(el('span', task.enabled ? 'schedule-status enabled' : 'schedule-status disabled', task.enabled ? 'Enabled' : 'Disabled'));
    if (task.disabledReason) status.title = task.disabledReason;
    row.append(status);
    const name = el('td');
    name.append(el('strong', undefined, task.name ?? '(unnamed)'));
    name.append(el('div', 'hint', `${task.cronExpression ?? ''} (${task.timezone ?? 'UTC'})`));
    row.append(name);
    const next = el('td', undefined, task.enabled ? fmtTime(task.nextRunAt) || '—' : '—');
    if (task.nextRunAt) next.title = task.nextRunAt;
    row.append(next);
    const last = el('td', undefined, task.lastRunAt ? `${fmtTime(task.lastRunAt)} · ${task.lastRunStatus ?? ''}` : '—');
    row.append(last);
    row.append(el('td', undefined, task.sessionTitle ?? (task.sessionId ?? '').slice(0, 12)));
    row.append(el('td', undefined, task.workspace ? baseName(task.workspace) : '(legacy)'));
    row.onclick = () => { selectedScheduleId = task.id; void openScheduleDetail(task); };
    rows.append(row);
  }
  table.append(rows);
  body.append(table);
  return root;
}

async function openScheduleDetail(task: ScheduledTaskView): Promise<void> {
  const workspace = task.workspace ?? state.workspace;
  if (!workspace) return;
  const detail = await window.coreai.call(workspace, 'schedules/get', { id: task.id });
  if (!detail.ok) {
    toast(detail.error?.message ?? 'Could not load task detail', 'error');
    return;
  }
  const value = (detail.result?.task ?? detail.result) as ScheduledTaskView;
  if (!value.workspace) value.workspace = workspace;
  const runs = (detail.result?.runs ?? value.runs ?? []) as Array<Record<string, unknown>>;
  const drawer = el('div', 'schedule-drawer');
  const header = el('div', 'schedule-drawer-header');
  header.append(el('h2', undefined, value.name ?? '(unnamed)'));
  const close = el('button', 'btn small', 'Close');
  close.onclick = () => drawer.remove();
  header.append(close);
  drawer.append(header);
  const actions = el('div', 'schedule-actions');
  const toggle = el('button', 'btn small', value.enabled ? 'Disable' : 'Enable');
  toggle.onclick = async () => {
    const result = await window.coreai.call(workspace, 'schedules/update', { id: value.id, enabled: !value.enabled });
    if (result.ok) {
      toast(value.enabled ? 'Task disabled' : 'Task enabled');
      drawer.remove();
      void renderContent();
    } else {
      toast(result.error?.message ?? 'Update failed', 'error');
    }
  };
  actions.append(toggle);
  const runNow = el('button', 'btn small primary', 'Run now');
  runNow.onclick = async () => {
    const result = await window.coreai.call(workspace, 'schedules/trigger', { id: value.id });
    if (result.ok) {
      toast('Scheduled task triggered');
      drawer.remove();
      void renderContent();
    } else {
      toast(result.error?.message ?? 'Trigger failed', 'error');
    }
  };
  actions.append(runNow);
  const open = el('button', 'btn small', 'Open session');
  open.onclick = async () => { drawer.remove(); await openWorkspaceSession(workspace, value.sessionId); };
  actions.append(open);
  const remove = el('button', 'btn small danger', 'Delete');
  remove.onclick = async () => {
    if (!window.confirm(`Delete scheduled task “${value.name ?? value.id}”?`)) return;
    const result = await window.coreai.call(workspace, 'schedules/delete', { id: value.id });
    if (result.ok) { drawer.remove(); selectedScheduleId = null; toast('Task deleted'); void renderContent(); }
    else toast(result.error?.message ?? 'Delete failed', 'error');
  };
  actions.append(remove);
  drawer.append(actions);
  const definition = el('dl', 'settings-grid');
  for (const [label, text] of [['Cron', value.cronExpression], ['Timezone', value.timezone], ['Next run', value.nextRunAt], ['Last run', value.lastRunAt], ['Workspace', workspace], ['Session', value.sessionTitle ?? value.sessionId]]) {
    definition.append(el('dt', undefined, label), el('dd', undefined, text ?? '—'));
  }
  drawer.append(definition);
  drawer.append(el('h3', undefined, 'Input'));
  const input = el('pre', 'schedule-input', value.input ?? '');
  const copyInput = el('button', 'btn small', 'Copy input');
  copyInput.onclick = async () => { await navigator.clipboard.writeText(value.input ?? ''); toast('Input copied'); };
  drawer.append(copyInput, input);
  drawer.append(el('h3', undefined, 'Recent runs'));
  if (!runs.length) drawer.append(el('div', 'hint', 'No runs yet'));
  else {
    const list = el('div', 'schedule-runs');
    for (const run of runs.slice(0, 20)) list.append(el('div', 'schedule-run', `${String(run.firedAt ?? '')} · ${String(run.status ?? '')}${run.error ? ` · ${String(run.error)}` : ''}`));
    drawer.append(list);
  }
  for (const existing of document.querySelectorAll('.schedule-drawer')) existing.remove();
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') {
      drawer.remove();
      document.removeEventListener('keydown', onKey);
    }
  };
  document.addEventListener('keydown', onKey);
  const originalRemove = drawer.remove.bind(drawer);
  drawer.remove = () => {
    document.removeEventListener('keydown', onKey);
    originalRemove();
  };
  document.body.append(drawer);
}

// ---------- hub panel ----------
// Server capability bridge: MCP tools / API operations / agents / LLM_CALL definitions come from
// the one-shot hub catalog, skills from the skill hub (pull installs the same managed copy as
// `core-ai-cli skill pull`). Discovery is read-only; management stays in the web console.

type HubKind = 'mcp' | 'api' | 'agent' | 'llm_call' | 'knowledge' | 'skill' | 'plugin';
type HubFilter = 'all' | HubKind;

interface HubRow {
  kind: HubKind;
  name: string;
  version: string | null;
  group: string | null;
  description: string | null;
  namespace: string | null;
  qualifiedName: string | null;
  resourceCount: number | null;
  stale: boolean;
  refId: string | null;
}

const HUB_KIND_LABELS: Record<HubKind, string> = {
  mcp: 'MCP',
  api: 'API tool',
  agent: 'Agent',
  llm_call: 'LLM call',
  knowledge: 'Knowledge',
  skill: 'Skill',
  plugin: 'Plugin',
};

const HUB_FILTERS: Array<[HubFilter, string]> = [
  ['all', 'All'],
  ['mcp', 'MCP'],
  ['api', 'API tools'],
  ['agent', 'Agents'],
  ['llm_call', 'LLM calls'],
  ['knowledge', 'Knowledge'],
  ['skill', 'Skills'],
  ['plugin', 'Plugins'],
];

const HUB_SECTION_CAP = 50;

function hubSignInState(retry?: () => void): HTMLElement {
  const empty = el('div', 'empty-state');
  empty.append(el('div', 'big', 'Not connected'));
  empty.append(el('div', 'notice', 'Sign in to browse server capabilities — MCP tools, API tools, agents, knowledge spaces, skills and desktop plugins your account can use. Local sessions work without it.'));
  const button = el('button', 'btn primary', 'Sign in');
  button.style.marginTop = '10px';
  button.onclick = () => openLoginDialog(retry);
  empty.append(button);
  return empty;
}

function hubUnreachableState(detail: string, retry: () => Promise<void>): HTMLElement {
  const empty = el('div', 'empty-state');
  empty.append(el('div', 'big', 'Server unreachable'));
  empty.append(el('div', 'notice', detail));
  const button = el('button', 'btn', 'Retry');
  button.style.marginTop = '10px';
  button.onclick = () => void retry();
  empty.append(button);
  return empty;
}

/**
 * A loopback core-ai-server serves core-ng's self-signed certificate; the engine cannot reach it
 * until the login carries the TLS opt-in. The action flips that flag for the active environment —
 * the CLI and the engine read the same auth.json.
 */
function hubCertificateState(detail: string, retry: () => Promise<void>): HTMLElement {
  const empty = el('div', 'empty-state');
  empty.append(el('div', 'big', 'Certificate not trusted'));
  empty.append(el('div', 'notice', `${hostOf(state.auth?.serverUrl) || 'This server'} serves a certificate the app does not trust — normal for a local core-ai-server, which signs its own. Trusting it skips TLS verification for this server only (the CLI shares this sign-in).`));
  empty.append(el('div', 'notice', detail));
  const trust = el('button', 'btn primary', 'Trust this server');
  trust.style.marginTop = '10px';
  trust.onclick = async () => {
    const serverUrl = state.auth?.serverUrl;
    if (!serverUrl) return;
    trust.disabled = true;
    try {
      applyAuth(await window.coreai.authSetInsecure(serverUrl, true));
      toast('TLS verification disabled for this server');
      await retry();
    } catch (error) {
      toast(`✗ ${cleanIpcError(error)}`, 'error');
      trust.disabled = false;
    }
  };
  empty.append(trust);
  const button = el('button', 'btn', 'Retry');
  button.style.marginTop = '10px';
  button.style.marginLeft = '8px';
  button.onclick = () => void retry();
  empty.append(button);
  return empty;
}

function hubRows(catalogData: any, skillsData: any, pluginsData: any): HubRow[] {
  const rows: HubRow[] = [];
  const kinds = HUB_FILTERS.map(([key]) => key);
  for (const tool of catalogData?.tools ?? []) {
    const kind = String(tool.kind ?? '') as HubKind;
    if (!kinds.includes(kind)) continue;
    rows.push({
      kind,
      name: String(tool.path || tool.name || ''),
      version: null,
      group: tool.group ? String(tool.group) : null,
      description: tool.description ? String(tool.description) : null,
      namespace: null,
      qualifiedName: null,
      resourceCount: null,
      stale: Boolean(tool.stale),
      refId: tool.refId ? String(tool.refId) : null,
    });
  }
  for (const skill of skillsData?.skills ?? []) {
    rows.push({
      kind: 'skill',
      name: String(skill.name ?? ''),
      version: null,
      group: skill.namespace ? String(skill.namespace) : null,
      description: skill.description ? String(skill.description) : null,
      namespace: skill.namespace ? String(skill.namespace) : null,
      qualifiedName: skill.qualifiedName ? String(skill.qualifiedName) : null,
      resourceCount: typeof skill.resourceCount === 'number' ? skill.resourceCount : null,
      stale: false,
      refId: null,
    });
  }
  for (const plugin of pluginsData?.plugins ?? []) {
    rows.push({
      kind: 'plugin',
      name: String(plugin.name ?? plugin.id ?? ''),
      version: plugin.version ? String(plugin.version) : null,
      group: plugin.vendor ? String(plugin.vendor) : null,
      description: plugin.description ? String(plugin.description) : null,
      namespace: null,
      qualifiedName: null,
      resourceCount: null,
      stale: false,
      refId: plugin.id ? String(plugin.id) : null,
    });
  }
  return rows;
}

/** Where `core-ai-cli skill pull` puts a hub skill; used to mark rows already installed locally. */
function hubLocalKey(row: HubRow): string {
  const home = String(state.info?.homedir ?? '').replace(/\\/g, '/').toLowerCase();
  return `${home}/.core-ai/skills/${(row.namespace ?? '').toLowerCase()}/${row.name.toLowerCase()}`;
}

/** Local installs the hub panel compares against: canonical paths and the qualified names of marked (pushed/pulled) skills. */
interface HubInstalled {
  paths: Set<string>;
  names: Set<string>;
}

function hubInstalledSet(local: Envelope): HubInstalled {
  const installed: HubInstalled = { paths: new Set(), names: new Set() };
  for (const skill of local.ok ? local.result?.skills ?? [] : []) {
    installed.paths.add(String(skill?.path ?? '').replace(/\\/g, '/').toLowerCase());
    if (skill?.qualifiedName) installed.names.add(String(skill.qualifiedName).toLowerCase());
  }
  return installed;
}

function isHubInstalled(installed: HubInstalled, row: HubRow): boolean {
  if (installed.paths.has(hubLocalKey(row))) return true;
  return row.qualifiedName != null && installed.names.has(row.qualifiedName.toLowerCase());
}

function buildHubRow(row: HubRow, installed: HubInstalled, onPulled: (row: HubRow, actions: HTMLElement) => void,
                     mount: HubHelperMount, pluginMount: HubPluginMount): HTMLElement {
  const item = el('div', 'hub-row');
  const head = el('div', 'hub-row-head');
  head.append(el('span', 'hub-row-name', row.name));
  let meta = HUB_KIND_LABELS[row.kind];
  if (row.version) meta += ` v${row.version}`;
  if (row.group) meta += ` · ${row.group}`;
  if (row.kind === 'skill' && row.resourceCount != null) meta += ` · ${row.resourceCount} files`;
  if (row.kind === 'agent' && row.refId && mount.loaded.has(row.refId)) meta += ' · helper';
  head.append(el('span', 'hub-row-meta', meta));
  if (row.stale) head.append(el('span', 'chip', 'stale'));
  head.append(el('span', 'spacer'));
  const actions = el('span', 'hub-row-actions');
  if (row.kind === 'skill') {
    if (isHubInstalled(installed, row)) actions.append(el('span', 'hub-installed', 'installed'));
    const pull = el('button', 'btn small', 'Pull');
    pull.title = `Pull ${row.qualifiedName ?? row.name} into ~/.core-ai/skills`;
    pull.onclick = () => void pullHubSkill(row, pull, actions, onPulled);
    actions.append(pull);
  }
  if (row.kind === 'plugin' && row.refId) {
    if (pluginMount.installed.has(row.refId)) actions.append(el('span', 'hub-installed', 'installed'));
    const install = el('button', 'btn small', 'Install');
    install.title = `Download ${row.name} from the server registry and install it locally`;
    install.onclick = () => void installHubPlugin(row, install, actions, pluginMount);
    actions.append(install);
  }
  if (row.kind === 'agent' && row.refId && !mount.loaded.has(row.refId)) {
    const load = el('button', 'btn small', 'Load as helper');
    load.title = mount.connected
      ? `Mount ${row.name} as a delegation tool of your local agent (new sessions)`
      : 'Sign in to core-ai-server to load helpers';
    load.disabled = !mount.connected;
    load.onclick = () => void loadHelper(row, load, mount);
    actions.append(load);
  }
  if (row.kind === 'knowledge' && row.refId && state.auth?.serverUrl) {
    const open = el('button', 'btn small', 'Open ↗');
    open.title = 'Open this knowledge space in the web console';
    open.onclick = () => void window.coreai.openExternal(
      `${String(state.auth?.serverUrl).replace(/\/+$/, '')}/knowledge/${encodeURIComponent(row.refId ?? '')}`);
    actions.append(open);
  }
  if (actions.childElementCount) head.append(actions);
  item.append(head);
  if (row.description) {
    const desc = el('div', 'hub-row-desc', row.description);
    desc.title = row.description;
    item.append(desc);
  }
  return item;
}

async function pullHubSkill(
  row: HubRow,
  button: HTMLButtonElement,
  actions: HTMLElement,
  onPulled: (row: HubRow, actions: HTMLElement) => void,
): Promise<void> {
  const label = row.qualifiedName ?? `${row.namespace ?? ''}/${row.name}`;
  const params: Record<string, unknown> = { namespace: row.namespace, name: row.name };
  button.disabled = true;
  button.textContent = 'Pulling…';
  let outcome = await callEnvelope('hub/skills/pull', params);
  if (!outcome.ok && outcome.error?.data?.code === 'SKILL_CONFLICT') {
    const confirmed = window.confirm(`${label} exists locally without a hub marker, or was modified locally.\n\nOverwrite the local copy?`);
    if (confirmed) {
      outcome = await callEnvelope('hub/skills/pull', { ...params, force: true });
    }
  }
  if (outcome.ok) {
    toast(outcome.result?.status === 'up_to_date'
      ? `Skill ${label} is already up to date`
      : `Pulled ${label} → ${displayPath(outcome.result?.dir ?? '')}`);
    button.textContent = 'Pulled';
    button.disabled = false;
    onPulled(row, actions);
    return;
  }
  toast(`✗ Pull failed: ${outcome.error?.message ?? 'unknown error'}`, 'error');
  button.textContent = 'Pull';
  button.disabled = false;
}

/** Plugin ids installed on this machine; the registry row marks them and skips a reinstall. */
interface HubPluginMount {
  installed: Set<string>;
  onInstalled: (pluginId: string) => void;
}

async function installHubPlugin(
  row: HubRow,
  button: HTMLButtonElement,
  actions: HTMLElement,
  mount: HubPluginMount,
): Promise<void> {
  if (!row.refId) return;
  button.disabled = true;
  button.textContent = 'Installing…';
  const result = await window.coreai.pluginsRegistryInstall(row.refId);
  if (!result.ok) {
    toast(`✗ Install failed: ${result.message || result.code}`, 'error');
    button.textContent = 'Install';
    button.disabled = false;
    return;
  }
  await loadPlugins();
  mount.installed.add(row.refId);
  mount.onInstalled(row.refId);
  button.textContent = 'Installed';
  if (!actions.querySelector('.hub-installed')) actions.prepend(el('span', 'hub-installed', 'installed'));
  toast(`Installed ${row.name} — review its permissions on the Plugins page`);
  hubSnapshot = null;
}

// ---------- helpers (server agents mounted as delegation tools of the local agent) ----------

interface HubHelper {
  agentId: string;
  name: string | null;
  description: string | null;
  whenToUse: string | null;
  enabled: boolean;
  addedAt: string | null;
}

interface HubHelpersData {
  helpers: HubHelper[];
  max: number;
  connected: boolean;
}

/** Shared state a hub row needs to render and drive the "Load as helper" action. */
interface HubHelperMount {
  loaded: Set<string>;
  connected: boolean;
  onLoaded: (agentId: string) => void;
}

function normalizeHelpers(data: any): HubHelpersData {
  return {
    helpers: Array.isArray(data?.helpers) ? (data.helpers as HubHelper[]) : [],
    max: typeof data?.max === 'number' ? data.max : 5,
    connected: Boolean(data?.connected),
  };
}

async function loadHelper(row: HubRow, button: HTMLButtonElement, mount: HubHelperMount): Promise<void> {
  if (!row.refId) return;
  button.disabled = true;
  button.textContent = 'Loading…';
  const outcome = await callEnvelope('helpers/add', { agentId: row.refId });
  if (outcome.ok) {
    const name = String(outcome.result?.helper?.name ?? row.name);
    toast(`Loaded ${name} as a helper — new sessions can delegate to it`);
    mount.onLoaded(row.refId);
    return;
  }
  toast(`✗ Load failed: ${outcome.error?.message ?? 'unknown error'}`, 'error');
  button.textContent = 'Load as helper';
  button.disabled = !mount.connected;
}

function renderHelpersSection(data: HubHelpersData, onChanged: () => void): HTMLElement {
  const section = el('div', 'hub-helpers');
  const header = el('div', 'hub-section');
  header.append(el('span', 'hub-section-title', 'Helpers'));
  header.append(el('span', 'hub-section-count', `${data.helpers.length}/${data.max}`));
  section.append(header);
  section.append(el('div', 'hub-helper-note', data.connected
    ? 'Server agents your local agent can delegate to. Changes apply to new sessions.'
    : 'Sign in to core-ai-server to add helpers; existing ones stay listed.'));
  if (!data.helpers.length) {
    section.append(el('div', 'notice', 'No helpers yet — use “Load as helper” on an agent below.'));
    return section;
  }
  for (const helper of data.helpers) {
    section.append(buildHelperRow(helper, onChanged));
  }
  return section;
}

function buildHelperRow(helper: HubHelper, onChanged: () => void): HTMLElement {
  const row = el('div', 'hub-row hub-helper-row');
  const head = el('div', 'hub-row-head');
  head.append(el('span', 'hub-row-name', String(helper.name ?? helper.agentId)));
  head.append(el('span', 'hub-row-meta', helper.enabled ? 'helper' : 'paused'));
  head.append(el('span', 'spacer'));
  const actions = el('span', 'hub-row-actions');

  const edit = el('button', 'btn small', 'Edit hint');
  edit.title = 'Tell the model when to delegate to this agent';
  edit.onclick = () => {
    const editor = el('div', 'hub-helper-editor');
    const input = el('input');
    input.value = helper.whenToUse ?? '';
    input.placeholder = 'e.g. HR policy questions — ask it before answering';
    const save = el('button', 'btn small', 'Save');
    save.onclick = async () => {
      save.disabled = true;
      const outcome = await callEnvelope('helpers/update', { agentId: helper.agentId, whenToUse: input.value });
      if (!outcome.ok) {
        toast(`✗ ${outcome.error?.message ?? 'update failed'}`, 'error');
        save.disabled = false;
        return;
      }
      toast('Hint saved — new sessions use it');
      onChanged();
    };
    const cancel = el('button', 'btn small', 'Cancel');
    cancel.onclick = () => editor.remove();
    editor.append(input, save, cancel);
    row.append(editor);
  };

  const toggle = el('button', 'btn small', helper.enabled ? 'Pause' : 'Resume');
  toggle.onclick = async () => {
    toggle.disabled = true;
    const outcome = await callEnvelope('helpers/update', { agentId: helper.agentId, enabled: !helper.enabled });
    if (!outcome.ok) {
      toast(`✗ ${outcome.error?.message ?? 'update failed'}`, 'error');
      toggle.disabled = false;
      return;
    }
    toast(helper.enabled ? 'Helper paused — new sessions skip it' : 'Helper resumed');
    onChanged();
  };

  const remove = el('button', 'btn small', 'Remove');
  remove.onclick = async () => {
    if (!window.confirm(`Remove helper ${helper.name ?? helper.agentId}?`)) return;
    remove.disabled = true;
    const outcome = await callEnvelope('helpers/remove', { agentId: helper.agentId });
    if (!outcome.ok) {
      toast(`✗ ${outcome.error?.message ?? 'remove failed'}`, 'error');
      remove.disabled = false;
      return;
    }
    toast('Helper removed — new sessions skip it');
    onChanged();
  };

  actions.append(edit, toggle, remove);
  head.append(actions);
  row.append(head);
  row.append(el('div', 'hub-row-desc', helper.whenToUse
    ? helper.whenToUse
    : 'No “use it when” hint yet — the model routes on the agent description alone.'));
  return row;
}

function renderHubFooter(footer: HTMLElement, counts: Record<HubKind, number>, sections: string[] | null, generatedAt: string | null): void {
  footer.replaceChildren();
  const totals = `${counts.mcp} MCP tools · ${counts.api} API operations · ${counts.agent} agents · ${counts.llm_call} LLM calls · ${counts.knowledge} knowledge spaces · ${counts.skill} skills · ${counts.plugin} plugins`;
  footer.append(el('div', 'hint', generatedAt ? `${totals} · catalog generated ${fmtTime(generatedAt)}` : totals));
  const missing = sections == null ? [] : HUB_FILTERS
    .filter(([key]) => key !== 'all' && key !== 'skill' && key !== 'plugin' && !sections.includes(key))
    .map(([key]) => HUB_KIND_LABELS[key as HubKind]);
  if (missing.length) {
    footer.append(el('div', 'notice', `No read access to: ${missing.join(', ')}`));
  }
  const line = el('div', 'notice', 'Read-only discovery — managing servers, agents, skills and registry packages stays in the web console. ');
  if (state.auth?.serverUrl) {
    const link = el('a', 'hub-link', 'Open web console ↗');
    link.href = state.auth.serverUrl;
    link.onclick = (event) => {
      event.preventDefault();
      void window.coreai.openExternal(state.auth?.serverUrl as string);
    };
    line.append(link);
  }
  footer.append(line);
}

interface HubSnapshot {
  key: string;
  at: number;
  catalog: any;
  skills: any;
  plugins: any;
  local: Envelope;
  helpers: HubHelpersData;
}

/** Reopening the panel within this window paints from memory instead of refetching the catalog. */
const HUB_SNAPSHOT_TTL_MS = 60_000;
let hubSnapshot: HubSnapshot | null = null;

/** A snapshot belongs to one account on one server; switching either must not reuse it. */
function hubSnapshotKey(): string {
  const auth = state.auth;
  return auth?.loggedIn ? `${auth.serverUrl ?? ''}|${auth.userId ?? ''}` : 'anonymous';
}

async function fetchHubPanelData(force: boolean): Promise<{
  catalog: Envelope;
  skills: Envelope;
  plugins: Envelope;
  local: Envelope;
  helpers: HubHelpersData;
}> {
  const localAndHelpers = async (): Promise<{ local: Envelope; helpers: HubHelpersData }> => {
    const [local, helperList] = await Promise.all([
      callEnvelope('skills/list', { localOnly: true }),
      callEnvelope('helpers/list'),
    ]);
    return { local, helpers: normalizeHelpers(helperList.ok ? helperList.result : null) };
  };
  if (state.auth?.loggedIn) {
    const overview = await callEnvelope('hub/overview', force ? { refresh: true } : {});
    if (overview.ok) {
      const rest = await localAndHelpers();
      return {
        catalog: { ok: true, result: overview.result?.catalog ?? { connected: false, reason: 'unreachable' } },
        skills: { ok: true, result: overview.result?.skills ?? { connected: false, reason: 'unreachable' } },
        plugins: { ok: true, result: overview.result?.plugins ?? { connected: false, reason: 'unreachable' } },
        ...rest,
      };
    }
    // An engine built before hub/overview still answers the independent calls (METHOD_NOT_FOUND).
    if (overview.error?.code !== -32601) {
      return { catalog: overview, skills: overview, plugins: overview, ...(await localAndHelpers()) };
    }
  }
  const [catalog, skills, plugins, local, helperList] = await Promise.all([
    callEnvelope('hub/catalog', force ? { refresh: true } : {}),
    callEnvelope('hub/skills', force ? { limit: 200, refresh: true } : { limit: 200 }),
    callEnvelope('hub/plugins', { limit: 100 }),
    callEnvelope('skills/list', { localOnly: true }),
    callEnvelope('helpers/list'),
  ]);
  return { catalog, skills, plugins, local, helpers: normalizeHelpers(helperList.ok ? helperList.result : null) };
}

async function renderHubPanel(): Promise<HTMLElement> {
  const host = hostOf(state.auth?.serverUrl);
  const { root, body } = panel('Hub', host
    ? `Server capabilities via the hub — signed in to ${host}. Load agents as helpers, pull skills, install desktop plugins and open knowledge spaces; management stays in the web console.`
    : 'Server capabilities via the hub — MCP tools, API tools, agents, knowledge spaces, skills and desktop plugins.');

  const view: { filter: HubFilter; query: string } = { filter: 'all', query: '' };
  const cached = hubSnapshot && hubSnapshot.key === hubSnapshotKey()
    && Date.now() - hubSnapshot.at < HUB_SNAPSHOT_TTL_MS ? hubSnapshot : null;

  const showSignIn = (helpersData: HubHelpersData): void => {
    const wrap = el('div');
    if (helpersData.helpers.length) wrap.append(renderHelpersSection(helpersData, () => void build(true)));
    wrap.append(hubSignInState(() => void build(true)));
    body.replaceChildren(wrap);
  };

  const apply = (catalog: Envelope, skills: Envelope, plugins: Envelope, local: Envelope, helpersData: HubHelpersData): void => {
    const catalogData = catalog.ok ? catalog.result ?? {} : null;
    const skillsData = skills.ok ? skills.result ?? {} : null;
    const pluginsData = plugins.ok ? plugins.result ?? {} : null;
    if (catalogData?.reason === 'not_logged_in' || skillsData?.reason === 'not_logged_in' || pluginsData?.reason === 'not_logged_in') {
      showSignIn(helpersData);
      return;
    }
    const catalogError = !catalog.ok
      ? catalog.error?.message ?? 'request failed'
      : catalogData?.connected === false ? String(catalogData.message ?? catalogData.reason) : null;
    const skillsError = !skills.ok
      ? skills.error?.message ?? 'request failed'
      : skillsData?.connected === false ? String(skillsData.message ?? skillsData.reason) : null;
    const pluginsError = !plugins.ok
      ? plugins.error?.message ?? 'request failed'
      : pluginsData?.connected === false ? String(pluginsData.message ?? pluginsData.reason) : null;
    const certificateFailure = (catalogData?.connected === false && catalogData.reason === 'untrusted_certificate')
      || (skillsData?.connected === false && skillsData.reason === 'untrusted_certificate')
      || (pluginsData?.connected === false && pluginsData.reason === 'untrusted_certificate');
    if (certificateFailure) {
      const wrap = el('div');
      if (helpersData.helpers.length) wrap.append(renderHelpersSection(helpersData, () => void build(true)));
      wrap.append(hubCertificateState(String(catalogError ?? skillsError ?? pluginsError ?? ''), () => build(true)));
      body.replaceChildren(wrap);
      return;
    }
    if (catalogError && skillsError && pluginsError) {
      const wrap = el('div');
      if (helpersData.helpers.length) wrap.append(renderHelpersSection(helpersData, () => void build(true)));
      wrap.append(hubUnreachableState(String(catalogError), () => build(true)));
      body.replaceChildren(wrap);
      return;
    }

    const rows = hubRows(catalogData, skillsData, pluginsData);
    const installed = hubInstalledSet(local);
    const counts: Record<HubKind, number> = { mcp: 0, api: 0, agent: 0, llm_call: 0, knowledge: 0, skill: 0, plugin: 0 };
    for (const row of rows) counts[row.kind] += 1;

    const loadedIds = new Set(helpersData.helpers.map((helper) => helper.agentId));
    const mount: HubHelperMount = {
      loaded: loadedIds,
      connected: helpersData.connected,
      onLoaded: (agentId: string) => {
        loadedIds.add(agentId);
        void refreshHelpers();
      },
    };
    const pluginMount: HubPluginMount = {
      installed: new Set(state.plugins.map((plugin) => plugin.id)),
      onInstalled: () => {
        // The installed set is updated in place; the row already shows the badge.
      },
    };
    const helpersHost = el('div');
    const refreshHelpers = async (): Promise<void> => {
      hubSnapshot = null;
      const list = await callEnvelope('helpers/list');
      const data = normalizeHelpers(list.ok ? list.result : null);
      loadedIds.clear();
      for (const helper of data.helpers) loadedIds.add(helper.agentId);
      mount.connected = data.connected;
      helpersHost.replaceChildren(renderHelpersSection(data, () => void refreshHelpers()));
      render();
    };
    helpersHost.replaceChildren(renderHelpersSection(helpersData, () => void refreshHelpers()));

    const toolbar = el('div', 'hub-toolbar');
    const search = el('input', 'hub-search') as HTMLInputElement;
    search.type = 'search';
    search.placeholder = 'Search tools, agents, knowledge spaces, skills, plugins…';
    search.value = view.query;
    toolbar.append(search);
    const chips = el('div', 'hub-chips');
    const chipEls = new Map<HubFilter, HTMLButtonElement>();
    for (const [key, label] of HUB_FILTERS) {
      const chip = el('button', 'hub-chip', `${label} ${key === 'all' ? rows.length : counts[key]}`);
      chipEls.set(key, chip);
      chip.onclick = () => {
        view.filter = key;
        render();
      };
      chips.append(chip);
    }
    toolbar.append(chips);
    const refresh = el('button', 'btn small hub-refresh', 'Refresh');
    refresh.title = 'Fetch the catalog, skills and plugin registry again';
    refresh.onclick = () => void build(true);
    toolbar.append(refresh);

    const list = el('div', 'hub-list');
    const footer = el('div', 'hub-footer');

    const onPulled = (row: HubRow, actions: HTMLElement): void => {
      installed.paths.add(hubLocalKey(row));
      if (row.qualifiedName) installed.names.add(row.qualifiedName.toLowerCase());
      if (!actions.querySelector('.hub-installed')) {
        actions.prepend(el('span', 'hub-installed', 'installed'));
      }
      // The cached local inventory no longer carries this skill's provenance.
      hubSnapshot = null;
    };

    const render = (): void => {
      for (const [key, chip] of chipEls) chip.classList.toggle('active', view.filter === key);
      const query = view.query.trim().toLowerCase();
      const visible = rows.filter((row) => (view.filter === 'all' || row.kind === view.filter)
        && (!query || `${row.name} ${row.group ?? ''} ${row.description ?? ''}`.toLowerCase().includes(query)));
      list.replaceChildren();
      if (catalogError) list.append(el('div', 'notice error', `Capability catalog unavailable: ${catalogError}`));
      if (skillsError) list.append(el('div', 'notice error', `Skill catalog unavailable: ${skillsError}`));
      if (pluginsError) list.append(el('div', 'notice error', `Plugin registry unavailable: ${pluginsError}`));
      for (const [key] of HUB_FILTERS) {
        if (key === 'all') continue;
        const sectionRows = visible.filter((row) => row.kind === key);
        if (!sectionRows.length) continue;
        const header = el('div', 'hub-section');
        header.append(el('span', 'hub-section-title', HUB_KIND_LABELS[key]));
        header.append(el('span', 'hub-section-count', String(sectionRows.length)));
        list.append(header);
        for (const row of sectionRows.slice(0, HUB_SECTION_CAP)) {
          list.append(buildHubRow(row, installed, onPulled, mount, pluginMount));
        }
        if (sectionRows.length > HUB_SECTION_CAP) {
          list.append(el('div', 'notice', `showing first ${HUB_SECTION_CAP} of ${sectionRows.length} — refine the search to narrow`));
        }
      }
      if (!visible.length) list.append(el('div', 'notice', 'No matches.'));
      renderHubFooter(footer, counts, catalogError ? null : catalogData?.sections ?? [], catalogData?.generatedAt ?? null);
    };

    search.oninput = () => {
      view.query = search.value;
      render();
    };
    body.replaceChildren(helpersHost, toolbar, list, footer);
    render();
  };

  const build = async (force = false): Promise<void> => {
    if (!state.auth?.loggedIn) {
      body.replaceChildren(loadingLine('Loading helpers…'));
      const helperList = await callEnvelope('helpers/list');
      showSignIn(normalizeHelpers(helperList.ok ? helperList.result : null));
      return;
    }
    await loadPlugins();
    if (cached && !force) {
      apply({ ok: true, result: cached.catalog }, { ok: true, result: cached.skills },
        { ok: true, result: cached.plugins }, cached.local, cached.helpers);
      return;
    }
    body.replaceChildren(loadingLine('Loading the capability catalog…'));
    const data = await fetchHubPanelData(force);
    const catalogData = data.catalog.ok ? data.catalog.result ?? {} : null;
    const skillsData = data.skills.ok ? data.skills.result ?? {} : null;
    const pluginsData = data.plugins.ok ? data.plugins.result ?? {} : null;
    if (catalogData?.connected === true || skillsData?.connected === true || pluginsData?.connected === true) {
      hubSnapshot = {
        key: hubSnapshotKey(), at: Date.now(),
        catalog: catalogData, skills: skillsData, plugins: pluginsData,
        local: data.local, helpers: data.helpers,
      };
    }
    apply(data.catalog, data.skills, data.plugins, data.local, data.helpers);
  };

  // Paint the shell immediately; the catalog fills it in once the engine answers.
  void build();
  return root;
}


async function renderSkillsPanel(): Promise<HTMLElement> {
  const { root, body } = panel('Skills', 'Built-in capabilities plus workspace and user-level skills (~/.core-ai/skills and {workspace}/.core-ai/skills)');
  const builtinHost = el('div');
  const listHost = el('div');
  body.append(builtinHost, listHost);
  let builtinByPath = new Map<string, BuiltinSkillEntry>();

  const skillState = (skill: any, connected: boolean): { label: string; update: boolean; force: boolean } => {
    switch (String(skill.state ?? '')) {
      case 'outdated': return { label: 'Update available', update: true, force: false };
      case 'modified': return { label: 'Modified locally', update: true, force: true };
      case 'up-to-date': return { label: 'Up to date', update: false, force: false };
      case 'unverified': return { label: 'Not verified', update: false, force: false };
      case 'local': return { label: 'Local only', update: false, force: false };
      default: return { label: connected ? 'Up to date' : 'Unchecked', update: false, force: false };
    }
  };

  const builtinLabel = builtinStatusLabel;

  const goSettings = (): void => openSettingsView('tools');

  async function refreshBuiltins(): Promise<void> {
    const [envelope, browserTool, channelsTool] = await Promise.all([
      window.coreai.builtinSkills(),
      window.coreai.browserToolStatus().catch(() => null),
      window.coreai.channelsStatus().catch(() => null),
    ]);
    builtinByPath = new Map(envelope.skills.map((skill) => [skill.targetDir, skill]));
    builtinHost.replaceChildren();
    builtinHost.append(el('h2', undefined, 'Built-in capabilities'));
    builtinHost.append(el('div', 'hint', 'Shipped with the desktop app and installed locally. No sign-in or network is needed. Restore never overwrites a copy you edited without confirmation.'));
    if (envelope.error) builtinHost.append(el('div', 'notice error', envelope.error));

    const grid = el('div', 'builtin-skills-list');

    const latestNote = (status: RuntimeStatus | null): string =>
      status?.updateAvailable && status.latest ? ` · latest ${status.latest}` : '';

    const runtimeLine = (skill: BuiltinSkillEntry): string => {
      switch (skill.runtime) {
        case 'browser-use':
          return browserTool?.present
            ? `browser-use ${browserTool.version ?? ''}${latestNote(browserTool)}${browserTool.path ? ` · ${browserTool.path}` : ''}`.trim()
            : 'browser-use CLI is not installed';
        case 'ocg':
          return channelsTool?.present
            ? `ocg ${channelsTool.version ?? ''}${latestNote(channelsTool)}${channelsTool.daemon ? ` · daemon ${channelsTool.daemon}` : ''}`.trim()
            : 'ocg is not installed';
        case 'cua':
          return 'Configure Computer use in Settings';
        default:
          return '';
      }
    };

    for (const skill of envelope.skills) {
      const statusText = builtinLabel(skill);
      const statusTone = !skill.installed ? 'neutral' : (skill.managed && skill.upToDate ? 'neutral' : 'warn');
      const card = el('div', 'builtin-skill-row');
      const main = el('div', 'builtin-skill-main');
      const head = el('div', 'builtin-skill-head');
      head.append(el('span', 'builtin-skill-title', skill.title));
      head.append(el('span', `builtin-status-pill ${statusTone}`, statusText));
      main.append(head);
      main.append(el('div', 'builtin-skill-desc', skill.description));
      const runtime = runtimeLine(skill);
      const metaParts = [skill.version ? `v${skill.version}` : '', runtime].filter(Boolean);
      if (metaParts.length) main.append(el('div', 'builtin-skill-meta', metaParts.join(' · ')));
      if (skill.coveredBy) {
        main.append(el('div', 'builtin-skill-meta', `Using ${skill.coveredBy}`));
      }
      card.append(main);

      const actions = el('div', 'builtin-skill-actions');

      if (!skill.installed && !skill.coveredBy && skill.runtime !== 'cua') {
        const install = el('button', 'btn small primary', 'Install');
        install.onclick = () => void runBuiltin(skill, false);
        actions.append(install);
      }
      if (skill.installed && !skill.upToDate) {
        const force = !skill.managed || skill.detail.includes('modified');
        const restore = el('button', 'btn small primary', force ? 'Restore' : 'Update');
        restore.title = force ? 'Overwrite the local copy with the packaged version' : 'Replace the outdated packaged copy';
        restore.onclick = () => {
          if (!force || window.confirm(`Overwrite ${skill.targetDir} with the packaged ${skill.title} copy?`)) void runBuiltin(skill, force);
        };
        actions.append(restore);
      }
      if (skill.runtime === 'browser-use' && !browserTool?.present) {
        const installTool = el('button', 'btn small', 'Install browser-use CLI');
        installTool.onclick = async () => {
          const confirmed = window.confirm('Install browser-use with uv, pipx or pip (whichever is available)?\n\nThe installer runs locally and may take a few minutes.');
          if (!confirmed) return;
          installTool.disabled = true;
          installTool.textContent = 'Installing…';
          const result = await window.coreai.browserInstallTool();
          toast(result.ok ? `browser-use installed: ${result.detail}` : `browser-use install failed: ${result.detail}`, result.ok ? '' : 'error');
          await refresh();
        };
        actions.append(installTool);
      }
      if (skill.runtime === 'ocg' && !channelsTool?.present) {
        const installTool = el('button', 'btn small', 'Install OCG');
        installTool.onclick = async () => {
          const confirmed = window.confirm('Install openclaw-channel-gateway with npm?\n\nRequires Node.js 22.12+. Channel credentials and QR login stay local.');
          if (!confirmed) return;
          installTool.disabled = true;
          installTool.textContent = 'Installing…';
          const result = await window.coreai.channelsInstallTool();
          toast(result.ok ? `OCG installed: ${result.detail}` : `OCG install failed: ${result.detail}`, result.ok ? '' : 'error');
          await refresh();
        };
        actions.append(installTool);
      }
      if (skill.runtime === 'browser-use' && browserTool?.present && (browserTool.updateAvailable || !browserTool.latest)) {
        const updateTool = el('button', 'btn small', 'Update browser-use');
        updateTool.title = browserTool.latest ? `Update to ${browserTool.latest}` : 'Reinstall the latest release';
        updateTool.onclick = async () => {
          const confirmed = window.confirm('Update browser-use to the latest release with uv, pipx or pip?');
          if (!confirmed) return;
          updateTool.disabled = true;
          updateTool.textContent = 'Updating…';
          const result = await window.coreai.browserInstallTool();
          toast(result.ok ? `browser-use updated: ${result.detail}` : `browser-use update failed: ${result.detail}`, result.ok ? '' : 'error');
          await refresh();
        };
        actions.append(updateTool);
      }
      if (skill.runtime === 'ocg' && channelsTool?.present && (channelsTool.updateAvailable || !channelsTool.latest)) {
        const updateTool = el('button', 'btn small', 'Update OCG');
        updateTool.title = channelsTool.latest ? `Update to ${channelsTool.latest}` : 'Reinstall the latest release';
        updateTool.onclick = async () => {
          const confirmed = window.confirm('Update openclaw-channel-gateway to the latest release?\n\nThe local OCG daemon restarts so the new build is loaded.');
          if (!confirmed) return;
          updateTool.disabled = true;
          updateTool.textContent = 'Updating…';
          const result = await window.coreai.channelsInstallTool();
          toast(result.ok ? `OCG updated: ${result.detail}` : `OCG update failed: ${result.detail}`, result.ok ? '' : 'error');
          await refresh();
        };
        actions.append(updateTool);
      }
      if (skill.runtime === 'cua') {
        const settings = el('button', 'btn small', 'Settings');
        settings.onclick = goSettings;
        actions.append(settings);
      }
      if (skill.docsUrl) {
        const docs = el('button', 'btn small', 'Docs');
        docs.onclick = () => void window.coreai.openExternal(skill.docsUrl);
        actions.append(docs);
      }
      if (skill.managed && skill.name !== 'core-ai-cli-manual') {
        const remove = el('button', 'btn small danger', 'Remove');
        remove.title = 'Remove the desktop-managed copy; the engine reloads';
        remove.onclick = async () => {
          if (!window.confirm(`Remove the built-in ${skill.title} skill from disk?\n\n${skill.targetDir}\n\nYou can install it again from this panel.`)) return;
          const result = await window.coreai.builtinRemove(skill.name);
          toast(result.ok ? `Removed ${skill.title}` : `Could not remove ${skill.title}: ${result.detail}`, result.ok ? '' : 'error');
          await refresh();
        };
        actions.append(remove);
      }
      if (actions.childElementCount > 0) card.append(actions);
      grid.append(card);
    }
    builtinHost.append(grid);
  }

  async function runBuiltin(skill: BuiltinSkillEntry, force: boolean): Promise<void> {
    const result = await window.coreai.builtinInstall(skill.name, force);
    toast(result.ok ? `${skill.title}: ${result.detail}` : `${skill.title}: ${result.detail}`, result.ok ? '' : 'error');
    await refresh();
  }

  const renderRows = (listed: any, checking: boolean): void => {
    listHost.replaceChildren();
    const skills: any[] = listed.skills ?? [];
    if (!skills.length) {
      listHost.append(el('div', 'notice', 'No skills yet.'));
      return;
    }
    if (checking) {
      listHost.append(el('div', 'hint', 'Checking the skill hub for updates…'));
    } else if (!listed.signedIn && !listed.connected) {
      listHost.append(el('div', 'notice', 'Sign in to core-ai-server to check for skill updates.'));
    }
    if (skills.some((skill: any) => skill.state === 'outdated')) {
      const bar = el('div');
      bar.style.margin = '0 0 10px';
      const all = el('button', 'btn small primary', 'Update all');
      all.onclick = () => void runUpdate(null, false);
      bar.append(all);
      listHost.append(bar);
    }
    const table = el('table');
    const headRow = el('tr');
    for (const label of ['Name', 'Source', 'State', 'Path', '']) headRow.append(el('th', undefined, label));
    table.append(headRow);
    for (const skill of skills) {
      const row = el('tr');
      const info = skillState(skill, Boolean(listed.connected) && !checking);
      const builtin = builtinByPath.get(String(skill.path ?? ''));
      row.append(el('td', undefined, skill.name));
      row.append(el('td', undefined, builtin ? 'built-in' : skill.source));
      const stateCell = el('td', undefined,
        checking && String(skill.state ?? '') === 'unmodified' ? 'Checking…' : builtin ? builtinStatusLabel(builtin) : info.label);
      if (info.update && skill.qualifiedName) {
        const button = el('button', 'btn small primary', info.force ? 'Overwrite' : 'Update');
        button.style.marginLeft = '8px';
        button.onclick = () => void runUpdate(String(skill.qualifiedName), info.force);
        stateCell.append(button);
      }
      row.append(stateCell);
      row.append(el('td', 'mono', skill.path));
      const actionsCell = el('td');
      const remove = el('button', 'btn small danger', 'Delete') as HTMLButtonElement;
      remove.title = 'Delete this skill from disk';
      remove.onclick = async () => {
        const hubNote = skill.hub ? ' It can be pulled again from the Hub.' : '';
        const builtinNote = builtin ? ' This is a built-in skill; the desktop can restore it from the installer.' : '';
        if (!window.confirm(`Delete skill "${skill.name}" from disk?${hubNote}${builtinNote}\n\n${skill.path}`)) return;
        remove.disabled = true;
        if (builtin) {
          const result = await window.coreai.builtinRemove(builtin.name);
          if (!result.ok) {
            toast(`Could not remove ${skill.name}: ${result.detail}`, 'error');
            remove.disabled = false;
            return;
          }
        } else {
          const outcome = await call('skills/delete', { path: skill.path });
          if (!outcome) {
            remove.disabled = false;
            return;
          }
        }
        toast(`Deleted ${skill.name}`);
        hubSnapshot = null;
        await refresh();
      };
      actionsCell.append(remove);
      row.append(actionsCell);
      table.append(row);
    }
    listHost.append(table);
  };

  const runUpdate = async (qualifiedName: string | null, force: boolean): Promise<void> => {
    if (force && !window.confirm(`Overwrite local changes in ${qualifiedName ?? 'every hub skill'}?`)) return;
    const outcome = await callEnvelope('hub/skills/update', {
      ...(qualifiedName ? { name: qualifiedName } : {}),
      ...(force ? { force: true } : {}),
    });
    if (!outcome.ok) {
      toast(`Skill update failed: ${outcome.error?.message ?? 'request failed'}`, 'error');
      return;
    }
    const updated: string[] = outcome.result?.updated ?? [];
    const skipped: string[] = outcome.result?.skipped ?? [];
    toast(updated.length ? `Updated ${updated.join(', ')}`
      : skipped.length ? `Nothing to update (${skipped.length} skipped)` : 'Nothing to update');
    await refresh();
  };

  /**
   * Two passes: the local inventory paints immediately, then the hub check fills in the freshness
   * column. The first pass never waits on the network, which is what made the page feel stuck.
   */
  let skillsRefreshToken = 0;

  const refresh = async (): Promise<void> => {
    const token = ++skillsRefreshToken;
    listHost.replaceChildren(loadingLine('Loading skills…'));
    await refreshBuiltins();
    if (token !== skillsRefreshToken) return;
    const local = await call('skills/list', { localOnly: true });
    if (token !== skillsRefreshToken) return;
    if (!local) {
      listHost.replaceChildren(el('div', 'notice error', 'Could not load skills from the workspace engine.'));
      return;
    }
    // An engine without the signedIn field already answered with server digests (no two-phase).
    const twoPhase = local.signedIn === true;
    renderRows(local, twoPhase);
    if (!twoPhase) return;
    const verified = await call('skills/list', {});
    if (token !== skillsRefreshToken) return;
    if (!verified) {
      renderRows(local, false);
      return;
    }
    renderRows(verified, false);
  };

  // Paint the shell immediately; the list is filled once the local scan returns.
  void refresh();
  return root;
}

/** Memory files are markdown; render them with the assistant palette, plain text stays verbatim. */
function memoryPreview(content: string, path: string): HTMLElement {
  if (!/\.(md|markdown)$/i.test(path)) return el('pre', undefined, content);
  const wrap = el('div', 'bubble md');
  const body = el('div', 'md-body');
  wrap.append(body);
  renderMarkdownInto(body, content);
  return wrap;
}

async function renderMemoryPanel(): Promise<HTMLElement> {
  const { root, body } = panel('Memory', 'Global preferences (~/.core-ai/MEMORY.md) + knowledge wiki / episodes / daily-logs ({workspace}/.core-ai)');
  root.classList.add('memory-panel');
  const listed = await call('memory/list', { limit: 300 });
  if (!listed) return root;
  const files: any[] = listed.files ?? [];
  const actions = el('div', 'memory-actions');
  const maintain = el('button', 'btn small', 'Maintain index') as HTMLButtonElement;
  maintain.type = 'button';
  maintain.onclick = async () => {
    maintain.disabled = true;
    maintain.textContent = 'Maintaining…';
    const result = await call('memory/maintain', {});
    maintain.disabled = false;
    maintain.textContent = 'Maintain index';
    if (!result) return;
    if (result.available === false) {
      toast('Memory is disabled for this workspace', 'warn');
      return;
    }
    if (result.running) {
      toast('Memory maintenance is already running');
      return;
    }
    toast(`Memory maintained: +${result.added} -${result.removed} ~${result.updated}`);
    void renderContent();
  };
  actions.append(maintain);
  const curate = el('button', 'btn small', 'Curate memory') as HTMLButtonElement;
  curate.type = 'button';
  curate.onclick = async () => {
    curate.disabled = true;
    curate.textContent = 'Curating…';
    const result = await call('memory/maintain', { deep: true });
    curate.disabled = false;
    curate.textContent = 'Curate memory';
    if (!result) return;
    if (result.available === false) {
      toast('Memory is disabled for this workspace', 'warn');
      return;
    }
    if (result.running) {
      toast('Memory maintenance is already running');
      return;
    }
    if (result.completed === false) {
      toast('Memory curator failed', 'warn');
      return;
    }
    toast(`Memory curated: +${result.added ?? 0} -${result.removed ?? 0} ~${result.updated ?? 0}`);
    void renderContent();
  };
  actions.append(curate);
  const layout = el('div', 'memory-list');
  const items = el('div', 'file-items');
  const preview = el('div', 'file-preview');
  preview.append(el('div', 'notice', 'Select a file on the left to preview'));
  if (files.length === 0) {
    items.append(el('div', 'notice', 'No memory files yet. Click “Maintain index” or “Curate memory” to build workspace memory.'));
  }
  for (const file of files) {
    const item = el('button', 'file-item');
    if (String(file.path).startsWith('global/')) item.classList.add('global');
    item.append(el('span', 'path', file.path));
    item.append(el('span', 'meta', `${fmtBytes(file.size)} · ${fmtTime(file.modifiedAt)}`));
    item.onclick = async () => {
      const read = await call('memory/read', { path: file.path });
      if (!read) return;
      preview.replaceChildren(memoryPreview(read.content ?? '', file.path));
    };
    items.append(item);
  }
  layout.append(items, preview);
  body.append(actions, layout);
  return root;
}

/**
 * A settings section whose body starts collapsed: long content (permission rules) would otherwise
 * push every section below it off screen. The hint stays visible so the counts are readable closed.
 */
function collapsibleSettingsSection(title: string, hint: string): { root: HTMLElement; body: HTMLElement } {
  const root = el('section', 'settings-section');
  const head = el('div', 'settings-section-head');
  head.append(el('h2', undefined, title));
  const toggle = el('button', 'btn small settings-section-toggle') as HTMLButtonElement;
  toggle.type = 'button';
  toggle.setAttribute('aria-expanded', 'false');
  const toggleLabel = el('span', undefined, 'Show');
  toggle.append(el('span', 'settings-section-chevron'), toggleLabel);
  const body = el('div');
  body.hidden = true;
  let open = false;
  const setOpen = (next: boolean): void => {
    open = next;
    body.hidden = !open;
    toggle.setAttribute('aria-expanded', String(open));
    toggle.title = open ? `Collapse ${title}` : `Expand ${title}`;
    toggleLabel.textContent = open ? 'Hide' : 'Show';
    toggle.querySelector('.settings-section-chevron')?.replaceChildren(icon(open ? 'chevron-down' : 'chevron-right'));
  };
  toggle.onclick = () => setOpen(!open);
  head.append(toggle);
  root.append(head, el('div', 'hint', hint), body);
  setOpen(false);
  return { root, body };
}

/**
 * Settings sections that probe external tools (CLI versions, daemon state, version lookups) take
 * seconds; the rest of the panel paints immediately and each section fills its slot when ready.
 */
function settingsAsyncSection(load: () => Promise<HTMLElement>, sectionId?: string): HTMLElement {
  const slot = el('div', 'settings-async-slot');
  if (sectionId) slot.dataset.settingsSection = sectionId;
  slot.append(loadingLine('Loading…'));
  void load().then(
    (section) => {
      slot.replaceWith(section);
    },
    (error: unknown) => {
      slot.replaceChildren(el('div', 'notice error', error instanceof Error ? error.message : String(error)));
    },
  );
  return slot;
}

async function renderWatchesSection(): Promise<HTMLElement> {
  const section = collapsibleSettingsSection('Watches', 'Task run watches created from IM conversations');
  const result = await window.coreai.observationsList().catch((error: unknown): {
    ok: boolean; watches?: ObservationWatchView[]; error?: string;
  } => ({ ok: false, error: error instanceof Error ? error.message : String(error) }));
  if (!result.ok) {
    section.body.append(el('div', 'hint', `Watch store unavailable: ${result.error ?? 'unknown error'}`));
    return section.root;
  }
  const watches = result.watches ?? [];
  if (watches.length === 0) {
    section.body.append(el('div', 'hint', 'No watches yet. Ask the channel agent to tell you when a task run ends.'));
    return section.root;
  }
  const grid = el('dl', 'settings-grid');
  for (const watch of watches) {
    const alias = watch.sourceAlias || watch.sourceSessionId;
    grid.append(el('dt', undefined, alias));
    const cell = el('dd');
    const status = [watch.state, watch.deliveryState ? `delivery: ${watch.deliveryState}` : 'delivery: pending']
      .filter(Boolean).join(' · ');
    cell.append(el('div', undefined, status));
    cell.append(el('div', 'hint',
      `${watch.channel} · ${watch.targetMasked} · run ${watch.taskRunId.slice(0, 12)}… · expires ${new Date(watch.expiresAt).toLocaleString()}`));
    if (watch.lastError) cell.append(el('div', 'hint', `last error: ${watch.lastError}`));
    if (watch.state === 'active' || watch.state === 'matched') {
      const cancel = el('button', 'btn small', 'Cancel watch') as HTMLButtonElement;
      cancel.onclick = async () => {
        if (!window.confirm(`Cancel watch ${watch.watchId.slice(0, 12)}…? This does not stop the source task.`)) return;
        const cancelled = await window.coreai.observationsCancel(watch.watchId);
        if (!cancelled.ok) {
          toast(`Could not cancel watch: ${cancelled.error ?? 'unknown error'}`, 'error');
          return;
        }
        toast('Watch cancelled');
        if (state.nav === 'settings') await renderContent();
      };
      cell.append(cancel);
    }
    grid.append(cell);
  }
  section.body.append(grid);
  return section.root;
}

let chatBackgroundMenu: HTMLElement | null = null;
let disposeChatBackgroundMenu: (() => void) | null = null;

function closeChatBackgroundMenu(): void {
  chatBackgroundMenu?.remove();
  chatBackgroundMenu = null;
  disposeChatBackgroundMenu?.();
  disposeChatBackgroundMenu = null;
}

const CHAT_BACKGROUND_MENU_EXCLUDES = [
  '.chat-header',
  '.composer',
  '.composer-card',
  '.approval-bar',
  '.trace-pane',
  '.workspace-trust-banner',
  '.msg',
  '.task-note',
  '.plan-block',
  '.rich-card',
  '.remote-banner',
  '.attachment-lightbox',
  '.image-context-menu',
  'img',
  'button',
  'input',
  'textarea',
  'select',
  'a',
  '[contenteditable="true"]',
].join(', ');

function isChatBackgroundContextTarget(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) return false;
  if (!target.closest('.chat-main')) return false;
  return !target.closest(CHAT_BACKGROUND_MENU_EXCLUDES);
}

/** Right-click on the chat background: pick or clear the background image without leaving the chat. */
function openChatBackgroundMenu(x: number, y: number): void {
  closeChatBackgroundMenu();
  closeImageContextMenu();
  const menu = el('div', 'chat-bg-menu');
  menu.setAttribute('role', 'menu');

  const choose = el('button', 'chat-bg-menu-item') as HTMLButtonElement;
  choose.type = 'button';
  choose.setAttribute('role', 'menuitem');
  choose.append(icon('image'), el('span', undefined, state.chatBackgroundImage ? 'Change background image…' : 'Set background image…'));
  choose.onclick = () => {
    closeChatBackgroundMenu();
    void pickChatBackground();
  };
  menu.append(choose);

  if (state.chatBackgroundImage) {
    const remove = el('button', 'chat-bg-menu-item danger') as HTMLButtonElement;
    remove.type = 'button';
    remove.setAttribute('role', 'menuitem');
    remove.append(icon('trash'), el('span', undefined, 'Remove background image'));
    remove.onclick = () => {
      closeChatBackgroundMenu();
      void clearChatBackground();
    };
    menu.append(remove);
  }

  document.body.append(menu);
  const maxLeft = Math.max(8, window.innerWidth - menu.offsetWidth - 8);
  const maxTop = Math.max(8, window.innerHeight - menu.offsetHeight - 8);
  menu.style.left = `${Math.min(Math.max(8, x), maxLeft)}px`;
  menu.style.top = `${Math.min(Math.max(8, y), maxTop)}px`;
  chatBackgroundMenu = menu;

  const onDown = (event: MouseEvent) => {
    if (!menu.contains(event.target as Node)) closeChatBackgroundMenu();
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') closeChatBackgroundMenu();
  };
  const onDismiss = () => closeChatBackgroundMenu();
  const timer = window.setTimeout(() => {
    if (chatBackgroundMenu === menu) document.addEventListener('mousedown', onDown);
  }, 0);
  document.addEventListener('keydown', onKey);
  document.addEventListener('scroll', onDismiss, true);
  window.addEventListener('resize', onDismiss);
  window.addEventListener('blur', onDismiss);
  disposeChatBackgroundMenu = () => {
    window.clearTimeout(timer);
    document.removeEventListener('mousedown', onDown);
    document.removeEventListener('keydown', onKey);
    document.removeEventListener('scroll', onDismiss, true);
    window.removeEventListener('resize', onDismiss);
    window.removeEventListener('blur', onDismiss);
  };
}

interface ChatOpacityControl {
  row: HTMLElement;
  slider: HTMLInputElement;
  value: HTMLElement;
  sync: (disabled: boolean, opacity: number) => void;
}

function chatOpacityControl(label: string, ariaLabel: string, onChange: (opacity: number) => void): ChatOpacityControl {
  const row = el('label', 'chat-bg-opacity');
  const title = el('span', 'chat-bg-opacity-label', label);
  const slider = el('input') as HTMLInputElement;
  slider.type = 'range';
  slider.min = '0';
  slider.max = '100';
  slider.step = '1';
  slider.setAttribute('aria-label', ariaLabel);
  const value = el('span', 'chat-bg-opacity-value');
  row.append(title, slider, value);
  slider.oninput = () => onChange(Number(slider.value));
  return {
    row,
    slider,
    value,
    sync: (disabled: boolean, opacity: number) => {
      slider.disabled = disabled;
      slider.value = String(opacity);
      value.textContent = `${opacity}%`;
    },
  };
}

function renderChatBackgroundSection(): HTMLElement {
  const root = el('div', 'chat-bg-setting');
  const preview = el('div', 'chat-bg-preview');
  const previewImage = el('div', 'chat-bg-preview-image');
  const previewBubble = el('div', 'chat-bg-preview-bubble', 'Aa');
  const previewEmpty = el('span', 'chat-bg-preview-empty', 'No image');
  preview.append(previewImage, previewBubble, previewEmpty);

  const controls = el('div', 'chat-bg-controls');
  const fileRow = el('div', 'chat-bg-file');
  const choose = el('button', 'btn small primary') as HTMLButtonElement;
  choose.type = 'button';
  const remove = el('button', 'btn small', 'Remove') as HTMLButtonElement;
  remove.type = 'button';
  const name = el('span', 'chat-bg-name');
  fileRow.append(choose, remove, name);

  let hasImage = false;
  const syncSlider = (control: ChatOpacityControl, opacity: number): void => control.sync(!hasImage, opacity);

  const imageOpacity = chatOpacityControl('Image opacity', 'Chat background image opacity', (raw) => {
    state.chatBackgroundOpacity = normalizeChatBackgroundOpacity(raw);
    applyChatBackgroundStyles();
    sync();
  });
  const messageOpacity = chatOpacityControl('Message opacity', 'Chat message opacity', (raw) => {
    state.chatMessageOpacity = normalizeChatMessageOpacity(raw);
    applyChatBackgroundStyles();
    sync();
  });
  imageOpacity.slider.onchange = async () => {
    const value = state.chatBackgroundOpacity;
    try {
      const saved = await window.coreai.setSettings({ chatBackgroundOpacity: value });
      state.chatBackgroundOpacity = normalizeChatBackgroundOpacity(saved?.chatBackgroundOpacity);
    } catch (error) {
      toast(`Could not save background opacity: ${cleanIpcError(error)}`, 'error');
    }
    applyChatBackgroundStyles();
    sync();
  };
  messageOpacity.slider.onchange = async () => {
    const value = state.chatMessageOpacity;
    try {
      const saved = await window.coreai.setSettings({ chatMessageOpacity: value });
      state.chatMessageOpacity = normalizeChatMessageOpacity(saved?.chatMessageOpacity);
    } catch (error) {
      toast(`Could not save message opacity: ${cleanIpcError(error)}`, 'error');
    }
    applyChatBackgroundStyles();
    sync();
  };

  controls.append(fileRow, imageOpacity.row, messageOpacity.row);
  root.append(preview, controls);

  const sync = (): void => {
    const url = chatBackgroundUrl(state.chatBackgroundImage);
    hasImage = Boolean(url);
    preview.classList.toggle('has-image', hasImage);
    previewImage.style.backgroundImage = url ? `url("${url}")` : 'none';
    previewImage.style.opacity = String(state.chatBackgroundOpacity / 100);
    name.textContent = url ? (state.chatBackgroundName || 'Custom image') : 'No image selected';
    name.title = name.textContent;
    choose.textContent = url ? 'Change image…' : 'Choose image…';
    remove.disabled = !hasImage;
    syncSlider(imageOpacity, state.chatBackgroundOpacity);
    syncSlider(messageOpacity, state.chatMessageOpacity);
  };

  choose.onclick = async () => {
    choose.disabled = true;
    await pickChatBackground();
    choose.disabled = false;
    sync();
  };
  remove.onclick = async () => {
    remove.disabled = true;
    await clearChatBackground();
    sync();
  };
  sync();
  return root;
}

async function renderSettingsPanel(): Promise<HTMLElement> {
  const root = el('div', 'panel settings-panel-shell');
  const info = state.info ?? (await window.coreai.info());
  state.info = info;
  const currentSettings = await window.coreai.getSettings();
  syncChatBackgroundFromSettings(currentSettings);
  syncThemeFromSettings(currentSettings);
  syncChristmasFromSettings(currentSettings);

  const tabs: Array<[SettingsTabKey, string]> = [
    ['general', 'General'],
    ['appearance', 'Appearance'],
    ['models', 'Models & Gateway'],
    ['tools', 'MCP & Tools'],
    ['channels', 'Channels & Tasks'],
    ['about', 'About & Diagnostics'],
  ];

  const navCol = el('nav', 'settings-subnav');
  const backBtn = el('button', 'settings-back-btn') as HTMLButtonElement;
  backBtn.type = 'button';
  backBtn.append(icon('chevron-left'), el('span', undefined, 'Back'));
  backBtn.title = 'Return to workspace (Esc)';
  backBtn.onclick = () => {
    state.nav = lastNonSettingsNav === 'settings' ? 'sessions' : lastNonSettingsNav;
    renderSidebar();
    void renderContent();
  };
  navCol.append(backBtn, el('div', 'settings-subnav-title', 'Settings'));
  const panes = new Map<SettingsTabKey, HTMLElement>();
  const tabButtons = new Map<SettingsTabKey, HTMLButtonElement>();

  const formRow = (label: string, description: string, control: HTMLElement): HTMLElement => {
    const row = el('div', 'form-row');
    const meta = el('div', 'form-row-meta');
    meta.append(el('div', 'form-row-label', label));
    if (description) meta.append(el('div', 'form-row-desc', description));
    const ctrl = el('div', 'form-row-control');
    ctrl.append(control);
    row.append(meta, ctrl);
    return row;
  };

  const selectTab = (key: SettingsTabKey): void => {
    activeSettingsTab = key;
    for (const [k, btn] of tabButtons) btn.classList.toggle('active', k === key);
    for (const [k, pane] of panes) pane.hidden = k !== key;
  };

  for (const [key, label] of tabs) {
    const btn = el('button', `settings-subnav-item${activeSettingsTab === key ? ' active' : ''}`, label) as HTMLButtonElement;
    btn.type = 'button';
    btn.onclick = () => selectTab(key);
    tabButtons.set(key, btn);
    navCol.append(btn);
  }

  const contentCol = el('div', 'settings-content-col');
  const makePane = (key: SettingsTabKey, title: string, subtitle: string): HTMLElement => {
    const pane = el('div', 'settings-tab-pane');
    pane.dataset.settingsTab = key;
    pane.hidden = activeSettingsTab !== key;
    const head = el('div', 'settings-tab-head');
    head.append(el('h1', undefined, title), el('div', 'hint', subtitle));
    pane.append(head);
    panes.set(key, pane);
    contentCol.append(pane);
    return pane;
  };

  // --- Tab 1: General ---
  const generalPane = makePane('general', 'General', 'Approval policy, turn limits, startup behavior, and local execution switches.');
  const generalCard = el('div', 'settings-card settings-rows-card');
  const policy = el('select') as HTMLSelectElement;
  for (const [value, label] of [['ask', 'Ask'], ['workspace-auto', 'Workspace auto'], ['full', 'Full access']] as const) {
    const option = el('option', undefined, label);
    option.value = value;
    policy.append(option);
  }
  policy.value = state.approvalPolicy;
  policy.onchange = async () => {
    state.approvalPolicy = policy.value;
    await window.coreai.setSettings({ approvalPolicy: policy.value });
    renderComposerControls();
    toast(state.workspace
      ? `Approval policy set to ${policy.value} (the engine restarts to apply it)`
      : `Approval policy set to ${policy.value} (applies once a workspace engine starts)`);
  };
  generalCard.append(formRow(
    'Approval policy',
    'Controls when local tools require your confirmation before running.',
    policy,
  ));

  if (state.workspace) {
    const maxTurn = await call('maxturn/get', {});
    if (maxTurn) {
      const fallback = String(maxTurn.value ?? 100);
      const turnsInput = el('input', 'settings-input settings-input-num') as HTMLInputElement;
      turnsInput.type = 'number';
      turnsInput.min = '1';
      turnsInput.step = '1';
      turnsInput.value = fallback;
      turnsInput.onchange = async () => {
        const value = Number.parseInt(turnsInput.value, 10);
        if (!Number.isInteger(value) || value < 1) {
          turnsInput.value = fallback;
          toast('Max turns must be a positive integer', 'error');
          return;
        }
        const applied = await call('maxturn/set', { value });
        if (!applied) {
          turnsInput.value = fallback;
          return;
        }
        if (state.status === 'running') {
          state.pendingEngineRestart = true;
          toast(`Max turns: ${value} — applies when this turn ends`);
          return;
        }
        toast(`Max turns: ${value} — reloading engine…`);
        await restartWorkspaceEngine();
      };
      generalCard.append(formRow(
        'Max turns per message',
        'Maximum agent steps per reply (default 100, shared with CLI).',
        turnsInput,
      ));
    }
  }

  const linkSelect = el('select') as HTMLSelectElement;
  linkSelect.dataset.role = 'chat-link-target';
  for (const [value, label] of [['panel', 'Side panel'], ['system', 'Default browser']] as const) {
    const option = el('option', undefined, label);
    option.value = value;
    linkSelect.append(option);
  }
  linkSelect.value = normalizeLinkTarget(currentSettings?.chatLinkTarget);
  linkSelect.onchange = async () => {
    const saved = await window.coreai.setSettings({ chatLinkTarget: linkSelect.value });
    chatLinkTarget = normalizeLinkTarget(saved?.chatLinkTarget);
    linkSelect.value = chatLinkTarget;
    toast(chatLinkTarget === 'panel' ? 'Links in chats open in the side panel' : 'Links in chats open in your default browser');
  };
  generalCard.append(formRow(
    'Open chat links in',
    `The side panel's browser keeps the page next to the conversation. ${isMacPlatform() ? '⌘-click' : 'Ctrl+click'} always opens your default browser, and so do links in Cloud chats.`,
    linkSelect,
  ));
  generalPane.append(generalCard);

  const desktopCard = el('div', 'settings-card settings-rows-card');
  const loginSupported = state.info?.platform === 'win32' || state.info?.platform === 'darwin';
  if (loginSupported) {
    const launchToggle = el('input', 'switch') as HTMLInputElement;
    launchToggle.type = 'checkbox';
    launchToggle.checked = currentSettings?.launchAtLogin !== false;
    launchToggle.onchange = async () => {
      const saved = await window.coreai.setSettings({ launchAtLogin: launchToggle.checked });
      launchToggle.checked = saved?.launchAtLogin !== false;
      toast(launchToggle.checked ? 'Start at login enabled' : 'Start at login disabled');
    };
    desktopCard.append(formRow(
      'Start at login',
      'Launch core-ai-desktop when you sign in. Closing the window keeps it in the tray.',
      launchToggle,
    ));
  }

  const continueToggle = el('input', 'switch') as HTMLInputElement;
  continueToggle.type = 'checkbox';
  continueToggle.checked = currentSettings?.continueInterrupted !== false;
  continueToggle.onchange = async () => {
    const saved = await window.coreai.setSettings({ continueInterrupted: continueToggle.checked });
    continueInterrupted = saved?.continueInterrupted !== false;
    continueToggle.checked = continueInterrupted;
    toast(continueToggle.checked ? 'Interrupted sessions will continue by themselves' : 'Interrupted sessions will wait for you');
  };
  desktopCard.append(formRow(
    'Continue interrupted sessions',
    'Sessions still working when core-ai quits, updates or crashes pick up where they left off on the next start (within a day).',
    continueToggle,
  ));

  const systemNotifyToggle = el('input', 'switch') as HTMLInputElement;
  systemNotifyToggle.type = 'checkbox';
  systemNotifyToggle.checked = currentSettings?.systemNotifications !== false;
  systemNotifyToggle.onchange = async () => {
    const saved = await window.coreai.setSettings({ systemNotifications: systemNotifyToggle.checked });
    systemNotifyToggle.checked = saved?.systemNotifications !== false;
    toast(systemNotifyToggle.checked ? 'System notifications enabled' : 'System notifications disabled');
  };
  desktopCard.append(formRow(
    'System notifications',
    'Show a system notification when a session finishes while the window is in the background (not focused, minimized, or in the tray).',
    systemNotifyToggle,
  ));

  const backgroundToggle = el('input', 'switch') as HTMLInputElement;
  backgroundToggle.type = 'checkbox';
  backgroundToggle.checked = currentSettings?.backgroundScheduling === true;
  backgroundToggle.onchange = async () => {
    await window.coreai.setSettings({ backgroundScheduling: backgroundToggle.checked });
    state.info.backgroundScheduling = backgroundToggle.checked;
    toast(backgroundToggle.checked ? 'Background scheduling enabled' : 'Background scheduling disabled');
  };
  desktopCard.append(formRow(
    'Background scheduled tasks',
    'Wake idle workspaces so local scheduled tasks run while the window is closed.',
    backgroundToggle,
  ));

  const brokerToggle = el('input', 'switch') as HTMLInputElement;
  brokerToggle.type = 'checkbox';
  brokerToggle.checked = currentSettings?.sdkBrokerEnabled === true;
  brokerToggle.onchange = async () => {
    const saved = await window.coreai.setSettings({ sdkBrokerEnabled: brokerToggle.checked });
    brokerToggle.checked = saved?.sdkBrokerEnabled === true;
    toast(brokerToggle.checked ? 'Skill SDK broker enabled — restarting engine' : 'Skill SDK broker disabled — restarting engine');
  };
  desktopCard.append(formRow(
    'Skill SDK broker (experimental)',
    'Allow skill scripts to call declared tools via a session-scoped loopback broker.',
    brokerToggle,
  ));
  generalPane.append(desktopCard);

  // --- Tab 2: Appearance (8 Studio Themes + Chat Background) ---
  const appearancePane = makePane('appearance', 'Appearance', 'Choose from 8 studio themes or match your operating system automatically.');
  const themesCard = el('div', 'settings-card');
  themesCard.append(renderAppearanceGallery(
    async (patch) => {
      const saved = await window.coreai.setSettings(patch);
      state.colorScheme = normalizeColorScheme(saved?.colorScheme);
      return saved;
    },
    (msg) => toast(msg),
  ));
  appearancePane.append(themesCard);

  const effectsCard = el('div', 'settings-card settings-rows-card');
  const glassSwitch = el('input', 'switch') as HTMLInputElement;
  glassSwitch.type = 'checkbox';
  glassSwitch.checked = state.frostedGlass;
  glassSwitch.dataset.role = 'frosted-glass-switch';
  glassSwitch.onchange = async () => {
    const next = glassSwitch.checked;
    state.frostedGlass = next;
    applyFrostedGlassStyles();
    try {
      await window.coreai.setSettings({ frostedGlass: next });
      toast(next ? 'Frosted glass enabled' : 'Frosted glass disabled');
    } catch (error) {
      state.frostedGlass = !next;
      glassSwitch.checked = !next;
      applyFrostedGlassStyles();
      toast(`Could not save frosted glass setting: ${cleanIpcError(error)}`, 'error');
    }
  };
  effectsCard.append(formRow(
    'Frosted glass',
    'Use translucent frosted-glass blur on headers, popovers, command palette, and wallpaper message cards.',
    glassSwitch,
  ));

  const xmasControls = el('div', 'form-row-control');
  const celebrateBtn = el('button', 'btn small', 'Celebrate') as HTMLButtonElement;
  celebrateBtn.type = 'button';
  celebrateBtn.hidden = !isChristmasEnabled();
  celebrateBtn.onclick = () => triggerChristmasBurst();
  const xmasSwitch = el('input', 'switch') as HTMLInputElement;
  xmasSwitch.type = 'checkbox';
  xmasSwitch.checked = isChristmasEnabled();
  xmasSwitch.dataset.role = 'christmas-switch';
  xmasSwitch.onchange = async () => {
    const next = xmasSwitch.checked;
    await setChristmasTheme(next, (patch) => window.coreai.setSettings(patch));
    celebrateBtn.hidden = !next;
    renderSidebarFooter();
    toast(next ? 'Christmas theme enabled' : 'Christmas theme disabled');
  };
  xmasControls.append(celebrateBtn, xmasSwitch);
  effectsCard.append(formRow(
    'Christmas theme',
    'Ambient snowfall, twinkling header lights, Santa-hat logo, and holiday keyword bursts (auto Dec 15 – Jan 3).',
    xmasControls,
  ));
  appearancePane.append(effectsCard);

  const bgCard = el('div', 'settings-card');
  bgCard.append(el('h2', undefined, 'Chat background'));
  bgCard.append(el('div', 'hint', 'Show an image behind the conversation. Message cards soften over wallpaper (with optional frosted glass above) to keep text readable.'));
  bgCard.append(renderChatBackgroundSection());
  appearancePane.append(bgCard);

  // --- Tab 3: Models & Gateway ---
  const modelsPane = makePane('models', 'Models & Gateway', 'Where your chats get their models, what a new chat starts with, and media generation.');
  modelsPane.append(await renderProvidersSection());
  if (state.workspace) modelsPane.append(await renderMediaGenerationSection());

  // --- Tab 4: MCP & Tools ---
  const toolsPane = makePane('tools', 'MCP & Tools', 'Workspace MCP servers, permission rules, built-in capabilities, browser automation, computer use, trust, and plugins.');
  if (state.workspace) toolsPane.append(await renderMcpServersSection());
  const permissions = state.workspace ? await call('permissions/get', {}) : null;
  if (permissions) {
    const section = collapsibleSettingsSection('Permission rules',
      `allow ${(permissions.allow ?? []).length} · deny ${(permissions.deny ?? []).length} (editing comes in a later batch)`);
    const pre = el('pre');
    pre.style.fontFamily = 'var(--mono)';
    pre.style.fontSize = '12px';
    pre.textContent = `allow:\n${(permissions.allow ?? []).join('\n')}\n\ndeny:\n${(permissions.deny ?? []).join('\n')}`;
    section.body.append(pre);
    toolsPane.append(section.root);
  }
  toolsPane.append(await renderBuiltinSkillsSection());
  toolsPane.append(settingsAsyncSection(renderBrowserAutomationSection));
  toolsPane.append(settingsAsyncSection(renderComputerUseSection));
  toolsPane.append(renderWorkspaceTrustSection());
  toolsPane.append(await renderPluginsSection());

  // --- Tab 5: Channels & Tasks ---
  const channelsPane = makePane('channels', 'Channels & Tasks', 'Local OpenClaw IM channel gateway and observation watches.');
  channelsPane.append(settingsAsyncSection(renderChannelsSection, 'im-channels'));
  channelsPane.append(await renderWatchesSection());

  // --- Tab 6: About & Diagnostics ---
  const aboutPane = makePane('about', 'About & Diagnostics', 'Desktop updates, signed release metadata, and local runtime paths.');
  aboutPane.append(renderAboutSection());
  const diagCard = el('div', 'settings-card');
  diagCard.append(el('h2', undefined, 'Diagnostics'));
  const diagGrid = el('dl', 'settings-grid');
  const diagRows: Array<[string, string]> = [
    ['Workspace', state.workspace ? workspaceLabel(state.workspace) : 'default (not created yet)'],
    ['Engine path', `${info.enginePath}${info.engineExists ? '' : '  (missing — run :core-ai-cli:installDist)'}`],
    ['Settings directory', info.userData],
  ];
  for (const [key, value] of diagRows) {
    diagGrid.append(el('dt', undefined, key));
    diagGrid.append(el('dd', undefined, value));
  }
  diagCard.append(diagGrid);
  aboutPane.append(diagCard);

  root.append(navCol, contentCol);
  return root;
}

function mcpTransportLabel(config: Record<string, unknown>): string {
  if (typeof config.command === 'string' && config.command) return `stdio · ${config.command}`;
  if (typeof config.url === 'string' && config.url) {
    try {
      const parsed = new URL(config.url.trim());
      const port = parsed.port ? `:${parsed.port}` : '';
      return `http · ${parsed.protocol}//${parsed.hostname}${port}${parsed.pathname}`;
    } catch {
      const stripped = config.url.replace(/(https?:\/\/)[^/@\s]+@/g, '$1').replace(/[?#].*$/, '');
      return `http · ${stripped}`;
    }
  }
  return 'no transport';
}

function parseLinePairs(text: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const raw of text.split('\n')) {
    const line = raw.trim();
    if (!line || line.startsWith('#')) continue;
    const index = line.indexOf('=');
    if (index <= 0) continue;
    out[line.slice(0, index).trim()] = line.slice(index + 1).trim();
  }
  return out;
}

function formatPairs(values: Record<string, unknown> | undefined): string {
  if (!values || typeof values !== 'object') return '';
  return Object.entries(values).map(([key, value]) => `${key}=${String(value)}`).join('\n');
}

/**
 * Settings → MCP servers. Definitions, secrets and processes are owned per workspace by the desktop
 * and pushed to that workspace's engine; the CLI's `.core-ai/MCP.json` is not read or written here.
 */
function renderMcpServersSection(): HTMLElement {
  const section = collapsibleSettingsSection('MCP servers',
    `Servers for ${state.workspace ? workspaceLabel(state.workspace) : 'this workspace'} · stored outside the repository, scoped to this workspace only`);
  const workspace = state.workspace;
  if (!workspace) {
    section.body.append(el('div', 'hint', 'Connect a workspace to manage its MCP servers.'));
    return section.root;
  }
  const loading = el('div', 'hint', 'Loading MCP servers…');
  section.body.append(loading);
  void loadMcpServersInto(section.body, workspace, loading);
  return section.root;
}

async function loadMcpServersInto(body: HTMLElement, workspace: string, loading: HTMLElement): Promise<void> {
  const result = await window.coreai.mcpList(workspace).catch((error: unknown): McpListResult => ({
    ok: false, error: error instanceof Error ? error.message : String(error),
  }));
  loading.remove();
  if (!result.ok) {
    body.append(el('div', 'hint', `MCP store unavailable: ${result.error ?? 'unknown error'}`));
    return;
  }
  if (!result.supported) {
    body.append(el('div', 'hint', 'This engine does not support desktop-managed MCP. Update the desktop/engine to configure MCP here.'));
    return;
  }
  const servers = result.servers ?? [];
  const [statusResult, importResult] = await Promise.all([
    window.coreai.mcpStatus(workspace).catch(() => null),
    window.coreai.mcpImportPreview(workspace).catch(() => null),
  ]);
  const status = statusResult?.ok ? statusResult.status : undefined;
  if (result.pendingReload) {
    body.append(el('div', 'hint', 'A configuration change is waiting for the current turn to finish; it will be applied automatically.'));
  }
  if (servers.length === 0) {
    body.append(el('div', 'hint', 'No MCP servers yet. Add one to give this workspace extra tools.'));
  } else {
    const runtime = new Map((status?.servers ?? []).map((entry) => [entry.name, entry]));
    const list = el('div', 'mcp-list');
    for (const server of servers) {
      const row = el('div', 'settings-actions');
      const label = el('div');
      label.style.flex = '1 1 260px';
      label.append(el('div', undefined, server.name));
      label.append(el('div', 'hint', mcpTransportLabel(server.config)));
      const stateInfo = runtime.get(server.name);
      const details = [server.enabled ? 'enabled' : 'disabled'];
      if (stateInfo) details.push(`${stateInfo.state.toLowerCase()}${stateInfo.toolCount ? ` · ${stateInfo.toolCount} tools` : ''}`);
      if (server.secretNames.length) details.push(`secrets: ${server.secretNames.join(', ')}`);
      label.append(el('div', 'hint', details.join(' · ')));
      row.append(label);
      const toggle = el('button', 'btn small', server.enabled ? 'Disable' : 'Enable') as HTMLButtonElement;
      toggle.onclick = async () => {
        const changed = await window.coreai.mcpSetEnabled(workspace, server.id, !server.enabled);
        if (!changed.ok) toast(`Could not update MCP server: ${changed.error ?? 'unknown error'}`, 'error');
        else if (changed.pending) toast('MCP change queued until the current turn finishes');
        await renderContent();
      };
      const edit = el('button', 'btn small', 'Edit') as HTMLButtonElement;
      edit.onclick = () => openMcpEditor(body, workspace, server, result.hash ?? null);
      const test = el('button', 'btn small', 'Test') as HTMLButtonElement;
      test.onclick = async () => {
        if (!server.enabled) {
          toast('Enable this MCP server before testing it', 'error');
          return;
        }
        test.disabled = true;
        test.textContent = 'Testing…';
        const probe = await window.coreai.mcpTest(workspace, server.name);
        test.disabled = false;
        test.textContent = 'Test';
        if (!probe.ok) toast(`MCP test failed: ${probe.error ?? 'unknown error'}`, 'error');
        else if (!probe.result?.ok) toast(probe.result?.error ?? 'MCP test failed', 'error');
        else toast(`Connected · ${(probe.result.tools ?? []).length} tools`);
      };
      const remove = el('button', 'btn small danger', 'Delete') as HTMLButtonElement;
      remove.onclick = async () => {
        if (!window.confirm(`Delete MCP server ${server.name}? A running engine is reloaded without it.`)) return;
        const deleted = await window.coreai.mcpRemove(workspace, server.id);
        if (!deleted.ok) toast(`Could not delete MCP server: ${deleted.error ?? 'unknown error'}`, 'error');
        await renderContent();
      };
      const copy = el('button', 'btn small', 'Copy JSON') as HTMLButtonElement;
      copy.onclick = async () => {
        await copyToClipboard(JSON.stringify({ [server.name]: server.config }, null, 2));
        toast(`Copied ${server.name} JSON`);
      };
      row.append(toggle, edit, test, copy, remove);
      list.append(row);
    }
    body.append(list);
  }
  if (status?.conflicts?.length) {
    body.append(el('div', 'hint',
      `Name conflicts: ${status.conflicts.map((conflict) => `${conflict.tool} (kept ${conflict.winner})`).join(', ')}`));
  }
  if (status?.invalidTools && Object.keys(status.invalidTools).length) {
    body.append(el('div', 'hint',
      `Rejected tools (name over 64 characters): ${Object.keys(status.invalidTools).join(', ')}`));
  }
  if (status?.rejected && Object.keys(status.rejected).length) {
    body.append(el('div', 'hint',
      `This engine skipped: ${Object.entries(status.rejected).map(([name, reason]) => `${name} (${reason})`).join('; ')}`));
  }
  if (status?.trusted === false) {
    body.append(el('div', 'hint', 'This workspace is restricted, so saved MCP servers are not loaded. Trust the workspace to run them.'));
  }
  if (importResult?.ok && importResult.sources?.length) {
    body.append(renderMcpImportPanel(workspace, importResult.sources));
  }
  const actions = el('div', 'settings-actions');
  const add = el('button', 'btn small primary', 'Add MCP server') as HTMLButtonElement;
  add.onclick = () => openMcpEditor(body, workspace, null, result.hash ?? null);
  const copyAll = el('button', 'btn small', 'Copy all JSON') as HTMLButtonElement;
  copyAll.onclick = async () => {
    const payload: Record<string, Record<string, unknown>> = {};
    for (const server of servers) payload[server.name] = server.config;
    await copyToClipboard(JSON.stringify({ mcpServers: payload }, null, 2));
    toast('Copied workspace MCP JSON');
  };
  actions.append(add, copyAll);
  body.append(actions);
}

function renderMcpImportPanel(workspace: string, sources: McpImportSource[]): HTMLElement {
  const panel = el('div', 'settings-actions');
  panel.style.flexDirection = 'column';
  panel.style.alignItems = 'stretch';
  panel.append(el('div', 'hint',
    'CLI MCP configuration detected. Importing copies it into this workspace; the CLI files are only read, never changed.'));
  const select = el('select', 'settings-input') as HTMLSelectElement;
  for (const source of sources) {
    const option = el('option', undefined, `${source.label} · ${source.servers.length} server${source.servers.length === 1 ? '' : 's'}`);
    option.value = source.id;
    select.append(option);
  }
  const mode = el('select', 'settings-input') as HTMLSelectElement;
  for (const value of ['skip', 'replace', 'rename']) {
    const option = el('option', undefined, `on conflict: ${value}`);
    option.value = value;
    mode.append(option);
  }
  const button = el('button', 'btn small', 'Import') as HTMLButtonElement;
  button.onclick = async () => {
    const source = sources.find((entry) => entry.id === select.value);
    if (!source) return;
    button.disabled = true;
    const imported = await window.coreai.mcpImport(workspace, { servers: source.servers, mode: mode.value as 'skip' | 'replace' | 'rename' });
    button.disabled = false;
    if (!imported.ok) {
      toast(`MCP import failed: ${imported.error ?? 'unknown error'}`, 'error');
      return;
    }
    const parts = [`imported ${imported.imported?.length ?? 0}`];
    if (imported.skipped?.length) parts.push(`skipped ${imported.skipped.join(', ')}`);
    if (imported.renamed?.length) parts.push(`renamed ${imported.renamed.join(', ')}`);
    toast(`MCP import: ${parts.join(' · ')}`);
    await renderContent();
  };
  const row = el('div', 'settings-actions');
  row.append(select, mode, button);
  panel.append(row);
  const warnings = sources.flatMap((source) => source.warnings);
  if (warnings.length) panel.append(el('div', 'hint', warnings.join('; ')));
  if (sources.some((source) => source.servers.some((server) => JSON.stringify(server.config).includes('${env:')))) {
    panel.append(el('div', 'hint', 'Imported servers use ${env:NAME} placeholders; add the matching secrets after importing.'));
  }
  return panel;
}

async function copyToClipboard(text: string): Promise<void> {
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    toast('Could not copy to the clipboard', 'error');
  }
}

function openMcpEditor(host: HTMLElement, workspace: string, existing: McpServerView | null, expectedHash: string | null): void {
  host.querySelector('.mcp-editor')?.remove();
  const isHttp = typeof existing?.config.url === 'string' && !existing.config.command;
  const form = el('div', 'mcp-editor');
  form.style.borderTop = '1px solid var(--border-strong)';
  form.style.marginTop = '12px';
  form.style.paddingTop = '12px';
  const grid = el('dl', 'settings-grid');
  const field = (label: string, input: HTMLElement): void => {
    grid.append(el('dt', undefined, label));
    const cell = el('dd');
    cell.append(input);
    grid.append(cell);
  };
  const nameInput = el('input', 'settings-input') as HTMLInputElement;
  nameInput.value = existing?.name ?? '';
  nameInput.style.width = '260px';
  field('Name', nameInput);
  const transport = el('select', 'settings-input') as HTMLSelectElement;
  for (const value of ['stdio', 'http']) {
    const option = el('option', undefined, value);
    option.value = value;
    transport.append(option);
  }
  transport.value = isHttp ? 'http' : 'stdio';
  field('Transport', transport);
  const commandInput = el('input', 'settings-input') as HTMLInputElement;
  commandInput.placeholder = 'npx';
  commandInput.value = typeof existing?.config.command === 'string' ? existing.config.command : '';
  commandInput.style.width = '320px';
  field('Command (stdio)', commandInput);
  const argsInput = el('textarea', 'settings-input') as HTMLTextAreaElement;
  argsInput.rows = 3;
  argsInput.style.width = '420px';
  argsInput.style.fontFamily = 'var(--mono)';
  argsInput.value = Array.isArray(existing?.config.args) ? (existing?.config.args as unknown[]).map(String).join('\n') : '';
  field('Arguments (one per line)', argsInput);
  const envInput = el('textarea', 'settings-input') as HTMLTextAreaElement;
  envInput.rows = 3;
  envInput.style.width = '420px';
  envInput.style.fontFamily = 'var(--mono)';
  envInput.placeholder = 'GITHUB_TOKEN=${env:GITHUB_TOKEN}';
  envInput.value = formatPairs(existing?.config.env as Record<string, unknown> | undefined);
  field('Environment', envInput);
  const urlInput = el('input', 'settings-input') as HTMLInputElement;
  urlInput.placeholder = 'https://example.com/mcp';
  urlInput.value = typeof existing?.config.url === 'string' ? existing.config.url : '';
  urlInput.style.width = '420px';
  field('URL (http)', urlInput);
  const headerInput = el('textarea', 'settings-input') as HTMLTextAreaElement;
  headerInput.rows = 3;
  headerInput.style.width = '420px';
  headerInput.style.fontFamily = 'var(--mono)';
  headerInput.placeholder = 'Authorization=Bearer ${env:TOKEN}';
  headerInput.value = formatPairs(existing?.config.headers as Record<string, unknown> | undefined);
  field('Headers (http)', headerInput);
  grid.append(el('dt'), el('dd', 'hint', 'Prefer ${env:NAME} here and put the value under Secrets (encrypted per workspace). Literal values are stored unencrypted in this workspace config.'));
  const secretInput = el('textarea', 'settings-input') as HTMLTextAreaElement;
  secretInput.rows = 3;
  secretInput.style.width = '420px';
  secretInput.style.fontFamily = 'var(--mono)';
  secretInput.placeholder = 'NAME=value   (blank keeps the existing value; -NAME removes it)';
  field('Secrets', secretInput);
  const enabledLabel = el('label', 'settings-actions');
  const enabledInput = el('input') as HTMLInputElement;
  enabledInput.type = 'checkbox';
  enabledInput.checked = existing ? existing.enabled : true;
  enabledLabel.append(enabledInput, document.createTextNode('Enabled'));
  field('State', enabledLabel);
  form.append(grid);
  const syncTransport = (): void => {
    const http = transport.value === 'http';
    urlInput.disabled = !http;
    headerInput.disabled = !http;
    commandInput.disabled = http;
    argsInput.disabled = http;
    envInput.disabled = http;
  };
  transport.onchange = syncTransport;
  syncTransport();
  const actions = el('div', 'settings-actions');
  const save = el('button', 'btn small primary', 'Save') as HTMLButtonElement;
  save.onclick = async () => {
    const name = nameInput.value.trim();
    if (!name) {
      toast('MCP server name is required', 'error');
      return;
    }
    const config: Record<string, unknown> = transport.value === 'http'
      ? { url: urlInput.value.trim(), headers: parseLinePairs(headerInput.value) }
      : { command: commandInput.value.trim(), args: argsInput.value.split('\n').map((line) => line.trim()).filter(Boolean), env: parseLinePairs(envInput.value) };
    if (transport.value === 'http' && !config.url) {
      toast('URL is required for an HTTP MCP server', 'error');
      return;
    }
    if (transport.value === 'stdio' && !config.command) {
      toast('Command is required for a stdio MCP server', 'error');
      return;
    }
    const secrets: Record<string, string | null> = {};
    for (const raw of secretInput.value.split('\n')) {
      const line = raw.trim();
      if (!line || line.startsWith('#')) continue;
      const eq = line.indexOf('=');
      if (line.startsWith('-') && eq < 0) {
        const key = line.slice(1).trim();
        if (key) secrets[key] = null;
        continue;
      }
      if (eq <= 0) continue;
      const key = line.slice(0, eq).trim();
      const value = line.slice(eq + 1).trim();
      if (key.startsWith('-')) {
        const stripped = key.slice(1).trim();
        if (stripped) secrets[stripped] = null;
      } else if (key) {
        secrets[key] = value;
      }
    }
    save.disabled = true;
    save.textContent = 'Saving…';
    const saved = await window.coreai.mcpSave(workspace, {
      server: {
        id: existing?.id,
        name,
        enabled: enabledInput.checked,
        config,
      },
      secrets: Object.keys(secrets).length ? secrets : undefined,
      expectedHash,
    });
    save.disabled = false;
    save.textContent = 'Save';
    if (!saved.ok) {
      toast(`Could not save MCP server: ${saved.error ?? 'unknown error'}`, 'error');
      return;
    }
    toast(saved.pending ? 'MCP server saved; reload is waiting for the current turn to finish' : `MCP server ${name} saved`);
    await renderContent();
  };
  const cancel = el('button', 'btn small', 'Cancel') as HTMLButtonElement;
  cancel.onclick = () => form.remove();
  actions.append(save, cancel);
  form.append(actions);
  host.append(form);
  form.scrollIntoView({ block: 'nearest' });
}

function renderWorkspaceTrustSection(): HTMLElement {
  const trust = state.workspaceTrust;
  const section = collapsibleSettingsSection('Workspace trust', state.workspace
    ? `Hooks, MCP servers and skills from ${workspaceLabel(state.workspace)}`
    : 'Connect a workspace to review its executable configuration.');
  if (!state.workspace) {
    section.body.append(el('div', 'hint', 'No workspace is connected.'));
    return section.root;
  }
  const grid = el('dl', 'settings-grid');
  grid.append(el('dt', undefined, 'State'));
  grid.append(el('dd', undefined, trust ? (trust.state === 'trusted' ? 'trusted' : 'restricted') : 'unknown'));
  grid.append(el('dt', undefined, 'Executable inputs'));
  grid.append(el('dd', undefined, trust?.hasExecutableInputs ? 'present' : 'none'));
  if (trust?.reason) {
    grid.append(el('dt', undefined, 'Reason'));
    grid.append(el('dd', undefined, trust.reason));
  }
  grid.append(el('dt', undefined, 'Fingerprint'));
  grid.append(el('dd', undefined, trust?.fingerprint ? `${trust.fingerprint.slice(0, 24)}…` : '—'));
  section.body.append(grid);
  section.body.append(el('div', 'hint',
    'A restricted workspace still shows history, but hooks, MCP servers and skills are not loaded. Trust is bound to the fingerprint: editing those files requires trust again.'));
  const actions = el('div', 'settings-actions');
  if (trust?.state === 'restricted') {
    const button = el('button', 'btn small primary', 'Trust this workspace…') as HTMLButtonElement;
    button.onclick = () => void trustCurrentWorkspace();
    actions.append(button);
  } else if (trust?.hasExecutableInputs) {
    const button = el('button', 'btn small danger', 'Revoke workspace trust') as HTMLButtonElement;
    button.onclick = async () => {
      if (!window.confirm('Revoke trust? The engine reloads in restricted mode and this workspace\'s hooks, MCP servers and skills stop loading.')) return;
      await applyWorkspaceTrust(false);
    };
    actions.append(button);
  }
  section.body.append(actions);
  return section.root;
}

/**
 * Settings → Plugins. Packages are installed disabled; the card shows exactly which capabilities
 * the package declares, what is granted, and whether the engine/UI parts are active. Scripted UI
 * and hook/MCP components are surfaced as unsupported rather than silently ignored.
 */
async function renderPluginsSection(): Promise<HTMLElement> {
  await loadPlugins();
  const active = state.plugins.filter((plugin) => plugin.status === 'active').length;
  const section = collapsibleSettingsSection('Plugins',
    state.plugins.length
      ? `${active}/${state.plugins.length} active · browse the server registry in the Hub`
      : 'Install a local package here, or install registry packages from the Hub.');
  await renderPluginManagement(section.body);
  const open = el('button', 'btn small', 'Open Plugins page') as HTMLButtonElement;
  open.type = 'button';
  open.onclick = () => {
    state.nav = 'plugins';
    renderSidebar();
    void renderContent();
  };
  const actions = el('div', 'settings-actions');
  actions.append(open);
  section.body.append(actions);
  return section.root;
}

/** Installed packages only — the server registry is discovered and installed from the Hub. */
async function renderPluginsPanel(): Promise<HTMLElement> {
  const { root, body } = panel('Plugins',
    'Installed packages on this machine — browse the server registry from the Hub.');
  await loadPlugins();
  const browse = el('button', 'btn small', 'Browse the Hub') as HTMLButtonElement;
  browse.type = 'button';
  browse.onclick = () => {
    state.nav = 'hub';
    renderSidebar();
    void renderContent();
  };
  await renderPluginManagement(body, browse);
  return root;
}

/** Local package management shared by Settings → Plugins and the top-level Plugins page. */
async function renderPluginManagement(body: HTMLElement, extraAction?: HTMLButtonElement): Promise<void> {
  const actions = el('div', 'settings-actions');
  const installFolder = el('button', 'btn small primary', 'Install folder…') as HTMLButtonElement;
  installFolder.type = 'button';
  installFolder.onclick = async () => {
    installFolder.disabled = true;
    try {
      const result = await window.coreai.pluginsInstallFolder();
      await afterPluginOperation(result, 'Plugin installed — grant its capabilities to activate it');
    } finally {
      installFolder.disabled = false;
    }
  };
  const installZip = el('button', 'btn small', 'Install .zip…') as HTMLButtonElement;
  installZip.type = 'button';
  installZip.onclick = async () => {
    installZip.disabled = true;
    try {
      const result = await window.coreai.pluginsInstallZip();
      await afterPluginOperation(result, 'Plugin installed — grant its capabilities to activate it');
    } finally {
      installZip.disabled = false;
    }
  };
  const refresh = el('button', 'btn small', 'Refresh') as HTMLButtonElement;
  refresh.type = 'button';
  refresh.onclick = async () => {
    await loadPlugins();
    await renderContent();
  };
  actions.append(installFolder, installZip, refresh);
  if (extraAction) actions.append(extraAction);
  body.append(actions);
  body.append(el('div', 'hint',
    'Only skills can be contributed to the local agent in this build. Hook, MCP, command and scripted UI components are reported as unsupported and are never executed.'));

  if (!state.plugins.length) {
    body.append(el('div', 'hint', extraAction
      ? 'No plugins installed — browse the Hub to install one from the server registry.'
      : 'No plugins installed.'));
    return;
  }

  for (const plugin of state.plugins) {
    body.append(pluginCard(plugin));
  }
}

function pluginCard(plugin: PluginView): HTMLElement {
  const card = el('div', `plugin-card status-${plugin.status}`);
  const head = el('div', 'plugin-card-head');
  head.append(el('span', 'plugin-card-name', plugin.name));
  head.append(el('span', 'plugin-card-version', `v${plugin.version}`));
  head.append(el('span', `plugin-card-status status-${plugin.status}`, plugin.status));
  card.append(head);
  card.append(el('div', 'plugin-card-id', `${plugin.id} · ${plugin.scope} · ${plugin.digest.slice(0, 12)}`));
  if (plugin.reason) card.append(el('div', 'hint', plugin.reason));

  const declared = [...plugin.requiredCapabilities, ...plugin.optionalCapabilities];
  if (declared.length) {
    const caps = el('div', 'plugin-capabilities');
    for (const capability of declared) {
      const granted = plugin.granted.includes(capability);
      const chip = el('span', `plugin-capability${granted ? ' granted' : ''}`,
        `${granted ? '✓' : '○'} ${pluginCapabilityLabel(capability)}`);
      chip.title = capability;
      caps.append(chip);
    }
    card.append(caps);
  }

  if (plugin.provides.length || plugin.requires.length) {
    const services = el('div', 'plugin-capabilities');
    for (const service of plugin.provides) {
      const authorized = plugin.authorizedProvides.includes(service.id);
      const chip = el('span', `plugin-capability${authorized ? ' granted' : ''}`, `${authorized ? '✓' : '○'} provide: ${service.id}`);
      chip.title = service.id;
      services.append(chip);
    }
    for (const service of plugin.requires) {
      const authorized = plugin.authorizedRequires.includes(service);
      const chip = el('span', `plugin-capability${authorized ? ' granted' : ''}`, `${authorized ? '✓' : '○'} require: ${service}`);
      chip.title = service;
      services.append(chip);
    }
    card.append(services);
  }

  const contributions = [
    plugin.contributions.dock.length ? `dock: ${plugin.contributions.dock.map((item) => item.title).join(', ')}` : '',
    plugin.contributions.settings.length ? `settings: ${plugin.contributions.settings.map((item) => item.title).join(', ')}` : '',
    plugin.contributions.composer.length ? `composer: ${plugin.contributions.composer.map((item) => item.title).join(', ')}` : '',
  ].filter(Boolean);
  if (contributions.length) card.append(el('div', 'hint', contributions.join(' · ')));
  if (plugin.unsupported.length) {
    card.append(el('div', 'hint plugin-unsupported', `Unsupported in this build: ${[...new Set(plugin.unsupported)].join(', ')}`));
  }

  const buttons = el('div', 'settings-actions');
  if (plugin.enabled) {
    const disable = el('button', 'btn small', 'Disable') as HTMLButtonElement;
    disable.onclick = async () => afterPluginOperation(await window.coreai.pluginsDisable(plugin.id), 'Plugin disabled');
    buttons.append(disable);
  } else {
    const enable = el('button', 'btn small primary', 'Enable') as HTMLButtonElement;
    enable.onclick = async () => afterPluginOperation(await window.coreai.pluginsEnable(plugin.id), 'Plugin enabled');
    buttons.append(enable);
  }
  if (pluginNeedsConsent(plugin)) {
    const grant = el('button', 'btn small', 'Review permissions…') as HTMLButtonElement;
    grant.onclick = async () => {
      const lines = declared.map((capability) =>
        `${plugin.requiredCapabilities.includes(capability) ? '[required]' : '[optional]'} ${capability} — ${pluginCapabilityLabel(capability)}`);
      const detail = plugin.components.some((component) => component.kind === 'skills')
        ? '\n\nThis plugin adds skills to the local agent. Skills can instruct the agent to use tools; the normal tool approval still applies.'
        : '';
      if (!window.confirm(`Grant these capabilities to ${plugin.name}?\n\n${lines.join('\n')}${detail}`)) return;
      await afterPluginOperation(await window.coreai.pluginsGrant(plugin.id, declared), 'Permissions granted');
    };
    buttons.append(grant);
  } else if (plugin.granted.length) {
    const revoke = el('button', 'btn small danger', 'Revoke permissions') as HTMLButtonElement;
    revoke.onclick = async () => {
      if (!window.confirm(`Revoke all permissions from ${plugin.name}? Its skills and panels stop being used.`)) return;
      await afterPluginOperation(await window.coreai.pluginsRevoke(plugin.id), 'Permissions revoked');
    };
    buttons.append(revoke);
  }
  if (plugin.provides.length || plugin.requires.length) {
    const authorize = el('button', 'btn small', 'Authorize services…') as HTMLButtonElement;
    authorize.onclick = async () => {
      const lines = [
        ...plugin.provides.map((service) => `[provide] ${service.id}`),
        ...plugin.requires.map((service) => `[require] ${service}`),
      ];
      if (!window.confirm(`Authorize cross-plugin services for ${plugin.name}?\n\n${lines.join('\n')}\n\nThis only records consent; this build has no cross-plugin call runtime.`)) return;
      await afterPluginOperation(await window.coreai.pluginsAuthorizeServices(plugin.id, {
        provides: plugin.provides.map((service) => service.id),
        requires: plugin.requires,
      }), 'Service authorization updated');
    };
    buttons.append(authorize);
  }
  const remove = el('button', 'btn small danger', 'Remove') as HTMLButtonElement;
  remove.onclick = async () => {
    if (!window.confirm(`Remove ${plugin.name}? Its settings stay on disk until you reinstall it.`)) return;
    await afterPluginOperation(await window.coreai.pluginsRemove(plugin.id), 'Plugin removed');
  };
  buttons.append(remove);
  card.append(buttons);

  for (const group of settingsSections([plugin])) {
    const box = el('div', 'plugin-settings');
    box.append(el('div', 'plugin-settings-title', group.title));
    for (const field of group.fields) {
      const row = el('label', 'plugin-setting-row');
      row.append(el('span', 'plugin-setting-label', field.label));
      const current = plugin.settings[field.key] ?? field.default;
      if (field.type === 'boolean') {
        const input = el('input') as HTMLInputElement;
        input.type = 'checkbox';
        input.checked = current === true;
        input.onchange = async () => {
          await afterPluginOperation(await window.coreai.pluginsSetSetting(plugin.id, field.key, input.checked), 'Setting saved', false);
        };
        row.append(input);
      } else {
        const input = el('input', 'settings-input') as HTMLInputElement;
        input.type = field.type === 'number' ? 'number' : 'text';
        input.value = current === undefined ? '' : String(current);
        if (field.placeholder) input.placeholder = field.placeholder;
        input.onchange = async () => {
          const value = field.type === 'number' ? Number(input.value) : input.value;
          await afterPluginOperation(await window.coreai.pluginsSetSetting(plugin.id, field.key, value), 'Setting saved', false);
        };
        row.append(input);
      }
      box.append(row);
    }
    card.append(box);
  }
  return card;
}

async function afterPluginOperation(result: PluginOperationResult | null, message: string, refreshContent = true): Promise<void> {
  if (result === null) return;
  if (!result.ok) {
    if (result.code !== 'cancelled') toast(result.message || result.code, 'error');
    return;
  }
  await loadPlugins();
  toast(message);
  if (refreshContent && (state.nav === 'settings' || state.nav === 'plugins')) await renderContent();
}

async function loadPlugins(): Promise<void> {
  try {
    state.plugins = normalizePlugins(await window.coreai.pluginsList());
  } catch {
    state.plugins = [];
  }
  if (rightDockEl) renderDock();
  else renderPluginDock();
  if (document.getElementById('nav')) renderSidebar();
}

function insertComposerText(text: string): void {
  if (!composerInput || !text) return;
  const current = composerInput.value;
  const separator = current && !/\s$/.test(current) ? ' ' : '';
  composerInput.value = `${current}${separator}${text}`;
  surface.draft = composerInput.value;
  composerAutoGrow?.();
  composerInput.focus();
}

/**
 * Settings → Media generation: which gateway the engine uses, and the default image/video model.
 * The values live in ~/.core-ai/agent.properties (shared with the CLI); the engine reloads to apply them.
 */
const PROVIDER_SLUG_PATTERN = /^[a-z0-9][a-z0-9_-]*$/;
const PROVIDER_RESERVED_IDS = new Set(['server', 'litellm', 'llm', 'llmprovider', 'core-ai']);

interface ProviderPresetSpec {
  key: 'deepseek' | 'minimax' | 'openrouter' | 'openai' | 'custom';
  title: string;
  label: string;
  baseUrl: string;
  models: string[];
  defaultModel: string | null;
  reasoningLevels: string[];
  reasoningEffortMap: Record<string, string>;
}

const PROVIDER_PRESETS: Record<ProviderPresetSpec['key'], ProviderPresetSpec> = {
  deepseek: {
    key: 'deepseek',
    title: 'DeepSeek',
    label: 'DeepSeek',
    baseUrl: 'https://api.deepseek.com/v1',
    models: ['deepseek-chat', 'deepseek-reasoner'],
    defaultModel: 'deepseek-chat',
    reasoningLevels: ['low', 'high', 'max'],
    reasoningEffortMap: { low: 'low', high: 'high', max: 'xhigh' },
  },
  minimax: {
    key: 'minimax',
    title: 'MiniMax',
    label: 'MiniMax',
    baseUrl: 'https://api.minimax.cn/v1',
    models: [],
    defaultModel: null,
    reasoningLevels: [],
    reasoningEffortMap: {},
  },
  openrouter: {
    key: 'openrouter',
    title: 'OpenRouter',
    label: 'OpenRouter',
    baseUrl: 'https://openrouter.ai/api/v1',
    models: [],
    defaultModel: 'minimax/minimax-m2.7',
    reasoningLevels: [],
    reasoningEffortMap: {},
  },
  openai: {
    key: 'openai',
    title: 'OpenAI',
    label: 'OpenAI-compatible',
    baseUrl: 'https://api.openai.com/v1',
    models: [],
    defaultModel: 'gpt-4o',
    reasoningLevels: [],
    reasoningEffortMap: {},
  },
  custom: {
    key: 'custom',
    title: 'Custom OpenAI-compatible',
    label: 'Custom OpenAI-compatible',
    baseUrl: '',
    models: [],
    defaultModel: null,
    reasoningLevels: [],
    reasoningEffortMap: {},
  },
};

function slugifyProviderId(raw: string, taken: Set<string>): string {
  let base = raw
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/^[^a-z0-9]+/, '')
    .replace(/[-_]+$/, '');
  if (!base || PROVIDER_RESERVED_IDS.has(base)) base = 'provider';
  if (base.length > 64) base = base.slice(0, 64).replace(/[-_]+$/, '') || 'provider';
  if (!taken.has(base) && !PROVIDER_RESERVED_IDS.has(base)) return base;
  for (let n = 2; n < 1000; n++) {
    const candidate = `${base.slice(0, 60)}-${n}`;
    if (!taken.has(candidate) && !PROVIDER_RESERVED_IDS.has(candidate)) return candidate;
  }
  return `provider-${Date.now()}`;
}

function validateProviderSlugInput(value: string, existingIds: Set<string>, allowEmpty: boolean): string | null {
  const trimmed = value.trim();
  if (!trimmed) return allowEmpty ? null : 'ID is required.';
  if (PROVIDER_RESERVED_IDS.has(trimmed.toLowerCase())) return `"${trimmed}" is a reserved connection ID.`;
  if (trimmed.length > 64 || !PROVIDER_SLUG_PATTERN.test(trimmed)) {
    return 'Use lowercase letters, digits, "-" or "_", starting with a letter or digit (max 64 chars).';
  }
  if (existingIds.has(trimmed.toLowerCase())) return `ID "${trimmed}" is already used by another provider.`;
  return null;
}

/** Why new chats do not start with what was chosen; null when they do. */
function defaultFallbackNote(providers: ProviderListResult): string | null {
  if (providers.defaultConnection !== 'server' || providers.signedIn) return null;
  const used = providers.effectiveDefaultConnection;
  return used?.connectionId ? `You are signed out of core-ai server, so ${used.label ?? used.connectionId} is used in its place.` : null;
}

function suggestedRenameTarget(profile: ProviderProfileView, taken: Set<string>): { id: string; preset: string | null } {
  const host = (profile.endpointHost || hostOf(profile.baseUrl) || '').toLowerCase();
  if (host.includes('minimax')) return { id: slugifyProviderId('minimax', taken), preset: 'minimax' };
  if (host.includes('deepseek')) return { id: slugifyProviderId('deepseek', taken), preset: 'deepseek' };
  if (host.includes('openrouter')) return { id: slugifyProviderId('openrouter', taken), preset: 'openrouter' };
  if (host.includes('openai')) return { id: slugifyProviderId('openai', taken), preset: 'openai' };
  return { id: slugifyProviderId(profile.label || host || 'provider', taken), preset: 'custom' };
}

function serverConnectionCard(providers: ProviderListResult): HTMLElement {
  const card = el('div', 'provider-card server');
  const row = el('div', 'provider-row');
  const identity = el('div', 'provider-identity');
  identity.append(el('div', 'provider-name', 'core-ai server'));
  row.append(identity);
  if (providers.signedIn) {
    const connection = state.connections.find((item) => item.kind === 'server');
    const count = connection?.models.length ?? 0;
    const problem = connection?.status === 'degraded' ? connection.error ?? 'its models cannot be listed now' : null;
    identity.append(el('div', 'provider-meta', [
      providers.activeServerHost || hostOf(state.auth?.serverUrl), state.auth?.name, count > 1 ? `${count} models` : null, problem,
    ].filter(Boolean).join(' · ')));
  } else {
    identity.append(el('div', 'provider-meta', 'Use the models your team shares on a server.'));
    const actions = el('div', 'provider-actions');
    const signIn = el('button', 'btn small', 'Sign in') as HTMLButtonElement;
    signIn.type = 'button';
    signIn.onclick = () => openLoginDialog();
    actions.append(signIn);
    row.append(actions);
  }
  card.append(row);
  return card;
}

/**
 * Settings → Models & Gateway: the connections, then what new chats start with. The data lives in ~/.core-ai/llm-providers.json and is managed by the
 * main process, so this section works without an engine, a workspace or a server login.
 */
async function renderProvidersSection(): Promise<HTMLElement> {
  const section = el('div');
  section.append(el('h2', undefined, 'Connections'));
  const providers = await window.coreai.providers.list().catch(() => null);
  if (!providers) {
    section.append(el('div', 'notice error', 'Provider settings are unavailable.'));
    return section;
  }
  state.providers = providers;
  section.append(el('div', 'hint', 'The accounts and API keys your chats can use. API keys stay on this computer, in ~/.core-ai/llm-providers.json.'));
  if (providers.error) {
    section.append(el('div', 'notice error', providers.error));
    const reset = el('button', 'btn small', 'Reset store');
    reset.onclick = async () => {
      if (!window.confirm('Move the unreadable provider store aside and start empty?')) return;
      const result = await window.coreai.providers.reset();
      toast(result.ok ? `Provider store reset${reloadToastSuffix(result.reloadState)}` : `Reset failed: ${result.error ?? 'unknown error'}`, result.ok ? '' : 'error');
      if (result.ok) void renderContent();
    };
    section.append(reset);
    return section;
  }

  const list = el('div', 'provider-list');
  list.append(serverConnectionCard(providers));
  list.append(chatGptPlanCard({ bridge: window.coreai, openExternal: (url) => void window.coreai.openExternal(url), toast }));
  list.append(antigravityCard({ bridge: window.coreai, openExternal: (url) => void window.coreai.openExternal(url), toast }));
  for (const profile of providers.profiles) {
    if (profile.protocol === CHATGPT_PLAN_PROTOCOL || profile.protocol === ANTIGRAVITY_PROTOCOL) continue;
    const card = el('div', 'provider-card');
    card.dataset.providerId = profile.id;
    const row = el('div', 'provider-row');
    const identity = el('div', 'provider-identity');
    const titleLine = el('div', 'provider-title-line');
    titleLine.append(el('span', 'provider-name', profile.label));
    titleLine.append(el('span', 'provider-id-chip', profile.id));
    identity.append(titleLine);
    const metaParts = [
      profile.baseUrl,
      `${profile.models.length} model${profile.models.length === 1 ? '' : 's'}`,
      ...(profile.defaultModel ? [`default ${profile.defaultModel}`] : []),
      profile.hasApiKey ? `key ${profile.apiKeyHint ?? '••••'}` : 'no key',
      ...(profile.reasoningEffort ? [`thinking ${profile.reasoningEffort}`] : []),
    ];
    identity.append(el('div', 'provider-meta', metaParts.join(' · ')));
    row.append(identity);
    const actions = el('div', 'provider-actions');
    const edit = el('button', 'btn small', 'Edit');
    edit.onclick = () => openProviderDialog(providers, profile);
    const test = el('button', 'btn small', 'Test');
    test.onclick = async () => {
      test.disabled = true;
      const result = await window.coreai.providers.test({ id: profile.id });
      test.disabled = false;
      toast(result.ok
        ? `${profile.label}: connected${result.models.length ? ` · ${result.models.length} models` : ''} (${result.latencyMs}ms)`
        : `${profile.label}: ${result.error ?? `HTTP ${result.status}`}`, result.ok ? '' : 'error');
    };
    actions.append(edit, test);
    row.append(actions);
    card.append(row);

    if (profile.presetMismatch) {
      const warnBar = el('div', 'provider-mismatch-bar');
      warnBar.append(el('span', 'provider-mismatch-text',
        `Uses "${profile.id}" identity while pointing to ${profile.endpointHost || hostOf(profile.baseUrl)} — may carry mismatched reasoning settings.`));
      const organize = el('button', 'btn small', 'Organize ID & reasoning') as HTMLButtonElement;
      organize.type = 'button';
      organize.onclick = () => openRenameProviderDialog(providers, profile);
      warnBar.append(organize);
      card.append(warnBar);
    }
    list.append(card);
  }
  section.append(list);
  const add = el('button', 'btn small primary', 'Add provider');
  add.onclick = () => openProviderDialog(providers);
  section.append(add);

  const newChat = newChatConnection();
  if (!newChat.connectionId) return section;
  section.append(el('h2', undefined, 'Default model'));
  section.append(modelDefaultsSection({
    connections: state.connections,
    agentIds: agentConnections(),
    newChat,
    background: providers.effectiveDefaultConnection ?? newChat,
    setNewChat: async (connectionId, model) => {
      await chooseNewChatModel(connectionId, model);
      void renderContent();
    },
    setBackground: async (connectionId, model) => {
      const result = await window.coreai.providers.setDefault(connectionId, model);
      toast(result.ok ? `Everything else uses ${result.effectiveDefaultConnection?.defaultModel ?? 'it'}` : `Could not change it: ${result.error ?? 'unknown error'}`, result.ok ? '' : 'error');
      void renderContent();
    },
  }));
  const note = defaultFallbackNote(providers);
  if (note) section.append(el('div', 'hint', note));
  if ((providers.pendingReloadWorkspaces?.length ?? 0) > 0) {
    section.append(el('div', 'notice', 'Some changes take effect when the running chats are done.'));
  }
  return section;
}

function openRenameProviderDialog(providers: ProviderListResult, profile: ProviderProfileView): void {
  const overlay = el('div', 'overlay');
  const dialog = el('div', 'login-dialog');
  dialog.append(el('div', 'login-title', `Organize "${profile.label}"`));
  dialog.append(el('div', 'login-hint',
    `Rename connection ID "${profile.id}" to match ${profile.endpointHost || profile.baseUrl} and clean up mismatched reasoning settings.`));

  const otherIds = new Set(providers.profiles
    .filter((item) => item.id.toLowerCase() !== profile.id.toLowerCase())
    .map((item) => item.id.toLowerCase()));
  const suggestion = suggestedRenameTarget(profile, otherIds);

  dialog.append(el('div', 'login-label', 'New connection ID'));
  const newIdInput = el('input', 'login-input') as HTMLInputElement;
  newIdInput.value = suggestion.id;
  newIdInput.placeholder = 'e.g. minimax';
  dialog.append(newIdInput);

  const idHint = el('div', 'login-status');
  dialog.append(idHint);

  const clearMapLabel = el('label', 'schedule-filter');
  const clearMapCheck = el('input') as HTMLInputElement;
  clearMapCheck.type = 'checkbox';
  clearMapCheck.checked = true;
  clearMapLabel.append(clearMapCheck, document.createTextNode(' Clear mismatched reasoningEffortMap (recommended)'));
  dialog.append(clearMapLabel);

  const aliasLabel = el('label', 'schedule-filter');
  const aliasCheck = el('input') as HTMLInputElement;
  aliasCheck.type = 'checkbox';
  aliasCheck.checked = !otherIds.has(profile.id.toLowerCase());
  aliasLabel.append(aliasCheck, document.createTextNode(` Keep "${profile.id}" as legacy alias for existing sessions`));
  dialog.append(aliasLabel);

  const actions = el('div', 'login-actions');
  const confirmBtn = el('button', 'btn primary', 'Organize') as HTMLButtonElement;
  const updateValidation = (): boolean => {
    const err = validateProviderSlugInput(newIdInput.value, otherIds, false);
    idHint.textContent = err ?? '';
    idHint.className = err ? 'login-status error' : 'login-status';
    confirmBtn.disabled = Boolean(err);
    return !err;
  };
  newIdInput.oninput = () => updateValidation();
  updateValidation();

  confirmBtn.onclick = async () => {
    if (!updateValidation()) return;
    const result = await window.coreai.providers.rename({
      id: profile.id,
      newId: newIdInput.value.trim(),
      clearReasoningEffortMap: clearMapCheck.checked,
      addLegacyAlias: aliasCheck.checked,
      newPreset: suggestion.preset,
    });
    if (!result.ok) {
      idHint.textContent = result.error ?? 'Rename failed';
      idHint.className = 'login-status error';
      return;
    }
    overlay.remove();
    toast(`Organized connection ID → ${newIdInput.value.trim()}${reloadToastSuffix(result.reloadState)}`);
    void renderContent();
  };
  const cancelBtn = el('button', 'btn', 'Cancel');
  cancelBtn.onclick = () => overlay.remove();
  actions.append(confirmBtn, cancelBtn);
  dialog.append(actions);
  overlay.append(dialog);
  document.body.append(overlay);
}

function openProviderDialog(providers: ProviderListResult, existing?: ProviderProfileView): void {
  const overlay = el('div', 'overlay');
  const dialog = el('div', 'login-dialog provider-dialog');
  dialog.append(el('div', 'login-title', existing ? `Edit ${existing.label}` : 'Add provider'));
  dialog.append(el('div', 'login-hint', 'The key is stored locally in ~/.core-ai/llm-providers.json and never returned to the interface.'));

  const otherIds = new Set(providers.profiles
    .filter((item) => !existing || item.id.toLowerCase() !== existing.id.toLowerCase())
    .map((item) => item.id.toLowerCase()));

  const initialPresetKey: ProviderPresetSpec['key'] = existing
    ? ((existing.preset && existing.preset in PROVIDER_PRESETS ? existing.preset : 'custom') as ProviderPresetSpec['key'])
    : 'deepseek';
  let activeEffortMap: Record<string, string> = existing
    ? { ...(existing.reasoningEffortMap ?? {}) }
    : { ...PROVIDER_PRESETS[initialPresetKey].reasoningEffortMap };
  let initialHost = hostOf(existing?.baseUrl ?? PROVIDER_PRESETS[initialPresetKey].baseUrl).toLowerCase();
  let idTouched = Boolean(existing);

  dialog.append(el('div', 'login-label', 'Template'));
  const templateSelect = el('select', 'login-input') as HTMLSelectElement;
  templateSelect.dataset.providerField = 'preset';
  for (const key of Object.keys(PROVIDER_PRESETS) as Array<ProviderPresetSpec['key']>) {
    const option = el('option', undefined, PROVIDER_PRESETS[key].title);
    option.value = key;
    templateSelect.append(option);
  }
  templateSelect.value = initialPresetKey;
  templateSelect.disabled = Boolean(existing);
  dialog.append(templateSelect);

  dialog.append(el('div', 'login-label', 'Protocol'));
  const protocolInput = el('input', 'login-input') as HTMLInputElement;
  protocolInput.value = 'OpenAI-compatible (openai-compatible)';
  protocolInput.readOnly = true;
  protocolInput.disabled = true;
  dialog.append(protocolInput);

  dialog.append(el('div', 'login-label', 'Label'));
  const labelInput = el('input', 'login-input') as HTMLInputElement;
  labelInput.dataset.providerField = 'label';
  labelInput.placeholder = 'Display name (e.g. MiniMax)';
  labelInput.value = existing?.label ?? PROVIDER_PRESETS[initialPresetKey].label;
  dialog.append(labelInput);

  dialog.append(el('div', 'login-label', 'Connection ID'));
  const idInput = el('input', 'login-input') as HTMLInputElement;
  idInput.dataset.providerField = 'id';
  idInput.placeholder = 'Unique slug (leave blank to auto-generate from label)';
  idInput.value = existing?.id ?? slugifyProviderId(PROVIDER_PRESETS[initialPresetKey].key, otherIds);
  dialog.append(idInput);
  const idValidationEl = el('div', 'login-status');
  dialog.append(idValidationEl);

  dialog.append(el('div', 'login-label', 'Base URL'));
  const baseInput = el('input', 'login-input') as HTMLInputElement;
  baseInput.dataset.providerField = 'base';
  baseInput.placeholder = 'https://api.example.com/v1';
  baseInput.value = existing?.baseUrl ?? PROVIDER_PRESETS[initialPresetKey].baseUrl;
  dialog.append(baseInput);

  const hostMismatchBox = el('div', 'provider-host-warning');
  hostMismatchBox.hidden = true;
  const clearEffortMapLabel = el('label', 'schedule-filter');
  const clearEffortMapCheck = el('input') as HTMLInputElement;
  clearEffortMapCheck.type = 'checkbox';
  clearEffortMapLabel.append(clearEffortMapCheck, document.createTextNode(' Base URL host changed — clear existing reasoningEffortMap (recommended)'));
  hostMismatchBox.append(clearEffortMapLabel);
  dialog.append(hostMismatchBox);

  dialog.append(el('div', 'login-label', 'API Key'));
  const keyInput = el('input', 'login-input') as HTMLInputElement;
  keyInput.dataset.providerField = 'key';
  keyInput.type = 'password';
  keyInput.placeholder = existing?.hasApiKey ? `${existing.apiKeyHint ?? '••••'} (saved — leave blank to keep)` : 'API key (blank for none)';
  dialog.append(keyInput);

  let clearKeyCheck: HTMLInputElement | null = null;
  if (existing?.hasApiKey) {
    const clearKeyLabel = el('label', 'schedule-filter');
    clearKeyCheck = el('input') as HTMLInputElement;
    clearKeyCheck.type = 'checkbox';
    clearKeyLabel.append(clearKeyCheck, document.createTextNode(' Clear saved API key'));
    dialog.append(clearKeyLabel);
  }

  dialog.append(el('div', 'login-label', 'Models (one per line)'));
  const modelsInput = el('textarea', 'login-input') as HTMLTextAreaElement;
  modelsInput.dataset.providerField = 'models';
  modelsInput.rows = 3;
  modelsInput.placeholder = 'Models, one per line';
  modelsInput.value = (existing?.models ?? PROVIDER_PRESETS[initialPresetKey].models).join('\n');
  dialog.append(modelsInput);

  dialog.append(el('div', 'login-label', 'Default model'));
  const defaultInput = el('input', 'login-input') as HTMLInputElement;
  defaultInput.dataset.providerField = 'default';
  defaultInput.placeholder = 'Default model (optional)';
  defaultInput.value = existing?.defaultModel ?? PROVIDER_PRESETS[initialPresetKey].defaultModel ?? '';
  dialog.append(defaultInput);

  dialog.append(el('div', 'login-label', 'Reasoning levels (comma-separated, optional)'));
  const levelsInput = el('input', 'login-input') as HTMLInputElement;
  levelsInput.dataset.providerField = 'reasoningLevels';
  levelsInput.placeholder = 'e.g. low, high, max (leave blank for standard levels)';
  levelsInput.value = (existing?.reasoningLevels ?? PROVIDER_PRESETS[initialPresetKey].reasoningLevels).join(', ');
  dialog.append(levelsInput);

  dialog.append(el('div', 'login-label', 'Default thinking level (one picked below the message box wins)'));
  const effortSelect = el('select', 'login-input') as HTMLSelectElement;
  effortSelect.dataset.providerField = 'reasoningEffort';
  const parseLevels = (): string[] => levelsInput.value
    .split(',')
    .map((item) => item.trim().toLowerCase())
    .filter((item, idx, arr) => item.length > 0 && arr.indexOf(item) === idx);
  const rebuildEffortOptions = (preferred: string): void => {
    const parsed = parseLevels();
    const choices = parsed.length > 0 ? parsed : ['none', 'low', 'high', 'max'];
    effortSelect.replaceChildren();
    const offOpt = el('option', undefined, 'default (the model decides)');
    offOpt.value = 'off';
    effortSelect.append(offOpt);
    for (const lvl of choices) {
      const opt = el('option', undefined, lvl);
      opt.value = lvl;
      effortSelect.append(opt);
    }
    effortSelect.value = choices.includes(preferred) ? preferred : 'off';
  };
  rebuildEffortOptions(existing?.reasoningEffort ?? 'off');
  levelsInput.oninput = () => rebuildEffortOptions(effortSelect.value);
  dialog.append(effortSelect);

  const status = el('div', 'login-status');
  dialog.append(status);
  const setStatus = (text: string, isError = false): void => {
    status.textContent = text;
    status.className = isError ? 'login-status error' : 'login-status';
  };

  const actions = el('div', 'login-actions');
  const save = el('button', 'btn primary', 'Save') as HTMLButtonElement;

  const refreshIdValidation = (): boolean => {
    const err = validateProviderSlugInput(idInput.value, otherIds, !existing);
    idValidationEl.textContent = err ?? '';
    idValidationEl.className = err ? 'login-status error' : 'login-status';
    save.disabled = Boolean(err);
    return !err;
  };

  const refreshHostMismatchWarning = (): void => {
    const hasMap = Object.keys(activeEffortMap).length > 0;
    const currentHost = hostOf(baseInput.value.trim()).toLowerCase();
    const changed = Boolean(hasMap && initialHost && currentHost && currentHost !== initialHost);
    hostMismatchBox.hidden = !changed;
    if (changed) clearEffortMapCheck.checked = true;
    else clearEffortMapCheck.checked = false;
  };

  idInput.oninput = () => {
    idTouched = true;
    refreshIdValidation();
  };
  labelInput.oninput = () => {
    if (!existing && !idTouched) {
      idInput.value = slugifyProviderId(labelInput.value || templateSelect.value, otherIds);
      refreshIdValidation();
    }
  };
  baseInput.oninput = () => refreshHostMismatchWarning();

  templateSelect.onchange = () => {
    if (existing) return;
    const spec = PROVIDER_PRESETS[templateSelect.value as ProviderPresetSpec['key']];
    if (!spec) return;
    labelInput.value = spec.label;
    idTouched = false;
    idInput.value = spec.key === 'custom'
      ? ''
      : slugifyProviderId(spec.key, otherIds);
    baseInput.value = spec.baseUrl;
    modelsInput.value = spec.models.join('\n');
    defaultInput.value = spec.defaultModel ?? '';
    levelsInput.value = spec.reasoningLevels.join(', ');
    activeEffortMap = { ...spec.reasoningEffortMap };
    initialHost = hostOf(spec.baseUrl).toLowerCase();
    rebuildEffortOptions('off');
    refreshIdValidation();
    refreshHostMismatchWarning();
  };
  refreshIdValidation();
  refreshHostMismatchWarning();

  save.onclick = async () => {
    if (!refreshIdValidation()) return;
    const models = modelsInput.value.split(/[\n,]/).map((model) => model.trim()).filter(Boolean);
    const reasoningLevels = parseLevels();
    const reasoningEffortMap = clearEffortMapCheck.checked ? {} : activeEffortMap;
    const reasoningEffort = effortSelect.value === 'off' ? null : effortSelect.value;
    const enteredId = idInput.value.trim();
    const result = await window.coreai.providers.save({
      profile: {
        ...(enteredId ? { id: enteredId } : {}),
        ...(existing ? { originalId: existing.id } : {}),
        protocol: 'openai-compatible',
        preset: templateSelect.value,
        label: labelInput.value.trim() || PROVIDER_PRESETS[templateSelect.value as ProviderPresetSpec['key']]?.label || enteredId || 'Provider',
        baseUrl: baseInput.value.trim(),
        models,
        defaultModel: defaultInput.value.trim() || null,
        reasoningLevels,
        reasoningEffortMap,
        reasoningEffort,
      },
      apiKey: keyInput.value.trim() || undefined,
      clearApiKey: clearKeyCheck?.checked === true,
      makeDefault: !providers.effectiveDefaultConnection?.connectionId,
    });
    if (!result.ok) {
      setStatus(result.error ?? 'Save failed', true);
      return;
    }
    overlay.remove();
    toast(`Provider saved${reloadToastSuffix(result.reloadState)}`);
    void renderContent();
  };
  const test = el('button', 'btn', 'Test connection');
  test.onclick = async () => {
    setStatus('Testing…');
    const result = await window.coreai.providers.test({
      id: existing?.id,
      baseUrl: baseInput.value.trim(),
      apiKey: keyInput.value.trim() || undefined,
    });
    if (result.ok) setStatus(`Connected (${result.latencyMs}ms)${result.models.length ? ` · ${result.models.length} models` : ''}`);
    else setStatus(result.error ?? `HTTP ${result.status}`, true);
  };
  const fetchModels = el('button', 'btn', 'Fetch models');
  fetchModels.onclick = async () => {
    setStatus('Fetching models…');
    const result = await window.coreai.providers.discover({
      id: existing?.id,
      baseUrl: baseInput.value.trim(),
      apiKey: keyInput.value.trim() || undefined,
    });
    if (!result.ok) {
      setStatus(result.error ?? `HTTP ${result.status}`, true);
      return;
    }
    if (result.models.length === 0) {
      setStatus('Endpoint did not list models; enter them manually');
      return;
    }
    modelsInput.value = result.models.join('\n');
    if (!defaultInput.value.trim()) defaultInput.value = result.models[0];
    setStatus(`${result.models.length} models`);
  };
  const cancel = el('button', 'btn', 'Cancel');
  cancel.onclick = () => overlay.remove();
  actions.append(save, test, fetchModels, cancel);
  if (existing) {
    const remove = el('button', 'btn danger', 'Delete');
    remove.onclick = async () => {
      if (!window.confirm(`Delete the ${existing.label} provider?`)) return;
      const result = await window.coreai.providers.delete(existing.id);
      if (!result.ok) {
        setStatus(result.error ?? 'Delete failed', true);
        return;
      }
      overlay.remove();
      toast(`Provider deleted${reloadToastSuffix(result.reloadState)}`);
      void renderContent();
    };
    actions.append(remove);
  }
  dialog.append(actions);
  overlay.append(dialog);
  document.body.append(overlay);
}

async function renderMediaGenerationSection(): Promise<HTMLElement> {
  const section = el('div');
  section.append(el('h2', undefined, 'Media generation'));
  const media = await call('media/get', {});
  if (!media) {
    section.append(el('div', 'notice error', 'Media settings are unavailable for this workspace.'));
    return section;
  }
  section.append(el('div', 'hint', 'Agents generate images and videos through the core-ai server gateway. '
    + 'The choices are shared with the CLI in ~/.core-ai/agent.properties; the engine reloads to apply them.'));
  if (!media.signedIn && media.imageSource === 'none' && media.videoSource === 'none') {
    section.append(el('div', 'notice', 'Sign in from Hub to generate images and videos with the server gateway.'));
    const hub = el('button', 'btn small primary', 'Open Hub');
    hub.onclick = () => { state.nav = 'hub'; renderSidebar(); void renderContent(); };
    section.append(hub);
  }

  const grid = el('dl', 'settings-grid');
  const row = (label: string, value: string): void => {
    grid.append(el('dt', undefined, label));
    grid.append(el('dd', undefined, value));
  };
  const sourceLabel = (source: string, base: string | null): string => {
    if (source === 'server') return `Server (${media.gateway ?? base ?? 'core-ai gateway'})`;
    if (source === 'custom') return base === 'vertex' ? 'Vertex (media.video.protocol)' : `Custom endpoint (${base ?? 'media.*'})`;
    return 'Not configured';
  };
  row('Image source', sourceLabel(String(media.imageSource ?? 'none'), media.imageBase ?? null));
  row('Video source', sourceLabel(String(media.videoSource ?? 'none'), media.videoBase ?? null));
  row('Enabled models', `${media.imageModels?.length ?? 0} image · ${media.videoModels?.length ?? 0} video`);

  if (state.workspace) {
    grid.append(el('dt', undefined, 'Default image model'));
    grid.append(modelSettingCell(
      String(media.imageSource ?? 'none'), media.imageModels ?? [], media.imageModel ?? null,
      'imageModel', 'Image model', media.imageModelFromWorkspace === true));
    grid.append(el('dt', undefined, 'Default video model'));
    grid.append(modelSettingCell(
      String(media.videoSource ?? 'none'), media.videoModels ?? [], media.videoModel ?? null,
      'videoModel', 'Video model', media.videoModelFromWorkspace === true));
  }
  section.append(grid);

  if (media.catalogUnavailable) {
    section.append(el('div', 'notice', 'This server does not expose a media model catalog; set a model manually or upgrade the server.'));
  } else if (media.error) {
    section.append(el('div', 'notice', `Media model catalog: ${media.error}`));
  }
  return section;
}

/** A model selector for one modality: server catalog, custom endpoint text, or a disabled "not configured". */
function modelSettingCell(
  source: string,
  models: Array<{ modelId?: string; displayName?: string; providerName?: string }>,
  current: string | null,
  key: 'imageModel' | 'videoModel',
  label: string,
  workspaceOverride: boolean,
): HTMLElement {
  const cell = el('dd');
  if (source === 'none') {
    cell.append(el('span', 'hint', 'No endpoint configured'));
    return cell;
  }
  if (source === 'custom') {
    const input = el('input', 'settings-input');
    input.value = current ?? '';
    input.placeholder = 'model name for this endpoint';
    input.onchange = () => void applyMediaModel(key, input.value.trim() || null, label);
    cell.append(input);
  } else if (models.length === 0) {
    // an older server without the catalog, or one with no media models enabled: a typed model is the
    // only option, and the tool only appears when one is configured
    const input = el('input', 'settings-input');
    input.value = current ?? '';
    input.placeholder = 'model name';
    input.onchange = () => void applyMediaModel(key, input.value.trim() || null, label);
    cell.append(input);
    cell.append(el('div', 'hint', 'No media models are listed by this server; enter a model id manually or ask an administrator to enable one.'));
  } else {
    const select = el('select');
    // Auto means "no configured model": the gateway uses the first model of the catalog list
    const firstModel = models[0]?.modelId;
    const auto = el('option', undefined, firstModel ? `Auto (first enabled: ${firstModel})` : 'Auto');
    auto.value = '';
    select.append(auto);
    for (const model of models) {
      const id = String(model.modelId ?? '');
      if (!id) continue;
      const name = model.displayName ? `${model.displayName} (${id})` : id;
      const option = el('option', undefined, name);
      option.value = id;
      select.append(option);
    }
    if (current && !models.some((model) => model.modelId === current)) {
      const saved = el('option', undefined, `${current} (not enabled on this server)`);
      saved.value = current;
      select.append(saved);
    }
    select.value = current ?? '';
    select.onchange = () => void applyMediaModel(key, select.value || null, label);
    cell.append(select);
  }
  cell.append(el('div', 'hint', workspaceOverride
    ? 'Overridden by workspace .core-ai/agent.properties'
    : 'Stored in ~/.core-ai/agent.properties (shared with the CLI).'));
  return cell;
}

async function applyMediaModel(
  key: 'imageModel' | 'videoModel',
  value: string | null,
  label: string,
): Promise<void> {
  const applied = await call('media/set', { [key]: value });
  if (!applied) return;
  if (state.status === 'running') {
    state.pendingEngineRestart = true;
    toast(`${label}: ${value ?? 'auto'} — applies when this turn ends (engine reload)`);
    return;
  }
  toast(`${label}: ${value ?? 'auto'} — reloading engine…`);
  await restartWorkspaceEngine();
}

/** Settings → Built-in skills: the four packages shipped with the app, with restore/update actions. */
async function renderBuiltinSkillsSection(): Promise<HTMLElement> {
  const section = el('div');
  section.append(el('h2', undefined, 'Built-in skills'));
  section.append(el('div', 'hint', 'Bundled with the desktop app and installed under ~/.core-ai/skills. These copies work without a server login and are never fetched from the network at startup.'));
  const envelope = await window.coreai.builtinSkills();
  if (envelope.error) section.append(el('div', 'notice error', envelope.error));
  const rerender = async (): Promise<void> => {
    const fresh = await renderBuiltinSkillsSection();
    section.replaceWith(fresh);
  };
  const table = el('table');
  const head = el('tr');
  for (const label of ['Skill', 'State', 'Version', 'Path', '']) head.append(el('th', undefined, label));
  table.append(head);
  for (const skill of envelope.skills) {
    const row = el('tr');
    row.append(el('td', undefined, skill.title));
    row.append(el('td', undefined, builtinStatusLabel(skill)));
    row.append(el('td', undefined, skill.version || '-'));
    row.append(el('td', 'mono', skill.targetDir));
    const actions = el('td');
    if (!skill.installed && !skill.coveredBy && skill.runtime !== 'cua') {
      const install = el('button', 'btn small primary', 'Install');
      install.onclick = async () => {
        install.disabled = true;
        const result = await window.coreai.builtinInstall(skill.name);
        toast(result.ok ? `${skill.title}: ${result.detail}` : `${skill.title}: ${result.detail}`, result.ok ? '' : 'error');
        await rerender();
      };
      actions.append(install);
    } else if (skill.installed && !skill.upToDate) {
      const force = !skill.managed || skill.detail.includes('modified');
      const restore = el('button', 'btn small primary', force ? 'Restore' : 'Update');
      restore.onclick = async () => {
        if (force && !window.confirm(`Overwrite ${skill.targetDir} with the packaged copy?`)) return;
        restore.disabled = true;
        const result = await window.coreai.builtinInstall(skill.name, force);
        toast(result.ok ? `${skill.title}: ${result.detail}` : `${skill.title}: ${result.detail}`, result.ok ? '' : 'error');
        await rerender();
      };
      actions.append(restore);
    }
    if (skill.docsUrl) {
      const docs = el('button', 'btn small', 'Docs');
      docs.onclick = () => void window.coreai.openExternal(skill.docsUrl);
      actions.append(docs);
    }
    row.append(actions);
    table.append(row);
  }
  section.append(table);
  return section;
}

/** Settings → Browser automation: the embedded pane plus the optional browser-use CLI. */
async function renderBrowserAutomationSection(): Promise<HTMLElement> {
  const section = el('div');
  section.append(el('h2', undefined, 'Browser automation'));
  section.append(el('div', 'hint', 'The embedded browser pane is always available for manual use. Agents drive it through browser-use over the app\'s CDP bridge; the CLI is the only extra dependency.'));
  const [tool, envelope] = await Promise.all([window.coreai.browserToolStatus(), window.coreai.builtinSkills()]);
  const skill = envelope.skills.find((entry) => entry.name === 'browser-use') ?? null;
  const grid = el('dl', 'settings-grid');
  const row = (label: string, value: string): void => {
    grid.append(el('dt', undefined, label));
    grid.append(el('dd', undefined, value));
  };
  row('browser-use CLI', tool.present ? `${tool.version ? `v${tool.version}` : 'installed'} - ${tool.path ?? ''}` : 'not installed');
  row('browser-use skill', skill ? `${builtinStatusLabel(skill)} - ${skill.targetDir}` : 'not in the built-in catalog');
  section.append(grid);
  const rerender = async (): Promise<void> => {
    const fresh = await renderBrowserAutomationSection();
    section.replaceWith(fresh);
  };
  const actions = el('div');
  actions.style.display = 'flex';
  actions.style.flexWrap = 'wrap';
  actions.style.gap = '8px';
  actions.style.margin = '10px 0 18px';
  if (!tool.present) {
    const install = el('button', 'btn small primary', 'Install browser-use CLI');
    install.onclick = async () => {
      if (!window.confirm('Install browser-use with uv, pipx or pip (whichever is available)?\n\nThe installer runs locally and may take a few minutes.')) return;
      install.disabled = true;
      install.textContent = 'Installing…';
      const result = await window.coreai.browserInstallTool();
      toast(result.ok ? `browser-use installed: ${result.detail}` : `browser-use install failed: ${result.detail}`, result.ok ? '' : 'error');
      await rerender();
    };
    actions.append(install);
  }
  if (skill && !skill.installed && !skill.coveredBy) {
    const install = el('button', 'btn small', 'Install skill');
    install.onclick = async () => {
      const result = await window.coreai.builtinInstall('browser-use');
      toast(result.ok ? `browser-use skill: ${result.detail}` : `browser-use skill: ${result.detail}`, result.ok ? '' : 'error');
      await rerender();
    };
    actions.append(install);
  }
  if (skill && skill.installed && !skill.upToDate) {
    const force = !skill.managed || skill.detail.includes('modified');
    const restore = el('button', 'btn small', force ? 'Restore skill' : 'Update skill');
    restore.onclick = async () => {
      if (force && !window.confirm(`Overwrite ${skill.targetDir} with the packaged copy?`)) return;
      const result = await window.coreai.builtinInstall('browser-use', force);
      toast(result.ok ? `browser-use skill: ${result.detail}` : `browser-use skill: ${result.detail}`, result.ok ? '' : 'error');
      await rerender();
    };
    actions.append(restore);
  }
  if (skill?.docsUrl) {
    const docs = el('button', 'btn small', 'Docs');
    docs.onclick = () => void window.coreai.openExternal(skill.docsUrl);
    actions.append(docs);
  }
  section.append(actions);
  return section;
}

/** Open the configuration dialog used by both the composer switch and Settings. */
let notifyDialogOpen = false;

async function openImChannelSettings(): Promise<void> {
  closeLibraryMenu();
  closeProfileMenu();
  closeConnectionPopover();
  dismissPluginPage();
  if (state.nav !== 'settings') lastNonSettingsNav = state.nav;
  activeSettingsTab = 'channels';
  state.nav = 'settings';
  renderSidebar();
  await renderContent();
  document.querySelector('[data-settings-section="im-channels"]')?.scrollIntoView({ block: 'start', behavior: 'smooth' });
}

async function openNotifySetupDialog(preferCurrent = false, autoConnect = false): Promise<boolean> {
  if (notifyDialogOpen) return false;
  notifyDialogOpen = true;
  const overlay = el('div', 'notify-overlay');
  const box = el('div', 'notify-dialog');
  overlay.append(box);
  document.body.append(overlay);

  return new Promise<boolean>((resolve) => {
    let settled = false;
    let renderToken = 0;
    let pollTimer: number | null = null;

    function stopPolling(): void {
      if (pollTimer === null) return;
      window.clearInterval(pollTimer);
      pollTimer = null;
    }

    function close(saved: boolean): void {
      if (settled) return;
      settled = true;
      stopPolling();
      notifyDialogOpen = false;
      document.removeEventListener('keydown', onKey);
      overlay.remove();
      resolve(saved);
    }

    function onKey(event: KeyboardEvent): void {
      if (event.key === 'Escape') close(false);
    }

    document.addEventListener('keydown', onKey);
    overlay.onclick = (event) => {
      if (event.target === overlay) close(false);
    };

    const render = async (): Promise<void> => {
      stopPolling();
      const token = ++renderToken;
      const [settings, targetsResult, ocg, admin] = await Promise.all([
        window.coreai.getSettings().catch(() => null),
        window.coreai.notificationsTargets().catch((error: unknown): { ok: boolean; targets?: OcgTargetView[]; error?: string } => ({
          ok: false,
          error: error instanceof Error ? error.message : String(error),
        })),
        window.coreai.channelsStatus().catch(() => null),
        window.coreai.channelsAdminOverview().catch(() => null),
      ]);
      if (settled || token !== renderToken) return;

      const current = normalizeNotifyTargetView(settings?.notifyTarget);
      state.notifyTarget = current;
      const targets = targetsResult.ok ? (targetsResult.targets ?? []) : [];
      if (autoConnect && targets.length > 0) {
        const fallback = defaultNotifyTarget(targets);
        if (fallback) {
          const saved = await window.coreai
            .setSettings({ notifyTarget: notifyTargetFromOcg(fallback) })
            .catch(() => null);
          const normalized = normalizeNotifyTargetView(saved?.notifyTarget);
          if (normalized) {
            if (settled || token !== renderToken) return;
            state.notifyTarget = normalized;
            close(true);
            return;
          }
        }
      }

      const header = el('div', 'notify-dialog-head');
      header.append(el('div', 'notify-dialog-title', 'Session notifications'));
      const closeButton = el('button', 'notify-dialog-close') as HTMLButtonElement;
      closeButton.append(icon('x'));
      closeButton.title = 'Close';
      closeButton.onclick = () => close(false);
      header.append(closeButton);

      const body = el('div', 'notify-dialog-body');
      body.append(el('div', 'hint', 'Get a message on your IM channel when a turn in this chat finishes.'));
      box.replaceChildren(header, body);

      const actions = el('div', 'notify-actions');
      const openSettings = el('button', 'btn small', 'Open Settings → IM channels');
      openSettings.onclick = () => {
        close(false);
        void openImChannelSettings();
      };
      const cancel = el('button', 'btn small', 'Cancel');
      cancel.onclick = () => close(false);

      if (!ocg?.present) {
        body.append(el('div', 'notify-status error', 'OCG is not installed. Install it, then sign in to a channel in Settings → IM channels.'));
        const install = el('button', 'btn small primary', 'Install OCG');
        install.onclick = async () => {
          if (!window.confirm('Install openclaw-channel-gateway with npm?\n\nRequires Node.js 22.12+. Channel credentials and QR login stay local.')) return;
          install.disabled = true;
          const result = await window.coreai.channelsInstallTool();
          toast(result.ok ? `OCG installed: ${result.detail}` : `OCG install failed: ${result.detail}`, result.ok ? '' : 'error');
          if (result.ok) void render();
          else install.disabled = false;
        };
        actions.append(install, openSettings, cancel);
        body.append(actions);
        return;
      }

      if (!targetsResult.ok) {
        body.append(el('div', 'notify-status error', targetsResult.error ?? 'OCG targets are unavailable'));
        body.append(el('div', 'hint', 'Start the OCG daemon (or enable the desktop IM bridge) in Settings → IM channels, then Refresh.'));
        const refresh = el('button', 'btn small', 'Refresh');
        refresh.onclick = () => void render();
        actions.append(refresh, openSettings, cancel);
        body.append(actions);
        return;
      }

      if (targets.length === 0) {
        body.append(el('div', 'hint', 'No address to pick yet. From the account that should receive the notice, send the bot one message, then click Refresh.'));
        const bound = admin?.ok ? admin.channels ?? [] : [];
        const describe = (channel: OcgChannel): string => {
          const ids = channel.accounts
            .map((account) => account.accountId)
            .filter((accountId) => accountId && accountId !== 'default');
          return `${notifyChannelLabel(channel.channelId)}${ids.length ? ` (${ids.join(', ')})` : ''}`;
        };
        const mailbox = bound.filter((channel) => channel.agentType === 'mailbox');
        const elsewhere = bound.filter((channel) => channel.agentType !== 'mailbox');
        if (mailbox.length) {
          body.append(el('div', 'hint', `Bots that can be picked after one message: ${mailbox.map(describe).join(' · ')}`));
        }
        if (elsewhere.length) {
          body.append(el('div', 'hint', `Not in mailbox mode, so they cannot appear here yet: ${elsewhere.map(describe).join(' · ')}. Use "Route to desktop" in Settings → IM channels first.`));
        }
        const refresh = el('button', 'btn small', 'Refresh');
        refresh.onclick = () => void render();
        actions.append(refresh, openSettings, cancel);
        body.append(actions);
        pollTimer = window.setInterval(() => void render(), 5_000);
        return;
      }

      const channels = notifyTargetChannels(targets);
      const preferred = preferCurrent && current
        ? targets.find((entry) => notifyTargetKey(entry) === notifyTargetKey(current))
        : undefined;
      const initial = preferred ?? defaultNotifyTarget(targets);
      let selectedChannel = initial?.channel ?? channels[0] ?? '';
      let preferredKey = preferred ? notifyTargetKey(preferred) : '';

      const channelSelect = el('select', 'notify-select') as HTMLSelectElement;
      for (const channel of channels) {
        const option = el('option', undefined, notifyChannelLabel(channel)) as HTMLOptionElement;
        option.value = channel;
        channelSelect.append(option);
      }
      channelSelect.value = selectedChannel;

      const select = el('select', 'notify-select') as HTMLSelectElement;
      const targetHint = el('div', 'hint');
      const updateTargetHint = (): void => {
        const entry = targets.find((candidate) => notifyTargetKey(candidate) === select.value);
        if (!entry) {
          targetHint.textContent = '';
          return;
        }
        const shared = entry.chatType === 'group' ? ' · this target is shared — the message is visible to the group' : '';
        targetHint.textContent = `Target: ${maskNotifyTarget(entry.target)}${shared}`;
      };
      const fillTargets = (): void => {
        const entries = notifyTargetsForChannel(targets, selectedChannel);
        select.replaceChildren();
        for (const entry of entries) {
          const option = el('option', undefined, notifyTargetOptionLabel(entry)) as HTMLOptionElement;
          option.value = notifyTargetKey(entry);
          select.append(option);
        }
        const fallback = entries.find((entry) => notifyTargetKey(entry) === preferredKey)
          ?? entries.find((entry) => entry.chatType !== 'group')
          ?? entries[0];
        if (fallback) select.value = notifyTargetKey(fallback);
        updateTargetHint();
      };
      channelSelect.onchange = () => {
        selectedChannel = channelSelect.value;
        fillTargets();
      };
      select.onchange = () => {
        preferredKey = select.value;
        updateTargetHint();
      };
      fillTargets();

      const field = (label: string, control: HTMLElement): HTMLElement => {
        const wrapper = el('div', 'notify-field');
        wrapper.append(el('div', 'notify-field-label', label), control);
        return wrapper;
      };

      const status = el('div', 'notify-status');
      const saveButton = el('button', 'btn small primary', 'Save');
      const testButton = el('button', 'btn small', 'Send test');
      const save = async (closeAfter: boolean): Promise<boolean> => {
        const entry = targets.find((candidate) => notifyTargetKey(candidate) === select.value);
        if (!entry) {
          status.textContent = 'Select a channel target first';
          status.className = 'notify-status error';
          return false;
        }
        saveButton.disabled = true;
        const saved = await window.coreai.setSettings({ notifyTarget: notifyTargetFromOcg(entry) }).catch(() => null);
        saveButton.disabled = false;
        const normalized = normalizeNotifyTargetView(saved?.notifyTarget);
        if (!normalized) {
          status.textContent = 'Could not save the notification target';
          status.className = 'notify-status error';
          return false;
        }
        state.notifyTarget = normalized;
        status.textContent = `Saved — ${notifyTargetDisplayLabel(normalized)}`;
        status.className = 'notify-status';
        if (closeAfter) {
          toast('Notification target saved');
          close(true);
        }
        return true;
      };
      saveButton.onclick = () => void save(true);
      testButton.onclick = async () => {
        if (!(await save(false))) return;
        testButton.disabled = true;
        const result = await window.coreai.notificationsTest().catch((error: unknown) => ({
          ok: false,
          error: error instanceof Error ? error.message : String(error),
        }));
        testButton.disabled = false;
        status.textContent = result.ok ? 'Test message sent' : `Test failed: ${result.error ?? 'unknown error'}`;
        status.className = result.ok ? 'notify-status' : 'notify-status error';
      };

      if (channels.length > 1) {
        body.append(el('div', 'hint', 'Multiple channels are bound — pick the channel that should receive the notice.'));
      }
      body.append(
        ...(channels.length > 1 ? [field('Channel', channelSelect)] : []),
        field('Send to', select),
        targetHint,
        el('div', 'hint', 'The target is saved on this machine; the switch stays per session.'),
        status,
      );
      actions.append(saveButton, testButton, cancel);
      body.append(actions);
    };

    void render();
  });
}

async function verifyNotifyChannel(): Promise<{ ok: boolean; error?: string }> {
  // The handshake names the session, so a channel shared by several sessions stays readable.
  return window.coreai.notificationsVerify(state.workspace ?? undefined, state.sessionId ?? undefined).catch((error: unknown) => ({
    ok: false,
    error: error instanceof Error ? error.message : String(error),
  }));
}

/**
 * Opting in is the moment to prove the channel works. When the handshake fails — most often
 * because WeChat/QQ only allow proactive sends after the user messaged the bot — the retry
 * dialog tells the user to warm the channel and lets them confirm once they have.
 */
async function ensureNotifyChannelVerified(target: NotifyTargetView): Promise<boolean> {
  const first = await verifyNotifyChannel();
  if (first.ok) return true;
  return openNotifyWarmupDialog(target, first.error ?? 'unknown error');
}

function openNotifyWarmupDialog(target: NotifyTargetView, initialError: string): Promise<boolean> {
  if (notifyDialogOpen) return Promise.resolve(false);
  notifyDialogOpen = true;
  const overlay = el('div', 'notify-overlay');
  const box = el('div', 'notify-dialog');
  overlay.append(box);
  document.body.append(overlay);

  return new Promise<boolean>((resolve) => {
    let settled = false;
    let busy = false;

    function close(verified: boolean): void {
      if (settled) return;
      settled = true;
      notifyDialogOpen = false;
      document.removeEventListener('keydown', onKey);
      overlay.remove();
      resolve(verified);
    }

    function onKey(event: KeyboardEvent): void {
      if (event.key === 'Escape') close(false);
    }

    document.addEventListener('keydown', onKey);
    overlay.onclick = (event) => {
      if (event.target === overlay) close(false);
    };

    const header = el('div', 'notify-dialog-head');
    header.append(el('div', 'notify-dialog-title', 'Session notifications'));
    const closeButton = el('button', 'notify-dialog-close') as HTMLButtonElement;
    closeButton.append(icon('x'));
    closeButton.title = 'Close';
    closeButton.onclick = () => close(false);
    header.append(closeButton);

    const body = el('div', 'notify-dialog-body');
    body.append(
      el('div', 'notify-status error', `Could not send a message to ${notifyTargetDisplayLabel(target)}.`),
      el('div', 'notify-status error', initialError),
      el('div', 'hint', notifyVerifyFailureHint(target.channel)),
    );

    const status = el('div', 'notify-status');
    const retry = el('button', 'btn small primary', 'I have sent it — retry') as HTMLButtonElement;
    retry.onclick = async () => {
      if (busy) return;
      busy = true;
      retry.disabled = true;
      status.textContent = 'Sending…';
      status.className = 'notify-status';
      const result = await verifyNotifyChannel();
      busy = false;
      retry.disabled = false;
      if (!result.ok) {
        status.textContent = `Still failing: ${result.error ?? 'unknown error'}`;
        status.className = 'notify-status error';
        return;
      }
      close(true);
    };
    const openSettings = el('button', 'btn small', 'Open Settings → IM channels');
    openSettings.onclick = () => {
      close(false);
      void openImChannelSettings();
    };
    const cancel = el('button', 'btn small', 'Cancel');
    cancel.onclick = () => close(false);

    const actions = el('div', 'notify-actions');
    actions.append(retry, openSettings, cancel);
    body.append(status, actions);
    box.append(header, body);
  });
}

/** Settings → IM channels: local OCG daemon and the optional ocg skill. */
async function renderChannelsSection(): Promise<HTMLElement> {
  const section = el('div');
  section.dataset.settingsSection = 'im-channels';
  section.append(el('h2', undefined, 'IM channels'));
  section.append(el('div', 'hint', 'Read and reply to QQ, WeChat, Telegram, DingTalk or Discord through a local OpenClaw Channel Gateway. Credentials, channel configuration and QR login stay on this machine; the app does not store them.'));
  const [status, envelope, settings, bridge, admin] = await Promise.all([
    window.coreai.channelsStatus(),
    window.coreai.builtinSkills(),
    window.coreai.getSettings(),
    window.coreai.channelsBridgeStatus(),
    window.coreai.channelsAdminOverview(),
  ]);
  const skill = envelope.skills.find((entry) => entry.name === 'ocg') ?? null;
  const grid = el('dl', 'settings-grid');
  const row = (label: string, value: string): void => {
    grid.append(el('dt', undefined, label));
    grid.append(el('dd', undefined, value));
  };
  const ocgLatest = status.updateAvailable && status.latest ? ` · latest v${status.latest}` : '';
  row('OCG CLI', status.present ? `${status.version ? `v${status.version}` : 'installed'}${ocgLatest} - ${status.path ?? ''}` : 'not installed');
  row('OCG daemon', status.daemon ?? (status.present ? 'status unknown' : 'not available'));
  if (admin.ok) {
    row('OCG transport', admin.agentType ?? 'unknown');
    row('OCG mailbox', admin.mailbox?.enabled
      ? `enabled · ${admin.mailbox.pending ?? 0} pending · ${admin.mailbox.leased ?? 0} leased · ${admin.mailbox.done ?? 0} done`
      : 'disabled');
  }
  row('ocg skill', skill ? `${builtinStatusLabel(skill)} - ${skill.targetDir}` : 'not in the built-in catalog');
  row('Desktop bridge', bridge?.running ? `running · consumer ${bridge.consumer}` : bridge?.enabled ? 'starting…' : 'stopped');
  row('Last IM message', bridge?.lastMessageAt ? `${new Date(bridge.lastMessageAt).toLocaleTimeString()} · ${bridge.lastPeer ?? ''}` : 'none');
  row('Last IM reply', bridge?.lastReplyAt ? new Date(bridge.lastReplyAt).toLocaleTimeString() : 'none');
  row('Bridge error', bridge?.lastError ?? 'none');
  section.append(grid);
  const bridgeOn = bridge?.enabled === true || settings?.channelsBridgeEnabled === true;
  const mailboxChannels = (admin.channels ?? []).filter((channel) => channel.agentType === 'mailbox');
  if (bridgeOn && admin.ok && (!admin.mailbox?.enabled || mailboxChannels.length === 0)) {
    const routes = (admin.channels ?? [])
      .map((channel) => `${channel.channelId} → ${channel.agentType}`)
      .join(', ');
    section.append(el('div', 'hint',
      `The desktop bridge is on, but no channel is routed to the OCG mailbox${routes ? ` (${routes})` : ''}. `
      + 'Those messages still go to their http/acp agent, so no desktop session is created. '
      + 'Use “Route to desktop” on a channel below, and check that binding points at the workspace where you want the conversation to live.'));
  }
  const rerender = async (): Promise<void> => {
    const fresh = await renderChannelsSection();
    section.replaceWith(fresh);
  };
  const toolActions = el('div');
  toolActions.style.display = 'flex';
  toolActions.style.gap = '8px';
  toolActions.style.margin = '10px 0 4px';
  if (!status.present) {
    const install = el('button', 'btn small primary', 'Install OCG');
    install.onclick = async () => {
      const confirmed = window.confirm('Install openclaw-channel-gateway with npm?\n\nRequires Node.js 22.12+. Channel credentials and QR login stay local.');
      if (!confirmed) return;
      install.disabled = true;
      install.textContent = 'Installing…';
      const result = await window.coreai.channelsInstallTool();
      toast(result.ok ? `OCG installed: ${result.detail}` : `OCG install failed: ${result.detail}`, result.ok ? '' : 'error');
      await rerender();
    };
    toolActions.append(install);
  } else if (status.updateAvailable || !status.latest) {
    const update = el('button', 'btn small primary', 'Update OCG');
    update.title = status.latest ? `Update to ${status.latest}` : 'Reinstall the latest release';
    update.onclick = async () => {
      const confirmed = window.confirm('Update openclaw-channel-gateway to the latest release?\n\nThe local OCG daemon restarts so the new build is loaded.');
      if (!confirmed) return;
      update.disabled = true;
      update.textContent = 'Updating…';
      const result = await window.coreai.channelsInstallTool();
      toast(result.ok ? `OCG updated: ${result.detail}` : `OCG update failed: ${result.detail}`, result.ok ? '' : 'error');
      await rerender();
    };
    toolActions.append(update);
  }
  if (toolActions.childElementCount > 0) section.append(toolActions);
  const enableLabel = el('label', 'schedule-filter');
  const toggle = el('input') as HTMLInputElement;
  toggle.type = 'checkbox';
  toggle.checked = skill?.installed === true || settings?.channelsSkillEnabled === true;
  toggle.onchange = async () => {
    if (toggle.checked && !window.confirm('Enable IM channels for agents?\n\nWhen configured, agents can read and send messages through your QQ/WeChat/Telegram/DingTalk/Discord channels. Only enable this if you want that access.')) {
      toggle.checked = false;
      return;
    }
    toggle.disabled = true;
    const result = await window.coreai.channelsSetEnabled(toggle.checked);
    toast(result.skill?.ok === false ? `ocg skill: ${result.skill.detail}` : `IM channels ${toggle.checked ? 'enabled' : 'disabled'}`);
    await rerender();
  };
  enableLabel.append(toggle, document.createTextNode('Enable the ocg skill for this desktop'));
  section.append(enableLabel);

  const bridgeLabel = el('label', 'schedule-filter');
  const bridgeToggle = el('input') as HTMLInputElement;
  bridgeToggle.type = 'checkbox';
  bridgeToggle.checked = bridgeOn;
  bridgeToggle.onchange = async () => {
    if (bridgeToggle.checked && !window.confirm('Enable the desktop IM bridge?\n\nIncoming messages run through an agent in the current workspace and are replied to on your behalf. P0 supports text only and has no sender allowlist in OCG yet — only use it with a bot you control.')) {
      bridgeToggle.checked = false;
      return;
    }
    bridgeToggle.disabled = true;
    const state = await window.coreai.channelsBridgeSetEnabled(bridgeToggle.checked);
    toast(state?.running ? 'Desktop IM bridge started' : 'Desktop IM bridge stopped');
    await rerender();
  };
  bridgeLabel.append(bridgeToggle, document.createTextNode('Route incoming IM messages into desktop sessions (P0)'));
  section.append(bridgeLabel);
  section.append(el('div', 'hint', 'The bridge only consumes channels whose OCG agentType is "mailbox". The conversation is created in the workspace selected by the routing binding below, or in the workspace currently open in the app — where it behaves like any other desktop session. While the bridge runs, do not also poll the same mailbox with the ocg skill: the two consumers would compete for messages. Text only; direct messages and group @mentions.'));

  section.append(el('h3', undefined, 'Completion notifications'));
  const notifyTarget = normalizeNotifyTargetView(settings?.notifyTarget);
  const notifyGrid = el('dl', 'settings-grid');
  notifyGrid.append(el('dt', undefined, 'Notify channel'));
  notifyGrid.append(el('dd', undefined, notifyTargetDisplayLabel(notifyTarget)));
  section.append(notifyGrid);
  section.append(el('div', 'hint', 'Send one message through this machine\'s OCG daemon when a chat turn finishes. The switch is per session, in the chat composer.'));
  const notifyActions = el('div', 'notify-actions');
  const configureNotify = el('button', 'btn small primary', 'Configure…');
  configureNotify.onclick = async () => {
    if (await openNotifySetupDialog(true)) {
      renderComposerControls();
      await rerender();
    }
  };
  const testNotify = el('button', 'btn small', 'Send test');
  testNotify.onclick = async () => {
    testNotify.disabled = true;
    const result = await window.coreai.notificationsTest().catch((error: unknown) => ({
      ok: false,
      error: error instanceof Error ? error.message : String(error),
    }));
    testNotify.disabled = false;
    toast(result.ok ? 'Test notification sent' : `Test failed: ${result.error ?? 'unknown error'}`, result.ok ? '' : 'error');
  };
  notifyActions.append(configureNotify, testNotify);
  section.append(notifyActions);

  const setup = el('pre', undefined, [
    'ocg config set channels.<channel-id>.agentType mailbox',
    'ocg daemon stop && ocg daemon start   # a restart releases a previous ACP process',
    'ocg channels login --channel <channel-id>',
  ].join('\n'));
  setup.style.margin = '8px 0 12px';
  setup.style.padding = '10px 12px';
  setup.style.borderRadius = '6px';
  setup.style.background = 'var(--color-bg-tertiary)';
  setup.style.fontSize = '11px';
  setup.style.whiteSpace = 'pre-wrap';
  section.append(setup);

  section.append(el('h3', undefined, 'Channels'));

  const openLogin = async (channelId: string, accountId: string): Promise<void> => {
    const started = await window.coreai.channelsLoginStart(channelId, accountId);
    if (!started.ok || !started.loginId || !started.qrImage) {
      toast(started.error ?? 'Login start failed (QR image unavailable)', 'error');
      return;
    }
    const overlay = el('div');
    Object.assign(overlay.style, {
      position: 'fixed', inset: '0', background: 'rgba(0,0,0,.65)',
      display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: '9999',
    });
    const box = el('div');
    Object.assign(box.style, {
      background: 'var(--color-bg-secondary)', padding: '20px', borderRadius: '10px',
      width: '320px', textAlign: 'center',
    });
    const title = el('div', undefined, `Login · ${channelId}`);
    title.style.fontWeight = '600';
    title.style.marginBottom = '10px';
    const image = el('img') as HTMLImageElement;
    image.src = started.qrImage;
    image.width = 260;
    image.height = 260;
    image.style.background = '#fff';
    image.style.padding = '8px';
    image.style.borderRadius = '6px';
    const status = el('div', 'hint', '等待扫码…');
    status.style.margin = '10px 0';
    let timer: number | null = null;
    const close = async (cancel: boolean): Promise<void> => {
      if (timer !== null) window.clearInterval(timer);
      timer = null;
      overlay.remove();
      if (cancel && started.loginId) await window.coreai.channelsLoginCancel(channelId, started.loginId);
    };
    const cancel = el('button', 'btn small', 'Cancel');
    cancel.onclick = () => void close(true);
    box.append(title, image, status, cancel);
    overlay.append(box);
    document.body.append(overlay);
    timer = window.setInterval(async () => {
      if (!started.loginId) return;
      const result = await window.coreai.channelsLoginStatus(channelId, started.loginId);
      if (!result.ok) {
        status.textContent = result.error ?? 'status failed';
        return;
      }
      status.textContent = result.status === 'pending'
        ? '等待扫码…'
        : result.status === 'confirmed'
          ? `已连接：${result.accountId ?? ''}`
          : result.message ?? result.status ?? 'failed';
      if (result.status === 'confirmed') {
        await close(false);
        toast(`${channelId} 已登录`);
        await rerender();
      } else if (result.status === 'expired' || result.status === 'failed' || result.status === 'cancelled') {
        if (timer !== null) window.clearInterval(timer);
        timer = null;
      }
    }, 2_000);
  };

  if (!admin.ok) {
    section.append(el('div', 'hint', admin.error ?? 'OCG channel admin unavailable'));
  } else if (!admin.channels?.length) {
    section.append(el('div', 'hint', admin.warning
      ? `No running channels reported by OCG (${admin.warning}).`
      : 'No running channels reported by OCG.'));
  } else {
    if (admin.statusOnly) {
      section.append(el('div', 'hint',
        `OCG's channel admin API is unavailable until a channel is routed to the mailbox${admin.warning ? ` (${admin.warning})` : ''}. `
        + 'Showing the running channels from `ocg status`; Start/Stop/Login stay in the terminal until then, but "Route to desktop" works.'));
    }
    for (const channel of admin.channels) {
      const card = el('div');
      Object.assign(card.style, {
        border: '1px solid var(--color-border)', borderRadius: '8px',
        padding: '10px 12px', margin: '0 0 10px',
      });
      const heading = el('div');
      heading.append(el('strong', undefined, channel.channelId));
      heading.append(el('span', 'hint', ` · ${channel.agentType}${channel.enabled ? '' : ' · disabled'}`));
      card.append(heading);
      for (const account of channel.accounts) {
        const row = el('div');
        Object.assign(row.style, {
          display: 'flex', alignItems: 'center', justifyContent: 'space-between',
          gap: '8px', marginTop: '6px',
        });
        row.append(el('span', undefined, `${account.running ? '● running' : '○ stopped'} · ${account.accountId}`));
        if (!admin.statusOnly) {
          const accountButtons = el('div');
          Object.assign(accountButtons.style, { display: 'flex', gap: '6px' });
          const toggleAccount = el('button', 'btn small', account.running ? 'Stop' : 'Start');
          toggleAccount.onclick = async () => {
            const result = await window.coreai.channelsAdminOp(
              channel.channelId,
              account.running ? 'stop' : 'start',
              account.accountId,
            );
            toast(result.ok
              ? `${channel.channelId}/${account.accountId}: ${account.running ? 'stopped' : 'started'}`
              : result.error ?? 'operation failed', result.ok ? '' : 'error');
            await rerender();
          };
          const relink = el('button', 'btn small', 'Relink');
          relink.onclick = () => void openLogin(channel.channelId, account.accountId);
          accountButtons.append(toggleAccount, relink);
          row.append(accountButtons);
        }
        card.append(row);
      }
      const operations = el('div');
      Object.assign(operations.style, { display: 'flex', flexWrap: 'wrap', gap: '8px', marginTop: '10px' });
      const add = el('button', 'btn small', 'Login / Add account');
      add.onclick = () => void openLogin(channel.channelId, 'default');
      const run = async (op: 'start' | 'stop' | 'restart'): Promise<void> => {
        const result = await window.coreai.channelsAdminOp(channel.channelId, op);
        toast(result.ok ? `${channel.channelId}: ${op}` : result.error ?? `${op} failed`, result.ok ? '' : 'error');
        await rerender();
      };
      const start = el('button', 'btn small', 'Start');
      start.onclick = () => void run('start');
      const stop = el('button', 'btn small', 'Stop');
      stop.onclick = () => void run('stop');
      const restart = el('button', 'btn small', 'Restart');
      restart.onclick = () => void run('restart');
      if (channel.agentType !== 'mailbox') {
        const route = el('button', 'btn small', 'Route to desktop');
        route.title = 'Set this channel to the OCG mailbox so the desktop bridge answers it';
        route.onclick = async () => {
          const acpNote = channel.agentType === 'acp'
            ? '\n\nOCG runs a separate ACP process for this channel; the daemon will restart to release its sessions (all channels reconnect briefly).'
            : '';
          const bridgeNote = bridgeOn
            ? ''
            : '\n\nThe desktop bridge is stopped: enable it above, or incoming messages will wait in the OCG mailbox.';
          if (!window.confirm(`Route ${channel.channelId} to the desktop bridge?\n\nThis sets channels.${channel.channelId}.agentType = "mailbox" in ~/.openclaw-channel-gateway/ocg.json. Incoming messages will create desktop sessions instead of being handled by the ${channel.agentType} agent.${acpNote}${bridgeNote}`)) return;
          route.disabled = true;
          const result = await window.coreai.channelsRouteToDesktop(channel.channelId);
          if (!result.ok) toast(result.error ?? 'routing failed', 'error');
          else if (result.warning) toast(result.warning, 'error');
          else toast(`${channel.channelId}: now routed to the desktop mailbox`);
          await rerender();
        };
        operations.append(route);
      }
      if (!admin.statusOnly) operations.append(add, start, stop, restart);
      card.append(operations);
      section.append(card);
    }
  }

  section.append(el('h3', undefined, 'Routing bindings'));
  section.append(el('div', 'hint', 'Most specific match wins: peer > account > channel. Leave account/peer blank to match any; use * as an explicit wildcard.'));

  const bindings = (settings?.channelBindings ?? []) as Array<{
    match?: { channel?: string; accountId?: string; peer?: { kind?: string; id?: string } };
    workspace?: string;
    agent?: string;
  }>;
  const saveBindings = async (next: typeof bindings): Promise<void> => {
    await window.coreai.setSettings({ channelBindings: next });
    toast('Routing bindings saved');
    await rerender();
  };
  for (let index = 0; index < bindings.length; index += 1) {
    const binding = bindings[index];
    const row = el('div');
    Object.assign(row.style, {
      display: 'flex', alignItems: 'center', justifyContent: 'space-between',
      gap: '8px', borderBottom: '1px solid var(--color-border)', padding: '6px 0',
    });
    const match = binding.match ?? {};
    const parts = [
      match.channel ?? '*',
      match.accountId ? `account=${match.accountId}` : 'account=*',
      match.peer?.kind ? `peer=${match.peer.kind}${match.peer.id ? `:${match.peer.id}` : ':*'}` : 'peer=*',
    ];
    row.append(el('span', undefined, `${parts.join(' · ')} → ${binding.workspace ?? ''}${binding.agent ? ` (agent: ${binding.agent})` : ''}`));
    const remove = el('button', 'btn small', 'Remove');
    remove.onclick = () => void saveBindings(bindings.filter((_, position) => position !== index));
    row.append(remove);
    section.append(row);
  }

  const addForm = el('div');
  Object.assign(addForm.style, { display: 'flex', flexWrap: 'wrap', gap: '6px', margin: '10px 0' });
  const channelInput = el('input') as HTMLInputElement;
  channelInput.placeholder = 'channel';
  channelInput.value = 'openclaw-weixin';
  channelInput.style.width = '150px';
  const accountInput = el('input') as HTMLInputElement;
  accountInput.placeholder = 'account (optional)';
  accountInput.style.width = '150px';
  const kindSelect = el('select') as HTMLSelectElement;
  for (const [value, label] of [['', 'any peer'], ['direct', 'direct'], ['group', 'group'], ['channel', 'channel']]) {
    const option = el('option', undefined, label) as HTMLOptionElement;
    option.value = value;
    kindSelect.append(option);
  }
  const peerInput = el('input') as HTMLInputElement;
  peerInput.placeholder = 'peer id (optional)';
  peerInput.style.width = '170px';
  const workspaceInput = el('input') as HTMLInputElement;
  workspaceInput.placeholder = 'workspace';
  workspaceInput.style.flex = '1';
  workspaceInput.style.minWidth = '180px';
  const agentInput = el('input') as HTMLInputElement;
  agentInput.placeholder = 'agent (default dispatcher)';
  agentInput.style.width = '170px';
  const choose = el('button', 'btn small', 'Choose');
  choose.onclick = async () => {
    const workspace = await window.coreai.chooseWorkspace();
    if (workspace) workspaceInput.value = workspace;
  };
  const add = el('button', 'btn small primary', 'Add binding');
  add.onclick = async () => {
    const channel = channelInput.value.trim();
    const workspace = workspaceInput.value.trim();
    if (!channel || !workspace) {
      toast('channel and workspace are required', 'error');
      return;
    }
    const match: { channel: string; accountId?: string; peer?: { kind?: string; id?: string } } = { channel };
    const account = accountInput.value.trim();
    if (account) match.accountId = account;
    const kind = kindSelect.value;
    const peerId = peerInput.value.trim();
    if (kind || peerId) match.peer = { ...(kind ? { kind } : {}), ...(peerId ? { id: peerId } : {}) };
    const agent = agentInput.value.trim();
    await saveBindings([...bindings, { match, workspace, ...(agent ? { agent } : {}) }]);
  };
  addForm.append(channelInput, accountInput, kindSelect, peerInput, workspaceInput, agentInput, choose, add);
  section.append(addForm);

  const actions = el('div');
  actions.style.display = 'flex';
  actions.style.flexWrap = 'wrap';
  actions.style.gap = '8px';
  actions.style.margin = '10px 0 18px';
  if (!status.present) {
    const install = el('button', 'btn small primary', 'Install OCG');
    install.onclick = async () => {
      if (!window.confirm('Install openclaw-channel-gateway with npm?\n\nRequires Node.js 22.12+. Channel credentials and QR login stay local.')) return;
      install.disabled = true;
      install.textContent = 'Installing…';
      const result = await window.coreai.channelsInstallTool();
      toast(result.ok ? `OCG installed: ${result.detail}` : `OCG install failed: ${result.detail}`, result.ok ? '' : 'error');
      await rerender();
    };
    actions.append(install);
  }
  if (skill?.installed && !skill.upToDate) {
    const force = !skill.managed || skill.detail.includes('modified');
    const restore = el('button', 'btn small', force ? 'Restore skill' : 'Update skill');
    restore.onclick = async () => {
      if (force && !window.confirm(`Overwrite ${skill.targetDir} with the packaged copy?`)) return;
      const result = await window.coreai.builtinInstall('ocg', force);
      toast(result.ok ? `ocg skill: ${result.detail}` : `ocg skill: ${result.detail}`, result.ok ? '' : 'error');
      await rerender();
    };
    actions.append(restore);
  }
  if (skill?.docsUrl) {
    const docs = el('button', 'btn small', 'Setup guide');
    docs.onclick = () => void window.coreai.openExternal(skill.docsUrl);
    actions.append(docs);
  }
  const refresh = el('button', 'btn small', 'Refresh');
  refresh.onclick = () => void rerender();
  actions.append(refresh);
  section.append(actions);
  return section;
}

/**
 * Settings → Computer use (design §4.10, CUA CLI route): status of the cua CLI, the local
 * cua-spacesd service, the host target and the gui-automation skill, plus the one-time
 * enablement. Enabling is what advertises computer use to the engine; without it agents are
 * never told the desktop is available.
 */
async function renderComputerUseSection(): Promise<HTMLElement> {
  const section = el('div');
  section.append(el('h2', undefined, 'Computer use'));
  section.append(el('div', 'hint', 'Agents operate native apps through the CUA CLI (cua do): screenshots, clicks, '
    + 'typing, windows. Enabling grants desktop consent, installs CUA\'s local cua-spacesd service '
    + '(loopback 127.0.0.1:3211) and the gui-automation skill. It is the last resort behind shell, files and the browser pane.'));
  const status = await window.coreai.computerStatus();
  if (!status) {
    section.append(el('div', 'notice error', 'Computer use is unavailable in this build.'));
    return section;
  }

  const grid = el('dl', 'settings-grid');
  const row = (label: string, value: string): void => {
    grid.append(el('dt', undefined, label));
    grid.append(el('dd', undefined, value));
  };
  const cuaLatest = status.cli.updateAvailable && status.cli.latest
    ? ` · latest v${status.cli.latest}`
    : '';
  row('CUA CLI', status.cli.present
    ? `${status.cli.version ? `v${status.cli.version}` : 'installed'}${cuaLatest} - ${status.cli.path ?? ''}`
    : 'not installed');
  const access: string[] = [];
  access.push(status.consent ? 'consent granted' : 'consent missing');
  access.push(status.host.running ? `service running (${status.host.mode ?? 'unknown'} mode)` : status.host.configured ? 'service stopped' : 'service not set up');
  row('Desktop access', access.join(' - '));
  row('Host target', `${status.target.host ? 'selected' : 'not selected'} - ${status.token ? 'access token stored' : 'no access token'}`);
  row('gui-automation skill', `${status.skill.detail} (${status.skill.targetDir})`);
  row('Status', status.enabled ? (status.ready ? 'enabled and ready' : 'enabled, setup incomplete') : 'disabled');
  section.append(grid);

  if (status.problems.length > 0) {
    const problems = el('div', 'notice');
    problems.append(el('div', undefined, 'Setup needed:'));
    for (const problem of status.problems) problems.append(el('div', undefined, `- ${problem}`));
    section.append(problems);
  }

  const actions = el('div');
  actions.style.display = 'flex';
  actions.style.gap = '8px';
  actions.style.margin = '10px 0 18px';

  const rerender = async (): Promise<HTMLElement> => {
    const fresh = await renderComputerUseSection();
    section.replaceWith(fresh);
    return fresh;
  };

  if (!status.skill.installed) {
    const restoreRow = el('div');
    restoreRow.style.margin = '0 0 10px';
    const restore = el('button', 'btn small', 'Restore gui-automation skill');
    restore.title = 'Install the packaged GUI automation skill without changing the CUA service';
    restore.onclick = async () => {
      restore.disabled = true;
      const result = await window.coreai.builtinInstall('gui-automation');
      toast(result.ok ? `gui-automation: ${result.detail}` : `gui-automation: ${result.detail}`, result.ok ? '' : 'error');
      await rerender();
    };
    restoreRow.append(restore);
    section.append(restoreRow);
  }

  const refresh = el('button', 'btn small', 'Refresh');
  refresh.onclick = () => void rerender();
  actions.append(refresh);

  if (!status.cli.present) {
    const install = el('button', 'btn small', 'Install CUA CLI');
    install.onclick = async () => {
      const confirmed = window.confirm('Install the CUA CLI from cua.ai with the official installer?\n\n'
        + 'It downloads the CLI to %LOCALAPPDATA%\\Programs\\cua\\bin and adds it to your user PATH.\n'
        + 'No sign-in, no VMs, CLI only.');
      if (!confirmed) return;
      install.disabled = true;
      install.textContent = 'Installing…';
      const result = await window.coreai.computerInstallCli();
      toast(result.ok ? `CUA CLI installed: ${result.detail}` : `CUA CLI install failed: ${result.detail}`);
      await rerender();
    };
    actions.append(install);
  }

  if (status.cli.present && (status.cli.updateAvailable || !status.cli.latest)) {
    const update = el('button', 'btn small', 'Update CUA CLI');
    update.title = status.cli.latest ? `Update to ${status.cli.latest}` : 'Reinstall the latest CLI';
    update.onclick = async () => {
      const confirmed = window.confirm('Update the CUA CLI with the official installer from cua.ai?\n\n'
        + 'It replaces the binary in %LOCALAPPDATA%\\Programs\\cua\\bin and refreshes the local host service '
        + 'when one is configured. Computer use stays enabled.');
      if (!confirmed) return;
      update.disabled = true;
      update.textContent = 'Updating…';
      const result = await window.coreai.computerUpdateCli();
      toast(result.ok ? `CUA CLI updated: ${result.detail}` : `CUA CLI update failed: ${result.detail}`);
      await rerender();
    };
    actions.append(update);
  }

  if (!status.enabled) {
    const enable = el('button', 'btn small primary', 'Enable computer use');
    enable.onclick = async () => {
      const confirmed = window.confirm('Enable computer use for this app?\n\n'
        + '- install the CUA CLI if missing\n'
        + '- grant desktop consent (cua do-host-consent)\n'
        + '- install CUA\'s local cua-spacesd service on loopback 127.0.0.1:3211\n'
        + '- install the gui-automation skill into ~/.core-ai/skills\n\n'
        + 'Agents in this app can then operate your desktop through the cua CLI.');
      if (!confirmed) return;
      enable.disabled = true;
      enable.textContent = 'Enabling…';
      const result = await window.coreai.computerEnable();
      toast(result.ok ? 'Computer use enabled - new sessions can drive the desktop via the CUA CLI'
        : 'Computer use could not be fully enabled - see the step list in Settings');
      await resumeOpenSession();
      const fresh = await rerender();
      if (!result.ok && result.steps.length > 0) {
        const list = el('div', 'notice error');
        for (const step of result.steps) {
          list.append(el('div', undefined, `${step.ok ? 'ok' : 'failed'} - ${step.step}: ${step.detail}`));
        }
        fresh.append(list);
      }
    };
    actions.append(enable);
  } else {
    const disable = el('button', 'btn small', 'Disable');
    disable.onclick = async () => {
      const confirmed = window.confirm('Disable computer use?\n\nAgents will no longer be told the desktop is available. '
        + 'The CUA service and desktop consent stay installed - remove the service separately if you want it gone.');
      if (!confirmed) return;
      disable.disabled = true;
      await window.coreai.computerDisable();
      toast('Computer use disabled');
      await resumeOpenSession();
      await rerender();
    };
    actions.append(disable);
  }

  if (status.host.configured) {
    const remove = el('button', 'btn small danger', 'Remove CUA service…');
    remove.onclick = async () => {
      const confirmed = window.confirm('Remove CUA\'s local desktop service (cua host remove)?\n\n'
        + 'Desktop access stops until computer use is enabled again.');
      if (!confirmed) return;
      remove.disabled = true;
      const result = await window.coreai.computerRemoveService();
      toast(result.ok ? 'CUA service removed' : `Remove failed: ${result.detail}`);
      await resumeOpenSession();
      await rerender();
    };
    actions.append(remove);
  }

  section.append(actions);
  return section;
}

// ---------- about & updates ----------

/** CHANGELOG.md, newest release first (scripts/build.mjs). */
declare const __CHANGELOG__: ReleaseNotes[];

interface AboutUpdateNodes {
  root: HTMLElement;
  status: HTMLElement;
  pending: HTMLElement;
  bar: HTMLElement;
  fill: HTMLElement;
  check: HTMLButtonElement;
  action: HTMLButtonElement;
  notes: HTMLButtonElement;
}

let aboutUpdateNodes: AboutUpdateNodes | null = null;

/**
 * Settings → About: version, update check and the one-click upgrade (design §4.7). The update
 * work itself lives in the main process; this section only renders the pushed state — the startup
 * check and the Settings nav badge both feed off the same stream.
 */
function renderAboutSection(): HTMLElement {
  const section = el('div');
  section.append(el('h2', undefined, 'About'));
  section.append(el('div', 'hint', 'Version and updates. The release feed is checked on startup and periodically '
    + '(about every 30 minutes) while the app runs. With “Download updates automatically” ticked, a newer release is '
    + 'fetched in the background (sha512-verified) and a non-blocking update card lets you restart whenever you are ready. '
    + 'A separately installed core-ai-cli is refreshed to the bundled engine version on the first start after an update.'));
  const grid = el('dl', 'settings-grid');
  const info = state.info;
  grid.append(el('dt', undefined, 'Version'));
  grid.append(el('dd', undefined, `v${info?.desktopVersion ?? '?'} (electron ${info?.electron ?? '?'}, node ${info?.node ?? '?'})`));
  grid.append(el('dt', undefined, 'Engine'));
  grid.append(el('dd', undefined, info?.engineVersion ? `core-ai-cli v${info.engineVersion}` : 'not bundled (development build)'));
  section.append(grid);

  const autoLabel = el('label', 'schedule-filter');
  const autoToggle = el('input') as HTMLInputElement;
  autoToggle.type = 'checkbox';
  autoToggle.disabled = true;
  autoToggle.onchange = async () => {
    autoToggle.disabled = true;
    try {
      const saved = await window.coreai.setSettings({ autoUpdate: autoToggle.checked });
      autoToggle.checked = saved?.autoUpdate !== false;
      toast(autoToggle.checked
        ? 'Updates download automatically — installing still asks first'
        : 'Automatic update download off');
    } finally {
      autoToggle.disabled = false;
    }
  };
  autoLabel.append(autoToggle, document.createTextNode('Download updates automatically, ask before installing'));
  section.append(autoLabel);
  void window.coreai.getSettings().then((settings) => {
    autoToggle.checked = settings?.autoUpdate !== false;
  }).catch(() => {
    autoToggle.checked = true;
  }).finally(() => {
    autoToggle.disabled = false;
  });

  const status = el('div', 'notice');
  const bar = el('div', 'update-bar');
  const fill = el('div', 'update-fill');
  bar.append(fill);
  bar.style.display = 'none';
  const actions = el('div', 'update-actions');
  const check = el('button', 'btn small', 'Check for updates') as HTMLButtonElement;
  const action = el('button', 'btn small primary', 'Install update') as HTMLButtonElement;
  action.style.display = 'none';
  const notes = el('button', 'linkish', 'Release notes') as HTMLButtonElement;
  notes.style.display = 'none';
  actions.append(check, action, notes);
  const pending = el('div', 'about-pending-notes');
  section.append(status, bar, pending, actions);
  section.append(el('h2', 'release-history-title', 'What’s new'), renderReleaseHistory(__CHANGELOG__, renderPlainMarkdown));

  const nodes: AboutUpdateNodes = { root: section, status, pending, bar, fill, check, action, notes };
  aboutUpdateNodes = nodes;

  check.onclick = async () => {
    try {
      const next = await window.coreai.updateCheck();
      if (next) applyUpdateState(next);
    } catch (error) {
      toast(`Update check failed: ${cleanIpcError(error)}`);
    }
  };
  action.onclick = async () => {
    const current = state.update;
    if (current?.installMode === 'manual') {
      if (current.releaseUrl) await window.coreai.openExternal(current.releaseUrl);
      return;
    }
    action.disabled = true;
    try {
      const next = current?.phase === 'downloaded'
        ? await window.coreai.updateInstall()
        : await window.coreai.updateDownload();
      if (next) applyUpdateState(next);
    } catch (error) {
      toast(current?.phase === 'downloaded'
        ? `Update install failed: ${cleanIpcError(error)}`
        : `Update download failed: ${cleanIpcError(error)}`);
    } finally {
      action.disabled = false;
    }
  };
  notes.onclick = () => {
    const url = state.update?.releaseUrl;
    if (url) void window.coreai.openExternal(url);
  };

  if (state.update) {
    paintUpdate(nodes, state.update);
  } else {
    void window.coreai.updateStatus().then((current) => {
      if (current) applyUpdateState(current);
    }).catch(() => undefined);
  }
  return section;
}

/** Stores the pushed state and repaints the About section, sidebar update pill, and non-blocking UpdateCard. */
function applyUpdateState(next: UpdateState): void {
  const hadPending = Boolean(updateUi?.hasPendingUpdate());
  state.update = next;
  if (aboutUpdateNodes && aboutUpdateNodes.root.isConnected) paintUpdate(aboutUpdateNodes, next);
  updateUi?.applyState(next);
  const hasPendingNow = Boolean(updateUi?.hasPendingUpdate());
  if (hadPending !== hasPendingNow) renderSidebarFooter();
}

function paintUpdateBadge(): void {
  settingsBadgeEl?.remove();
  settingsBadgeEl = null;
}

/** What the listed update brings; download progress repaints the section many times per second. */
function paintPendingNotes(host: HTMLElement, current: UpdateState): void {
  const listed = current.phase === 'available' || current.phase === 'downloading' || current.phase === 'downloaded';
  const releases = listed ? current.releaseNotes : [];
  const key = releases.map((release) => release.version).join(' ');
  if (host.dataset.versions === key) return;
  host.dataset.versions = key;
  host.replaceChildren(...(releases.length ? [renderReleaseNotes(releases, renderPlainMarkdown)] : []));
}

function paintUpdate(nodes: AboutUpdateNodes, current: UpdateState): void {
  paintPendingNotes(nodes.pending, current);
  const busy = current.phase === 'checking' || current.phase === 'downloading' || current.phase === 'installing';
  nodes.check.disabled = busy;
  nodes.check.textContent = current.phase === 'checking' ? 'Checking…' : 'Check for updates';
  nodes.action.style.display = 'none';
  nodes.notes.style.display = 'none';
  nodes.bar.style.display = 'none';
  nodes.status.className = 'notice';

  const latest = current.latestVersion ? `v${current.latestVersion}` : 'the new version';
  if (current.phase === 'idle') {
    nodes.status.textContent = 'Not checked yet.';
  } else if (current.phase === 'checking') {
    nodes.status.textContent = 'Checking for updates…';
  } else if (current.phase === 'up-to-date') {
    nodes.status.textContent = `Up to date — v${current.currentVersion} is the latest version.`;
  } else if (current.phase === 'available') {
    nodes.status.textContent = current.devMode
      ? `New version ${latest} available (current v${current.currentVersion}). This build runs from source — installs apply to packaged builds.`
      : `New version ${latest} available (current v${current.currentVersion}).`;
    nodes.action.style.display = '';
    nodes.action.textContent = current.installMode === 'manual' ? 'Open release page' : 'Download update';
    nodes.notes.style.display = '';
  } else if (current.phase === 'downloading') {
    const percent = current.total > 0 ? Math.floor((current.transferred / current.total) * 100) : 0;
    nodes.status.textContent = `Downloading ${latest}… ${percent}% (${fmtBytes(current.transferred)} / ${fmtBytes(current.total)})`;
    nodes.bar.style.display = '';
    nodes.fill.style.width = `${percent}%`;
  } else if (current.phase === 'downloaded') {
    nodes.status.textContent = `Update ${latest} downloaded and verified — not installed yet. “Install now” closes the app `
      + `and restarts it; agent sessions that are still running ${runningSessionsAfterUpdate()}.`;
    nodes.action.style.display = '';
    nodes.action.textContent = 'Install now';
    nodes.notes.style.display = '';
  } else if (current.phase === 'installing') {
    nodes.status.textContent = `Installing ${latest} — the app will restart automatically.`;
  } else if (current.phase === 'ready') {
    nodes.status.textContent = `Downloaded ${current.assetName ?? 'the update'} and opened it — drag core-ai-desktop to Applications to finish.`;
  } else {
    nodes.status.className = 'notice error';
    nodes.status.textContent = current.error ?? 'Update failed.';
  }
}

// ---------- content router ----------

let contentRenderToken = 0;
let pluginPageObserver: ResizeObserver | null = null;
let pluginPageBoundsFrame = 0;

interface PluginPageRow {
  pluginId: string;
  pluginName: string;
  page: { id: string; title: string; scope?: string };
}

/** Pages of active plugins that have the ui.pages grant; the main process re-checks the grant on open. */
function pluginPageRows(): PluginPageRow[] {
  const rows: PluginPageRow[] = [];
  for (const plugin of state.plugins) {
    if (plugin.status !== 'active' || !plugin.granted.includes('ui.pages')) continue;
    for (const page of plugin.contributions?.pages ?? []) {
      if (!page || typeof page.id !== 'string' || typeof page.title !== 'string') continue;
      rows.push({ pluginId: plugin.id, pluginName: plugin.name, page });
    }
  }
  return rows;
}

function disposePluginPageBounds(): void {
  pluginPageObserver?.disconnect();
  pluginPageObserver = null;
  if (pluginPageBoundsFrame) cancelAnimationFrame(pluginPageBoundsFrame);
  pluginPageBoundsFrame = 0;
}

function pluginPageBounds(host: HTMLElement): { x: number; y: number; width: number; height: number } {
  const rect = host.getBoundingClientRect();
  return {
    x: Math.round(rect.left),
    y: Math.round(rect.top),
    width: Math.max(1, Math.round(rect.width)),
    height: Math.max(1, Math.round(rect.height)),
  };
}

function schedulePluginPageBounds(): void {
  if (!state.pluginPage?.token) return;
  if (pluginPageBoundsFrame) cancelAnimationFrame(pluginPageBoundsFrame);
  pluginPageBoundsFrame = requestAnimationFrame(() => {
    pluginPageBoundsFrame = 0;
    const page = state.pluginPage;
    const host = document.getElementById('plugin-page-host');
    if (!page?.token || !host) return;
    void window.coreai.pluginPageSetBounds(page.token, pluginPageBounds(host));
  });
}

function observePluginPageBounds(host: HTMLElement): void {
  disposePluginPageBounds();
  pluginPageObserver = new ResizeObserver(() => schedulePluginPageBounds());
  pluginPageObserver.observe(host);
  schedulePluginPageBounds();
}

function dismissPluginPage(): void {
  const page = state.pluginPage;
  state.pluginPage = null;
  disposePluginPageBounds();
  if (page?.token) void window.coreai.pluginPageClose(page.token);
}

function runPluginSlot(action: PluginSlotAction): void {
  const slotAction = action.action;
  if (slotAction.kind === 'insertText') {
    insertComposerText(slotAction.text);
    return;
  }
  const plugin = state.plugins.find((candidate) => candidate.id === action.pluginId);
  const page = plugin?.contributions?.pages?.find((candidate) => candidate.id === slotAction.pageId);
  if (!page) {
    toast('Plugin page is not available');
    return;
  }
  void openPluginPage(action.pluginId, page.id, page.title);
}

async function openPluginPage(pluginId: string, pageId: string, title: string, artifactPath?: string): Promise<void> {
  if (!state.workspace) {
    toast('Choose a workspace before opening a plugin page');
    return;
  }
  dismissPluginPage();
  state.nav = 'plugins';
  state.pluginPage = { token: '', pluginId, pageId, title };
  renderSidebar();
  await renderContent();
  await new Promise<void>((resolve) => requestAnimationFrame(() => resolve()));
  const host = document.getElementById('plugin-page-host');
  if (!host) {
    dismissPluginPage();
    return;
  }
  const result = await window.coreai.pluginPageOpen({
    pluginId,
    pageId,
    workspace: state.workspace,
    bounds: pluginPageBounds(host),
    ...(artifactPath ? { artifactPath } : {}),
  });
  if (!result.ok) {
    const stillSame = state.pluginPage?.pluginId === pluginId && state.pluginPage?.pageId === pageId;
    toast(`Plugin page failed: ${result.message}`);
    if (stillSame) {
      dismissPluginPage();
      renderSidebar();
      await renderContent();
    }
    return;
  }
  if (state.pluginPage?.pluginId !== pluginId || state.pluginPage?.pageId !== pageId) {
    void window.coreai.pluginPageClose(result.token);
    return;
  }
  state.pluginPage.token = result.token;
  observePluginPageBounds(host);
}

function renderPluginPagePanel(): HTMLElement {
  const page = state.pluginPage as NonNullable<typeof state.pluginPage>;
  const root = el('div', 'panel plugin-page-panel');
  const header = el('div', 'plugin-page-header');
  header.append(el('h2', undefined, page.title));
  header.append(el('div', 'hint', 'Plugin page · isolated view'));
  root.append(header);
  const host = el('div', 'plugin-page-host');
  host.id = 'plugin-page-host';
  host.append(loadingLine('Loading plugin page…'));
  root.append(host);
  return root;
}

/**
 * Swaps the router's content, then re-syncs the browser view: the native view may only float
 * over a placeholder that is on screen, so leaving (or re-entering) the session page must take
 * effect immediately — a detached frame reports no rect, which hides the view.
 */
function mountContent(content: HTMLElement, node?: Node): void {
  document.getElementById('app')?.classList.toggle('settings-mode', state.nav === 'settings');
  updateUi?.setSuppressed(state.nav === 'settings' || surface.dockFullscreen || Boolean(state.pluginPage));
  if (!(state.nav === 'sessions' && state.sessionsTab === 'local')) {
    setDockFullscreen(false);
  }
  if (state.nav !== 'schedules') {
    for (const drawer of document.querySelectorAll('.schedule-drawer')) drawer.remove();
  }
  if (node) content.replaceChildren(node);
  else content.replaceChildren();
  recomputeSidebarLayout();
  scheduleBrowserBounds();
  if (state.pluginPage) schedulePluginPageBounds();
}

/**
 * Waits for a panel but keeps the click acknowledged: after a short grace period a titled shell is
 * mounted, then swapped for the real panel. Fast panels never show the shell, so there is no flicker.
 */
async function mountPanelWhenReady(content: HTMLElement, token: number, title: string, pending: Promise<HTMLElement>): Promise<void> {
  const timer = window.setTimeout(() => {
    if (token !== contentRenderToken) return;
    mountContent(content, loadingPanel(title));
  }, 150);
  try {
    const panel = await pending;
    if (token !== contentRenderToken) return;
    mountContent(content, panel);
  } catch (error) {
    if (token !== contentRenderToken) return;
    const panel = el('div', 'panel');
    panel.append(el('h1', undefined, title));
    panel.append(el('div', 'notice error', cleanIpcError(error)));
    mountContent(content, panel);
  } finally {
    window.clearTimeout(timer);
  }
}

const usageHost: UsageHost = {
  usageReport: (query) => window.coreai.usageReport(query),
  usageCloud: (range) => window.coreai.usageCloud(range),
  usageTools: (range) => window.coreai.usageTools(range),
  plansList: () => window.coreai.plansList(),
  plansRead: (id, force) => window.coreai.plansRead(id, force),
  projectName: (workspace) => projectDisplayName(workspace),
  openSession: (workspace, sessionId) => {
    void openWorkspaceSession(workspace, sessionId);
  },
  signIn: (onSuccess) => openLoginDialog(onSuccess),
};

async function renderContent(): Promise<void> {
  const token = ++contentRenderToken;
  renderApprovalNotice();
  const content = document.getElementById('content') as HTMLElement;
  const info = state.info ?? (await window.coreai.info());
  state.info = info;
  // Panels load asynchronously; a render the user already navigated away from must not win.
  if (token !== contentRenderToken) return;

  // The Server tab owns the content area: an active remote conversation, or a picker landing.
  if (state.nav === 'sessions' && state.sessionsTab === 'server') {
    document.getElementById('app')?.classList.remove('settings-mode');
    updateUi?.setSuppressed(false);
    dismissPluginPage();
    setDockFullscreen(false);
    for (const drawer of document.querySelectorAll('.schedule-drawer')) drawer.remove();
    if (remoteSessionActive()) mountRemoteContent(content);
    else mountRemoteHome(content);
    recomputeSidebarLayout();
    scheduleBrowserBounds();
    return;
  }

  if (!info.engineExists) {
    const empty = el('div', 'empty-state');
    empty.append(el('div', 'big', 'core-ai-desktop'));
    empty.append(el('div', 'notice error', `Engine not found: ${info.enginePath} — run .\\gradlew.bat :core-ai-cli:installDist first`));
    mountContent(content, empty);
    return;
  }

  if (!state.workspace) {
    dismissPluginPage();
    if (state.nav === 'sessions') {
      if (!chatView) buildChatView();
      mountContent(content, chatView as HTMLElement);
      composerCollapse?.syncWithFocus();
      updateChatHeader();
      showSessionView(ensureSessionView(state.sessionId));
      showBlankHint();
      return;
    }
    // Settings is desktop-side: About/updates, computer use and the background-scheduling toggle
    // must not wait for a workspace. The engine-scoped rows inside drop out on their own.
    if (state.nav === 'settings') {
      const panel = await renderSettingsPanel();
      if (token === contentRenderToken) mountContent(content, panel);
      return;
    }
    if (state.nav === 'plugins') {
      const panel = await renderPluginsPanel();
      if (token === contentRenderToken) mountContent(content, panel);
      return;
    }
    if (state.nav === 'usage') {
      await mountPanelWhenReady(content, token, PANEL_TITLES.usage, renderUsagePanel(usageHost));
      return;
    }
    // The other panels are engine-backed but not about one specific workspace (hub, skills,
    // memory, scheduled tasks): stand up the default workspace on first use instead
    // of asking the user to pick a folder — connect() re-renders this same panel against it.
    mountContent(content, loadingPanel(PANEL_TITLES[state.nav] ?? 'Loading'));
    await materializeDefaultWorkspace();
    return;
  }

  if (state.pluginPage && state.nav !== 'plugins') {
    dismissPluginPage();
  }
  if (state.pluginPage) {
    mountContent(content, renderPluginPagePanel());
    const host = document.getElementById('plugin-page-host');
    if (host) observePluginPageBounds(host);
    return;
  }

  if (state.nav === 'sessions') {
    if (!chatView) buildChatView();
    mountContent(content, chatView as HTMLElement);
    composerCollapse?.syncWithFocus();
    updateChatHeader();
    showSessionView(ensureSessionView(state.sessionId));
    showBlankHint();
    return;
  }
  let pending: Promise<HTMLElement>;
  if (state.nav === 'schedules') {
    pending = renderSchedulesPanel();
  } else if (state.nav === 'hub') {
    pending = renderHubPanel();
  } else if (state.nav === 'skills') {
    pending = renderSkillsPanel();
  } else if (state.nav === 'memory') {
    pending = renderMemoryPanel();
  } else if (state.nav === 'plugins') {
    pending = renderPluginsPanel();
  } else if (state.nav === 'usage') {
    pending = renderUsagePanel(usageHost);
  } else {
    pending = renderSettingsPanel();
  }
  await mountPanelWhenReady(content, token, PANEL_TITLES[state.nav] ?? 'Loading', pending);
}

function openAppCommandPalette(): void {
  closeSessionMenu();
  const items: CommandPaletteItem[] = [
    {
      id: 'act:new-local',
      group: 'Actions',
      label: 'New local chat',
      meta: state.workspace ? workspaceLabel(state.workspace) : 'default',
      keywords: 'create session conversation',
      action: () => {
        selectSessionsTab('local');
        void startNewConversation();
      },
    },
    {
      id: 'act:new-cloud',
      group: 'Actions',
      label: 'Chat with a cloud agent…',
      meta: 'Cloud',
      keywords: 'remote server agent',
      action: () => {
        selectSessionsTab('server');
        void startRemoteConversation();
      },
    },
    {
      id: 'act:switch-local',
      group: 'Actions',
      label: 'Switch to Local',
      meta: shortcutHint('1'),
      keywords: 'local workspace realm mode',
      action: () => selectSessionsTab('local'),
    },
    {
      id: 'act:switch-cloud',
      group: 'Actions',
      label: 'Switch to Cloud',
      meta: shortcutHint('2'),
      keywords: 'cloud remote server realm mode',
      action: () => selectSessionsTab('server'),
    },
    {
      id: 'act:open-browser',
      group: 'Actions',
      label: 'Open Browser panel',
      meta: 'Local',
      keywords: 'browser web cdp dock side panel',
      action: () => {
        selectSessionsTab('local');
        setRightDock('browser');
      },
    },
    {
      id: 'act:open-artifacts',
      group: 'Actions',
      label: 'Open Artifacts panel',
      meta: 'Local',
      keywords: 'artifacts files preview dock side panel',
      action: () => {
        selectSessionsTab('local');
        surface.artifactUnread = false;
        setRightDock('artifacts');
        void refreshArtifactBaseline();
      },
    },
    {
      id: 'act:notify-session',
      group: 'Actions',
      label: notifyEnabledForCurrentSession() ? 'Turn off completion notification' : 'Notify when finished…',
      meta: state.notifyTarget ? notifyTargetDisplayLabel(state.notifyTarget) : 'IM',
      keywords: 'bell alert completion notification channel',
      action: () => void toggleChatNotify(),
    },
    {
      id: 'act:frosted-glass',
      group: 'Actions',
      label: state.frostedGlass ? 'Turn off frosted glass' : 'Turn on frosted glass',
      meta: state.frostedGlass ? 'On' : 'Off',
      keywords: 'blur glass translucency appearance',
      action: async () => {
        const next = !state.frostedGlass;
        state.frostedGlass = next;
        applyFrostedGlassStyles();
        await window.coreai.setSettings({ frostedGlass: next }).catch(() => undefined);
        if (state.nav === 'settings') void renderContent();
        toast(next ? 'Frosted glass enabled' : 'Frosted glass disabled');
      },
    },
    {
      id: 'act:christmas',
      group: 'Actions',
      label: isChristmasEnabled() ? 'Turn off Christmas theme' : 'Turn on Christmas theme',
      meta: isChristmasEnabled() ? 'On' : 'Off',
      keywords: 'holiday snow santa xmas easter egg',
      action: async () => {
        const next = !isChristmasEnabled();
        await setChristmasTheme(next, (patch) => window.coreai.setSettings(patch));
        renderSidebarFooter();
        if (state.nav === 'settings') void renderContent();
        toast(next ? 'Christmas theme enabled' : 'Christmas theme disabled');
      },
    },
    ...PANEL_TOOLS.map((spec): CommandPaletteItem => ({
      id: `act:panel-${spec.tool}`,
      group: 'Actions',
      label: `Toggle ${spec.label} panel`,
      meta: toolShortcut(spec, isMacPlatform()),
      keywords: spec.keywords,
      action: () => togglePanelTool(spec.tool),
    })),
    {
      id: 'act:sidebar',
      group: 'Actions',
      label: 'Toggle sidebar',
      meta: shortcutHint('B'),
      action: () => setSidebarCollapsed(!state.sidebarCollapsed, { manual: true }),
    },
    {
      id: 'act:settings',
      group: 'Actions',
      label: 'Open Settings',
      meta: shortcutHint(','),
      action: () => openSettingsView(),
    },
    {
      id: 'act:whats-new',
      group: 'Actions',
      label: 'What’s new',
      meta: state.info ? `v${state.info.desktopVersion}` : undefined,
      keywords: 'changelog release notes update version whats',
      action: () => openSettingsView('about'),
    },
  ];

  if (canShowTrajectory() && state.sessionsTab === 'local') {
    const next: ChatTab = surfaces.get(state.sessionId).tab === 'trajectory' ? 'chat' : 'trajectory';
    items.push({
      id: 'act:trajectory',
      group: 'Actions',
      label: next === 'trajectory' ? 'Show trajectory' : 'Back to chat',
      meta: state.sessionTitle || undefined,
      keywords: 'trace trajectory steps timeline tool calls debug',
      action: async () => {
        setDockFullscreen(false);
        setChatTab(next);
        await showConversationView();
      },
    });
  }

  for (const navItem of NAV) {
    if (navItem.key === 'sessions' || navItem.key === 'settings') continue;
    items.push({
      id: `nav:${navItem.key}`,
      group: 'Library · Local',
      label: navItem.label,
      keywords: navItem.keywords,
      action: () => {
        dismissPluginPage();
        state.nav = navItem.key;
        renderSidebar();
        void renderContent();
      },
    });
  }

  for (const session of listedSessions().slice(0, 12)) {
    items.push({
      id: `loc:${session.sessionId}`,
      group: 'Local sessions',
      label: session.title || session.sessionId,
      meta: 'Local',
      action: () => {
        selectSessionsTab('local');
        void openSession(session.sessionId);
      },
    });
  }

  const remote = getCachedRemoteSessions();
  for (const row of remote.sessions.slice(0, 12)) {
    items.push({
      id: `cld:${row.id}`,
      group: 'Cloud conversations',
      label: row.title || row.agentName || row.id,
      meta: row.agentName || 'Cloud',
      action: () => openRemoteConversation(remote.serverUrl, row.id, row.agentName, row.title),
    });
  }

  for (const spec of STUDIO_THEMES) {
    items.push({
      id: `theme:${spec.id}`,
      group: 'Studio themes',
      label: `Theme · ${spec.name}`,
      meta: spec.mode === 'light' ? 'Light' : 'Dark',
      keywords: `${spec.subtitle} appearance color`,
      action: async () => {
        await selectStudioTheme(spec.id as ThemeId, (patch) => window.coreai.setSettings(patch));
        state.colorScheme = spec.mode;
        if (state.nav === 'settings') void renderContent();
        toast(`Theme: ${spec.name}`);
      },
    });
  }

  openCommandPalette(items, {
    onOpen: () => hideBrowserView(),
    onClose: () => scheduleBrowserBounds(),
  });
}

function setupGlobalShortcuts(): void {
  const hasBlockingModal = (): boolean => Boolean(document.querySelector('.overlay, .remote-picker-overlay, .attachment-lightbox'));
  const hasOpenFloatingMenu = (): boolean => Boolean(
    profileMenu || connectionPopover || libraryMenu
    || document.querySelector('.session-menu, .composer-menu, .chat-context-menu, .image-context-menu'),
  );
  document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && !event.metaKey && !event.ctrlKey && !event.altKey) {
      if (event.defaultPrevented || event.isComposing) return;
      if (state.nav === 'settings' && !hasBlockingModal() && !isCommandPaletteOpen() && !hasOpenFloatingMenu()) {
        const tag = (document.activeElement as HTMLElement | null)?.tagName ?? '';
        if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
        event.preventDefault();
        state.nav = lastNonSettingsNav === 'settings' ? 'sessions' : lastNonSettingsNav;
        renderSidebar();
        void renderContent();
      } else if (updateUi?.isCardOpen() && !hasBlockingModal() && !isCommandPaletteOpen() && !hasOpenFloatingMenu()) {
        const activeEl = document.activeElement as HTMLElement | null;
        if (activeEl && (activeEl.tagName === 'INPUT' || activeEl.tagName === 'SELECT')) return;
        event.preventDefault();
        updateUi.closeCard();
      }
      return;
    }
    const inTerminal = event.target instanceof Element && event.target.closest('.terminal-pane') !== null;
    if (!isAppChord(event, isMacPlatform(), inTerminal)) return;
    const key = event.key.toLowerCase();
    const tool = matchPanelTool(event);
    if (tool) {
      event.preventDefault();
      if (hasBlockingModal() || event.repeat) return;
      closeCommandPalette();
      void togglePanelTool(tool);
      return;
    }
    if (key === 'k') {
      event.preventDefault();
      if (isCommandPaletteOpen()) closeCommandPalette();
      else openAppCommandPalette();
    } else if (!event.altKey && !event.shiftKey && event.code === 'Digit1') {
      if (hasBlockingModal()) return;
      event.preventDefault();
      closeCommandPalette();
      selectSessionsTab('local');
    } else if (!event.altKey && !event.shiftKey && event.code === 'Digit2') {
      if (hasBlockingModal()) return;
      event.preventDefault();
      closeCommandPalette();
      selectSessionsTab('server');
    } else if (key === 'n') {
      if (hasBlockingModal()) return;
      event.preventDefault();
      closeCommandPalette();
      if (state.sessionsTab === 'server') void startRemoteConversation();
      else {
        selectSessionsTab('local');
        void startNewConversation();
      }
    } else if (key === 'b') {
      event.preventDefault();
      setSidebarCollapsed(!state.sidebarCollapsed, { manual: true });
    } else if (event.key === '.') {
      if (state.nav !== 'sessions') return;
      if (state.sessionsTab === 'server') {
        event.preventDefault();
        void cancelActiveRemoteTurn();
      } else if (state.status === 'running' && state.sessionId) {
        event.preventDefault();
        void call('session/cancel', { sessionId: state.sessionId });
      }
    } else if (event.key === ',') {
      event.preventDefault();
      closeCommandPalette();
      openSettingsView();
    }
  });
}

// ---------- bootstrap ----------

async function bootstrap(): Promise<void> {
  initThemeRuntime();
  initChristmasRuntime();
  onChristmasChange(() => {
    syncSendButton();
  });
  updateUi = createUpdateUi({
    onDownload: () => window.coreai.updateDownload(),
    onInstall: () => window.coreai.updateInstall(),
    onRetryCheck: () => window.coreai.updateCheck(),
    onOpenRelease: (url) => { void window.coreai.openExternal(url); },
    getRunningSessions: async () => {
      try {
        const mainCount = await window.coreai.updateRunningSessions();
        if (typeof mainCount === 'number' && mainCount > 0) return mainCount;
      } catch {
        // fall through to renderer view count
      }
      let localRunning = 0;
      for (const v of views.values()) {
        if (v.status === 'running') localRunning += 1;
      }
      return localRunning;
    },
    sessionsContinue: () => continueInterrupted,
    onToast: (text, kind) => toast(text, kind),
    renderMarkdown: renderPlainMarkdown,
    onNotesSeen: () => { void window.coreai.updateNotesSeen(); },
    onOpenHistory: () => openSettingsView('about'),
    onRevealSurface: () => {
      if (state.pluginPage) {
        dismissPluginPage();
        renderSidebar();
        void renderContent();
      } else if (surface.dockFullscreen) {
        setDockFullscreen(false);
      } else if (state.nav === 'settings') {
        state.nav = lastNonSettingsNav === 'settings' ? 'sessions' : lastNonSettingsNav;
        renderSidebar();
        void renderContent();
      }
    },
  });
  window.addEventListener('resize', () => recomputeSidebarLayout());
  recomputeSidebarLayout();
  const savedSidebarWidth = localStorage.getItem('coreai.sidebarWidth');
  const parsedSidebarWidth = savedSidebarWidth ? Number.parseInt(savedSidebarWidth, 10) : NaN;
  if (Number.isFinite(parsedSidebarWidth)) {
    const clamped = Math.max(228, Math.min(360, parsedSidebarWidth));
    document.documentElement.style.setProperty('--sidebar-width', `${clamped}px`);
  }
  const savedDockWidth = localStorage.getItem('coreai.dockWidth');
  if (savedDockWidth) document.documentElement.style.setProperty('--dock-width', savedDockWidth);
  setupGlobalShortcuts();
  configureRemoteChat({
    requestRenderContent: () => void renderContent(),
    requestRenderSidebar: () => renderSidebar(),
    openSignIn: (onSuccess) => openLoginDialog(onSuccess),
    selectSessionsTab: (tab) => {
      dismissPluginPage();
      state.nav = 'sessions';
      state.sessionsTab = tab;
      localStorage.setItem(SESSIONS_TAB_KEY, tab);
      renderSidebar();
    },
    toast: (text, kind) => toast(text, kind),
    isPinnedRemote: (sessionId) => isPinnedSession('cloud', sessionId),
    togglePinRemote: (row) => togglePinSession({
      kind: 'cloud',
      id: row.sessionId,
      title: row.title,
      serverUrl: row.serverUrl,
      agentName: row.agentName,
    }),
    createTranscript: (sessionId, agentName) => {
      // The remote conversation is a normal transcript view (same streaming, chips, reasoning,
      // tools and history renderer); only its event source and composer differ.
      const view = createSessionView(`remote:${sessionId}`, 'remote', agentName);
      view.transcript.classList.add('remote-transcript');
      return {
        root: view.root,
        renderHistory: (messages, before) => renderRemoteHistory(view, messages, before),
        applyEvent: (event) => applySessionEvent(view, event),
        beginTurn: () => {
          if (view.streaming) return;
          stopTurnClock(view);
          view.turnClock = { startedAt: Date.now(), tick: null, chip: null, waitingMs: 0 };
          ensureStreaming(view);
        },
        scrollToBottom: (force = false) => scrollTranscript(view, force),
        dispose: () => disposeSessionView(view),
      };
    },
  });
  window.coreai.onRemotePush(handleRemotePush);
  window.coreai.onUsageChanged(refreshUsagePanel);
  window.coreai.onUsageToolsUpdated(refreshToolUsage);
  // The startup update check can settle while this bootstrap is still loading panels: subscribe
  // first, then pull a snapshot (covers a check that finished before this window subscribed).
  window.coreai.onUpdateState((next: UpdateState) => {
    if (next) applyUpdateState(next);
  });
  void window.coreai.updateStatus().then((current) => {
    if (current) applyUpdateState(current);
  }).catch(() => undefined);
  state.info = await window.coreai.info();
  document.documentElement.classList.toggle('os-mac', state.info?.platform === 'darwin');
  document.documentElement.classList.toggle('os-win', state.info?.platform !== 'darwin');
  const settings = await window.coreai.getSettings();
  updateUi.announce(unseenReleases(__CHANGELOG__, settings?.releaseNotesSeenVersion, state.info.desktopVersion));
  state.info.backgroundScheduling = settings?.backgroundScheduling === true;
  state.approvalPolicy = settings?.approvalPolicy ?? 'ask';
  state.workspaces = settings?.workspaces ?? [];
  state.notifyTarget = normalizeNotifyTargetView(settings?.notifyTarget);
  state.notifySessions = normalizeNotifySessionsMap(settings?.notifySessions);
  state.capabilities = state.workspace ? await window.coreai.engineCapabilities(state.workspace).catch(() => []) : [];
  state.colorScheme = normalizeColorScheme(settings?.colorScheme);
  syncThemeFromSettings(settings);
  syncChatBackgroundFromSettings(settings);
  syncChristmasFromSettings(settings);
  await loadPlugins();
  window.coreai.onPluginsChanged(() => {
    void loadPlugins().then(() => {
      // Grant changes close the native page view in main; the renderer must drop its stale page state.
      if (state.pluginPage) dismissPluginPage();
      renderComposerControls();
      if (state.nav === 'settings' || state.nav === 'plugins') void renderContent();
    });
  });
  try {
    state.auth = await window.coreai.authStatus();
  } catch {
    state.auth = null;
  }
  await refreshProviderState();
  await loadSummaries();
  renderSidebar();
  renderComposerControls();

  window.coreai.providers.onChanged((payload) => {
    void (async () => {
      if (payload?.reason?.startsWith('auth:')) {
        await refreshAuth();
      }
      const previousDefault = newChatConnection();
      await refreshProviderState(previousDefault);
      if (state.nav === 'settings') void renderContent();
      if (payload?.reason === 'reloaded') {
        toast('Provider changes applied — engine reloaded');
      }
      // The provider store is already authoritative while the engine reloads; refreshing the
      // engine model state keeps the composer and the session capsule on the same connection.
      await refreshModelState();
    })();
  });

  window.addEventListener('coreai-dismiss-menus', () => closeChatBackgroundMenu());

  document.addEventListener('click', (event) => {
    const target = event.target;
    if (!(target instanceof HTMLImageElement)) return;
    if (!target.closest('.rich-card-image')) return;
    openImageLightbox({
      src: target.currentSrc || target.src,
      name: target.alt || 'image',
      imgEl: target,
    }, imageViewerCallbacks(false));
  });

  document.addEventListener('contextmenu', (event) => {
    const target = event.target;
    if (target instanceof HTMLImageElement && target.closest('.transcript, .composer, .attachment-lightbox, .artifact-panel, .files-pane, .rich-card, .remote-transcript')) {
      event.preventDefault();
      const relativePath = target.dataset.artifactPath || null;
      const asset: ImageAsset = {
        src: target.currentSrc || target.src,
        name: target.dataset.imageName || target.alt || (relativePath ? baseName(relativePath) : 'image'),
        size: Number(target.dataset.imageSize || 0) || undefined,
        workspace: relativePath ? state.workspace : null,
        relativePath,
        imgEl: target,
      };
      const inLightbox = Boolean(target.closest('.attachment-lightbox'));
      const callbacks = imageViewerCallbacks(Boolean(relativePath));
      openImageContextMenu({
        x: event.clientX,
        y: event.clientY,
        asset,
        callbacks,
        inLightbox,
        onExpand: inLightbox ? undefined : () => openImageLightbox(asset, callbacks),
      });
      return;
    }
    if (!isChatBackgroundContextTarget(event.target)) return;
    event.preventDefault();
    openChatBackgroundMenu(event.clientX, event.clientY);
  });

  window.addEventListener('focus', () => {
    flushLiveRenders();
    void refreshAuth();
    // Coming back from Explorer after deleting an artifact should drop it from an open panel.
    if (surface.dock === 'artifacts') void refreshArtifactBaseline();
    panelDock?.onFocus();
  });
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) flushLiveRenders();
  });
  window.addEventListener('coreai-nav-go', (event) => {
    const nav = (event as CustomEvent<string>).detail;
    if (nav !== 'sessions' && nav !== 'schedules') return;
    dismissPluginPage();
    setDockFullscreen(false);
    state.nav = nav;
    renderSidebar();
    void renderContent();
  });

  window.addEventListener('resize', () => {
    scheduleBrowserBounds();
  });

  void window.coreai.getSettings().then((saved) => {
    continueInterrupted = saved?.continueInterrupted !== false;
    chatLinkTarget = normalizeLinkTarget(saved?.chatLinkTarget);
  }).catch(() => undefined);
  const showApprovals = (approvals: WaitingApproval[]): void => {
    waitingApprovals = approvals;
    renderApprovalNotice();
    for (const view of views.values()) renderApprovalBar(view);
  };
  window.coreai.onApprovalsWaiting(showApprovals);
  void window.coreai.approvalsWaiting().then(showApprovals).catch(() => undefined);
  window.coreai.onApprovalFocus((payload) => {
    if (!payload) return;
    if (!waitingApprovals.some((approval) => approval.id === payload.approvalId)) return;
    dismissPluginPage();
    setDockFullscreen(false);
    state.nav = 'sessions';
    renderSidebar();
    void openWorkspaceSession(payload.workspace, payload.sessionId);
  });
  window.coreai.onRunsResumed((report) => showResumeReport(report));
  void window.coreai.runsLastResumed().then((report) => showResumeReport(report)).catch(() => undefined);

  window.coreai.onEvent((payload: any) => {
    if (!payload) return;
    if (payload.method === 'schedule/changed' || payload.method === 'schedule/fired') {
      if (state.nav === 'schedules') void renderContent();
      if (payload.method === 'schedule/fired') {
        const taskName = String(payload.params?.name ?? 'Scheduled task');
        toast(`${taskName} ${String(payload.params?.status ?? 'fired')}`);
      }
      return;
    }
    if (!sameWorkspacePath(payload.workspace, state.workspace)) return;
    if (payload.method === 'session/event') {
      handleSessionEvent(payload.params?.event);
    } else if (payload.method === 'session/record') {
      handleSessionRecord(payload.params);
    } else if (payload.method === 'engine/ready') {
      // A fresh engine process serves no live turns — every turn the old one was running died.
      finalizeTurnsForEngineRestart();
      tracePane?.onEngineReplaced();
      panelDock?.onEngineReplaced();
      // Artifact events are live-only: reload the baseline against the restarted engine.
      state.artifacts = [];
      sessionArtifacts.clear();
      void refreshArtifactBase();
      void refreshArtifactBaseline();
    }
  });

  window.coreai.onSessionUnarchived((payload) => {
    void loadSummaries().then(() => {
      if (sameWorkspacePath(payload?.workspace, state.workspace)) void refreshSessionList();
    });
  });
  window.coreai.onChannelSession((payload) => {
    if (!payload || !sameWorkspacePath(payload.workspace, state.workspace)) return;
    // The bridge persists a session only after its first turn; keep its row visible meanwhile.
    if (payload.kind === 'created' && payload.sessionId && !state.sessions.some((row) => row.sessionId === payload.sessionId)) {
      state.pendingSessionIds.add(payload.sessionId);
      state.sessions = [{
        sessionId: payload.sessionId,
        title: payload.title,
        status: 'running',
        updatedAt: new Date().toISOString(),
      }, ...state.sessions];
      renderSessionItems();
    }
    void refreshSessionList();
    if (payload.kind === 'replied') toast(`${payload.title} · replied`);
  });

  window.coreai.onBrowserState((status: BrowserStatus) => {
    applyBrowserStatus(status);
  });
  window.coreai.onNotificationDelivery((result) => {
    if (result && result.ok === false) toast(`Notification failed: ${result.error ?? 'unknown error'}`, 'error');
  });
  window.coreai.onOpenSession((payload) => {
    if (!payload || typeof payload.workspace !== 'string' || !payload.workspace
      || typeof payload.sessionId !== 'string' || !payload.sessionId) return;
    dismissPluginPage();
    setDockFullscreen(false);
    if (isCommandPaletteOpen()) closeCommandPalette();
    void openWorkspaceSession(payload.workspace, payload.sessionId);
  });
  window.coreai.onEngineReloaded((payload) => {
    if (payload?.workspace && state.workspace && !sameWorkspacePath(payload.workspace, state.workspace)) return;
    if (state.workspace) {
      void window.coreai.workspaceTrust(state.workspace).then((trust) => {
        state.workspaceTrust = trust;
        renderWorkspaceTrust();
      }).catch(() => undefined);
    }
    const sessionId = state.sessionId;
    if (sessionId) {
      void call('session/resume', { sessionId }).then((resumed) => {
        if (!resumed) toast('Session was not saved before the engine reload; send again to start a new session', 'error');
      });
    }
    void refreshModelState();
  });
  void window.coreai.browserStatus().then((status) => {
    applyBrowserStatus(status);
    // A browser already running when the window loaded (the dev autostart flag) opens its pane.
    if (status?.running && surface.dock === 'none' && state.nav === 'sessions') {
      setRightDock('browser');
    }
  }).catch(() => undefined);

  if (!state.info?.engineExists) {
    await renderContent();
    return;
  }
  state.defaultExists = Boolean(state.info?.defaultExists);
  const startup = state.info?.startupWorkspace as string | null;
  if (startup) {
    await connect(startup);
  } else {
    await enterDefaultMode();
  }
}

void bootstrap();
