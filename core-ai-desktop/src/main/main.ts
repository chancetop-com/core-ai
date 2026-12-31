// Electron main: window + IPC + engine supervision. Agent work (loops, file IO, compression)
// stays in the engine child process; this process only routes.
import { app, autoUpdater, BrowserWindow, clipboard, ClipboardItem as ElectronClipboardItem, dialog, ipcMain, Menu, nativeImage, net, nativeTheme, Notification, powerSaveBlocker, protocol, screen, session, shell, Tray, utilityProcess } from 'electron';
import QRCode from 'qrcode';
import { spawn, spawnSync } from 'node:child_process';
import http from 'node:http';
import https from 'node:https';
import { createHash } from 'node:crypto';
import { copyFileSync, existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { checkAttachments, removeStaged, stageAttachments, stageBuffers, type StagedAttachment, type StagedBufferInput } from './attachments/AttachmentStager';
import { artifactBase, registerArtifactProtocol } from './artifacts/ArtifactProtocol';
import { decodeImageDataUrl, defaultSaveName, saveDialogFiltersFor } from './artifacts/imageActions';
import { chooseChatBackgroundFile, registerChatBackgroundProtocol } from './chat/ChatBackground';
import { removeChatBackground, stageChatBackground } from './chat/chatBackgroundStore';
import { PluginPageHost, PluginPageError } from './plugins/PluginPageHost';
import { runPluginTerminal } from './plugins/pluginTerminal';
import { isChatBackgroundFile, migrateChatBackgroundDefaults, normalizeChatBackgroundOpacity, normalizeChatMessageOpacity } from '../shared/chatBackground';
import { PRIVILEGED_SCHEMES } from '../shared/protocolSchemes';
import { normalizeLinkTarget, type LinkTarget } from '../shared/linkTarget';
import {
  type AuthServerEntry,
  type AuthStatus,
  activeAuthEntry,
  authServersOf,
  authStatusOf,
  loadAuthEntries,
  withActive,
  withInsecure,
  withSavedEntry,
  without,
  writeAuthEntries,
} from './auth/AuthStore';
import { waitForBrowserCallback } from './auth/LoginCallback';
import { BrowserManager } from './browser/BrowserManager';
import { ChannelBridge, type ChannelBridgeState } from './channels/ChannelBridge';
import { type ChannelBinding, resolveBinding, resolveBindingWorkspace } from './channels/Bindings';
import { channelsFromStatus, createOcgPort, type OcgChannel, OcgHttpPort } from './channels/OcgClient';
import { ensureOcgSendSecret } from './channels/OcgConfig';
import { routeChannelToDesktop } from './channels/OcgRouting';
import { ocgAck, ocgReply, ocgSend, ocgTargets, ocgWait, type OcgInboundMessage } from './channels/OcgCli';
import { OriginStore } from './channels/OriginStore';
import { SubscriptionError, SubscriptionService } from './observations/SubscriptionService';
import { WatchStore } from './observations/WatchStore';
import { CuaManager } from './computer/CuaManager';
import { RemoteConversationClient, type RemoteAttachment } from './remote/RemoteConversationClient';
import { HomeDataClient, HomeDataError } from './home/HomeDataClient';
import { runCli } from './plans/cliSession';
import { PLAN_READERS } from './plans/planReaders';
import { PlanQuotaService } from './plans/PlanQuotaService';
import { ToolUsageClient, type WorkerHandle } from './toolUsage/ToolUsageClient';
import { UsageStore } from './usage/UsageStore';
import { UsageTracker } from './usage/UsageTracker';
import type { ToolUsageReport } from '../shared/toolUsage';
import { cloudWindow, fillCloudDays, normalizeRange, rangeStart, type CloudUsage, type UsageEnvelope, type UsageQuery, type UsageReport } from '../shared/usage';
import { CompletionNotifier, isNotifySessionEnabled, normalizeNotifySessions, normalizeNotifyTarget, notifyHandshakeText, withNotifySession, type NotifyTarget } from './notifications/CompletionNotifier';
import { SystemNotifier } from './notifications/SystemNotifier';
import { ApprovalNotifier } from './notifications/ApprovalNotifier';
import { probeModels } from './providers/ProviderProbe';
import {
  blankStore,
  deleteProfile,
  effectiveDefaultConnection,
  extractHost,
  fallbackConnection,
  loadProviderStore,
  newChatAgentAfter,
  providersFile,
  renameProfile,
  resolveProfile,
  runsOwnAgent,
  saveProviderStore,
  setConnectionModel,
  setDefaultConnection,
  storeView,
  toProfileView,
  upsertProfile,
  type ProviderDraft,
} from './providers/ProviderStore';
import { BuiltinSkills } from './skills/BuiltinSkills';
import { browserUseStatus, installBrowserUse, installOcg, isNewerVersion, latestCuaVersion, ocgStatus, resolveExecutable, runOcg, runtimeSearchDirs, withExecutableOnPath } from './skills/RuntimeTools';
import { EngineSupervisor, normalizeWorkspaceKey } from './engine/EngineSupervisor';
import { McpLogRedactor } from './mcp/mcpSanitizer';
import { McpService } from './mcp/mcpService';
import { McpStore } from './mcp/mcpStore';
import { previewImports } from './mcp/mcpImport';
import { RpcCallError } from './engine/RpcClient';
import { PluginHost } from './plugins/PluginHost';
import { WorkspaceTrustStore } from './plugins/workspaceTrust';
import { downloadRegistryPlugin, getRegistryPlugin } from './plugins/registryClient';
import type { PluginView } from '../shared/pluginManifest';
import { WaitingApprovals, type OpenStateApproval, type WaitingApproval } from './sessions/WaitingApprovals';
import { RunLedger } from './sessions/RunLedger';
import { RunResumer } from './sessions/RunResumer';
import { ScheduleWaker, scheduledWorkspaces } from './schedule/ScheduleWaker';
import { ArchivedSessions, type ArchivedSession } from './sessions/ArchivedSessions';
import { listProjects, normalizeProjects, openProject, pinProject, removeProject, restoreProject, sameWorkspace, type ProjectSettings } from './sessions/ProjectList';
import { listWorkspaceSessions, readFirstUserTextFromLlmLog, sessionExistsInDir, sessionsDirOf } from './sessions/sessionDirs';
import { readEngineManifest, standaloneCliTargets, syncStandaloneClis } from './update/CliUpdate';
import { installArgs, UpdateService } from './update/UpdateService';
import { isMacAppSignedForAutoUpdate, stageAndQuitWithSquirrel } from './update/MacAutoUpdate';
import { WindowParker } from './window/WindowParker';
import { PanelIpc } from './panels/panelIpc';
import { Antigravity } from './antigravity/Antigravity';
import { startAgySignIn } from './antigravity/agySignIn';
import { ChatGptPlan } from './chatgpt/ChatGptPlan';
import { httpProxyOf, loopbackOverride } from './chatgpt/endpoints';
import {
  isThemeId,
  normalizeDarkThemeId,
  normalizeLightThemeId,
  resolveEffectiveTheme,
  themeById,
} from '../shared/themes';

for (const stream of [process.stdout, process.stderr]) stream.on('error', () => undefined);
for (const method of ['log', 'info', 'warn', 'error'] as const) {
  const original = console[method].bind(console);
  console[method] = (...args: unknown[]) => { try { original(...args); } catch { /* closed console pipe */ } };
}

interface WindowBounds { x: number; y: number; width: number; height: number }
interface DesktopSettings {
  lastWorkspace?: string;
  approvalPolicy?: string;
  workspaces?: string[];
  /** Connection of an agent that new chats start with, see newChatConnection. Unset: the default everything uses. */
  newChatAgent?: string;
  /** Projects kept at the top of the sidebar however long ago they were opened. */
  pinnedWorkspaces?: string[];
  colorScheme?: string;
  theme?: string;
  lastLightTheme?: string;
  lastDarkTheme?: string;
  windowBounds?: WindowBounds;
  windowMaximized?: boolean;
  computerUse?: boolean;
  browserSkillEnabled?: boolean;
  channelsSkillEnabled?: boolean;
  /** P0: route incoming IM messages from the local OCG mailbox into desktop sessions. */
  channelsBridgeEnabled?: boolean;
  /** IM bindings: channel/account/peer -> workspace. */
  channelBindings?: ChannelBinding[];
  /** Local OCG target for session-completion notifications. */
  notifyTarget?: NotifyTarget | null;
  /** Per-session notification switches, key = "<workspace>::<sessionId>". */
  notifySessions?: Record<string, boolean>;
  /** Show OS-native notifications when a turn finishes while the window is not active (default on). */
  systemNotifications?: boolean;
  backgroundScheduling?: boolean;
  /** Expose the session's local tools to skill scripts through the engine's loopback SDK broker. */
  sdkBrokerEnabled?: boolean;
  /** Start the installed app when the user signs in (default on). The window still closes to tray. */
  launchAtLogin?: boolean;
  /** Download a newer release in the background; installing still asks first (default on). */
  autoUpdate?: boolean;
  /** Continue sessions that were still working when the app or their engine stopped (default on). */
  continueInterrupted?: boolean;
  /** Where links in local chats open: the side panel's browser (default) or the system's default browser. */
  chatLinkTarget?: LinkTarget;
  /** Copied chat background image file name under {userData}/chat-background. */
  chatBackgroundImage?: string;
  /** Original background image file name, shown in Settings. */
  chatBackgroundName?: string;
  /** Chat background image opacity, 0-100 (default 60). */
  chatBackgroundOpacity?: number;
  /** Message bubble opacity over the background image, 0-100 (default 80). */
  chatMessageOpacity?: number;
  /** Enable translucent frosted-glass blur on headers, menus, command palette, and wallpaper cards (default true). */
  frostedGlass?: boolean;
  /** Seasonal Christmas theme preference: 'auto' (Dec 15 – Jan 3), 'on', or 'off'. */
  christmasTheme?: string;
  /** Version stamp of the chat background default values a settings file has been migrated to. */
  chatBackgroundDefaultsVersion?: number;
  /** Bundled engine version whose standalone CLI copies this install has already refreshed. */
  cliSyncedEngineVersion?: string;
  /** Newest version whose release notes the user has dismissed, or the version that was installed first. */
  releaseNotesSeenVersion?: string;
}
interface CallEnvelope { ok: boolean; result?: unknown; error?: { code: number; message: string; data?: Record<string, unknown> } }
interface WorkspaceRecentSession { sessionId: string; title: string | null; updatedAt: number }
/** Counts and lists leave archived sessions out; those come on their own. */
interface WorkspaceSessionSummary {
  path: string;
  count: number;
  latestSessionId: string | null;
  latestTitle: string | null;
  latestUpdatedAt: number;
  recentSessions?: WorkspaceRecentSession[];
  archivedSessions: ArchivedSession[];
}
interface ProjectSummary extends WorkspaceSessionSummary {
  pinned: boolean;
  /** What goes on in the project whether or not it is listed: scheduled tasks that are on, and channels routed to it. */
  scheduledTasks: number;
  channels: string[];
}
type ActionResult = { ok: true } | { ok: false; error: string };
declare const __APP_VERSION__: string;

const clientVersion = __APP_VERSION__;
let mainWindow: BrowserWindow | null = null;
const windowParker = new WindowParker();
let supervisor: EngineSupervisor | null = null;
let pluginHost: PluginHost | null = null;
let pluginPageHost: PluginPageHost | null = null;
let workspaceTrustStore: WorkspaceTrustStore | null = null;
let mcpService: McpService | null = null;
const mcpRedactor = new McpLogRedactor();
let browserManager: BrowserManager | null = null;
let cuaManager: CuaManager | null = null;
let builtinSkills: BuiltinSkills | null = null;
let updateService: UpdateService | null = null;
let scheduleWaker: ScheduleWaker | null = null;
let channelBridge: ChannelBridge | null = null;
let completionNotifier: CompletionNotifier | null = null;
let systemNotifier: SystemNotifier | null = null;
/** Shown OS notifications stay referenced until they close, so their click handler is never collected. */
const shownSystemNotifications = new Set<Notification>();
let originStore: OriginStore | null = null;
let watchStore: WatchStore | null = null;
let usageTracker: UsageTracker | null = null;
const toolUsage = new ToolUsageClient(startToolUsageWorker, () => send('usage:tools-updated', {}));
const planQuotas = new PlanQuotaService({ readers: PLAN_READERS, resolve: resolveExecutable, run: runCli });
let subscriptionService: SubscriptionService | null = null;
let runResumer: RunResumer | null = null;
let remoteConversations: RemoteConversationClient | null = null;
let homeData: HomeDataClient | null = null;
let ocgAdmin: OcgHttpPort | null = null;
let channelKeepAwakeId: number | null = null;
let tray: Tray | null = null;
let settings: DesktopSettings = {};
let archivedSessions: ArchivedSessions | null = null;
/** The project list as it was before each removal of this run, so that a removal can be undone. */
const beforeRemoval = new Map<string, ProjectSettings>();
/** Restored in this run: listed even when they are older than the ones a project that is not open shows. */
const restoredSessions = new Set<string>();
let quitting = false;
/** Teardown before an update is handed over: 'running' until every service and engine has stopped. */
let updateTeardown: 'none' | 'running' | 'done' = 'none';
// Direct-provider edits reload engines that are idle; engines with a running turn are marked and
// reloaded only after their last turn terminates. Tracking lives here, not in the renderer: a
// background workspace or a channel/schedule turn must not be killed by a Settings save.
const providerRunningSessions = new Map<string, Set<string>>();
const providerPendingReload = new Set<string>();
const providerReloadInFlight = new Set<string>();
app.commandLine.appendSwitch('disable-backgrounding-occluded-windows');
app.commandLine.appendSwitch('disable-renderer-backgrounding');
app.commandLine.appendSwitch('disable-background-timer-throttling');
if (process.platform === 'win32') app.setAppUserModelId(app.isPackaged ? 'com.chancetop.core-ai' : process.execPath);
// One call for every custom scheme: a later call re-builds the privilege categories from its own
// list and drops the earlier call's schemes (see shared/protocolSchemes).
protocol.registerSchemesAsPrivileged(PRIVILEGED_SCHEMES);
const WINDOW_DEFAULT = { width: 1280, height: 840 };
const WINDOW_MIN = { width: 960, height: 600 };
const UPDATE_CHECK_DELAY_MS = 3_000;
/** The first scan reads every transcript on disk; let the window and engine have it to themselves first. */
const USAGE_SCAN_DELAY_MS = 5_000;
/** Periodic background update recheck cadence (30 minutes, with ±5m jitter on timers). */
const UPDATE_RECHECK_INTERVAL_MS = 30 * 60 * 1000;
const UPDATE_RECHECK_JITTER_MS = 5 * 60 * 1000;
const CLI_SYNC_DELAY_MS = 4_000;
/** The window and the engine of the workspace it opens go first. */
const RESUME_DELAY_MS = 2_000;
type ColorScheme = 'system' | 'light' | 'dark';
function normalizeColorScheme(value: unknown): ColorScheme {
  return value === 'light' || value === 'dark' ? value : 'system';
}
function windowBackground(): string {
  return resolveEffectiveTheme({
    colorScheme: settings.colorScheme,
    theme: settings.theme,
    lastLightTheme: settings.lastLightTheme,
    lastDarkTheme: settings.lastDarkTheme,
    systemPrefersDark: nativeTheme.shouldUseDarkColors,
  }).windowBg;
}
function applyColorScheme(): void {
  if (isThemeId(settings.theme)) {
    const spec = themeById(settings.theme);
    if (spec.mode === 'light') settings.lastLightTheme = spec.id;
    else settings.lastDarkTheme = spec.id;
  }
  settings.lastLightTheme = normalizeLightThemeId(settings.lastLightTheme);
  settings.lastDarkTheme = normalizeDarkThemeId(settings.lastDarkTheme);
  nativeTheme.themeSource = normalizeColorScheme(settings.colorScheme);
  mainWindow?.setBackgroundColor(windowBackground());
}
/**
 * Register/unregister the OS login item. Only packaged builds may register: a dev run would point
 * the entry at the bare Electron binary instead of the installed app. Linux has no Electron API.
 */
function applyLaunchAtLogin(): void {
  if (!app.isPackaged || (process.platform !== 'win32' && process.platform !== 'darwin')) return;
  try {
    app.setLoginItemSettings({ openAtLogin: settings.launchAtLogin !== false });
  } catch (error) {
    console.error(`[startup] could not update the login item: ${error instanceof Error ? error.message : String(error)}`);
  }
}
let windowStateTimer: ReturnType<typeof setTimeout> | null = null;
function normalizeWindowBounds(value: unknown): WindowBounds | null {
  if (!value || typeof value !== 'object') return null;
  const { x, y, width, height } = value as Record<string, unknown>;
  if (![x, y, width, height].every((entry) => typeof entry === 'number' && Number.isFinite(entry))) return null;
  return { x: x as number, y: y as number, width: width as number, height: height as number };
}
function restorableWindowBounds(): WindowBounds | null {
  const saved = normalizeWindowBounds(settings.windowBounds);
  if (!saved) return null;
  const bounds = { ...saved, width: Math.max(saved.width, WINDOW_MIN.width), height: Math.max(saved.height, WINDOW_MIN.height) };
  const onScreen = screen.getAllDisplays().some(({ workArea }) => bounds.x < workArea.x + workArea.width && bounds.x + bounds.width > workArea.x && bounds.y < workArea.y + workArea.height && bounds.y + bounds.height > workArea.y);
  return onScreen ? bounds : null;
}
function rememberWindowState(): void {
  if (!mainWindow || mainWindow.isDestroyed() || mainWindow.isMinimized()) return;
  const bounds = mainWindow.getNormalBounds();
  settings.windowBounds = { x: bounds.x, y: bounds.y, width: bounds.width, height: bounds.height };
  settings.windowMaximized = mainWindow.isMaximized();
  saveSettings();
}
function scheduleWindowStateSave(): void {
  if (windowStateTimer) clearTimeout(windowStateTimer);
  windowStateTimer = setTimeout(() => { windowStateTimer = null; rememberWindowState(); }, 400);
}
function flushWindowStateSave(): void {
  if (windowStateTimer) clearTimeout(windowStateTimer);
  windowStateTimer = null;
  rememberWindowState();
}
function settingsFile(): string { return path.join(app.getPath('userData'), 'settings.json'); }
function chatBackgroundDir(): string { return path.join(app.getPath('userData'), 'chat-background'); }
function loadSettings(): DesktopSettings {
  try { return normalizeSettings(JSON.parse(readFileSync(settingsFile(), 'utf8')) as DesktopSettings); }
  catch { return normalizeSettings({ workspaces: [] }); }
}
function normalizeSettings(loaded: DesktopSettings): DesktopSettings {
  const result = { ...loaded };
  if (result.computerUse === undefined) result.computerUse = true;
  if (result.browserSkillEnabled === undefined) result.browserSkillEnabled = true;
  if (result.launchAtLogin === undefined) result.launchAtLogin = true;
  if (result.autoUpdate === undefined) result.autoUpdate = true;
  if (result.continueInterrupted === undefined) result.continueInterrupted = true;
  if (result.systemNotifications === undefined) result.systemNotifications = true;
  if (!isChatBackgroundFile(result.chatBackgroundImage)) {
    delete result.chatBackgroundImage;
    delete result.chatBackgroundName;
  }
  if (typeof result.chatBackgroundName !== 'string') delete result.chatBackgroundName;
  migrateChatBackgroundDefaults(result);
  result.chatBackgroundOpacity = normalizeChatBackgroundOpacity(result.chatBackgroundOpacity);
  result.chatMessageOpacity = normalizeChatMessageOpacity(result.chatMessageOpacity);
  result.notifyTarget = normalizeNotifyTarget(result.notifyTarget);
  result.notifySessions = normalizeNotifySessions(result.notifySessions);
  return Object.assign(result, normalizeProjects(result));
}
function rememberWorkspace(workspace: string): void {
  Object.assign(settings, openProject(settings, workspace));
  saveSettings();
}
function localDateString(): string {
  const now = new Date();
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
}
function schedulesFile(): string { return path.join(os.homedir(), '.core-ai', 'schedules.json'); }
function defaultWorkspacePath(): string { return path.join(os.homedir(), '.core-ai', 'workspaces', localDateString()); }
function defaultWorkspace(): string {
  const workspace = defaultWorkspacePath();
  mkdirSync(workspace, { recursive: true });
  rememberWorkspace(workspace);
  return workspace;
}
function resolveStartupWorkspace(): string | null {
  const last = settings.lastWorkspace;
  if (last && existsSync(last)) return last;
  const workspace = defaultWorkspacePath();
  return existsSync(workspace) ? workspace : null;
}
/** Workspace for IM-created sessions: a binding first, else the last workspace, else today's default. */
function resolveBridgeWorkspace(message?: OcgInboundMessage): string {
  if (message) {
    const bound = resolveBindingWorkspace(settings.channelBindings, message);
    if (bound && existsSync(bound)) return bound;
  }
  const last = settings.lastWorkspace;
  if (last && existsSync(last)) return last;
  return defaultWorkspace();
}
/** Every channel-created session talks to the dispatcher role unless a binding overrides it. */
const DEFAULT_CHANNEL_AGENT = 'dispatcher';
/** Session role for an IM-created session: binding override, else the channel default; null = normal agent. */
function resolveBridgeAgent(message?: OcgInboundMessage): string | null {
  const bound = message ? resolveBinding(settings.channelBindings, message)?.agent ?? null : null;
  if (bound === 'default') return null;
  return bound ?? DEFAULT_CHANNEL_AGENT;
}
/** The bridge is only a client: OCG's daemon does not survive a reboot, so recover it before polling. */
let ocgDaemonTask: Promise<void> | null = null;

function ensureOcgDaemon(): Promise<void> {
  ocgDaemonTask ??= ensureOcgDaemonOnce().finally(() => {
    ocgDaemonTask = null;
  });
  return ocgDaemonTask;
}

async function restartOcgDaemon(): Promise<boolean> {
  const stopped = await runOcg(['daemon', 'stop'], 60_000);
  if (stopped.code !== 0) {
    console.warn(`[channels] OCG daemon stop returned ${stopped.code}: ${stopped.stderr || stopped.stdout}`);
  }
  const started = await runOcg(['daemon', 'start'], 150_000);
  if (started.code !== 0) {
    console.error(`[channels] OCG daemon start failed: ${started.stderr || started.stdout}`);
    return false;
  }
  return true;
}

async function ensureOcgDaemonOnce(): Promise<void> {
  try {
    const sendSecret = ensureOcgSendSecret();
    if (!sendSecret.ok) {
      console.error(`[channels] could not enable OCG proactive send: ${sendSecret.error}`);
    } else if (sendSecret.changed) {
      console.log('[channels] enabled OCG proactive send');
    }
    ocgAdmin ??= new OcgHttpPort();
    const health = await ocgAdmin.health();
    if (health.ok) {
      if (sendSecret.changed) {
        const restarted = await restartOcgDaemon();
        if (!restarted) console.error('[channels] OCG daemon restart failed after enabling proactive send');
      }
      return;
    }
    console.log(`[channels] OCG daemon is not reachable (${health.error ?? 'unknown'}); starting it`);
    const result = await runOcg(['daemon', 'start'], 150_000);
    if (result.code === 0) {
      console.log('[channels] OCG daemon started');
    } else {
      console.error(`[channels] OCG daemon start failed: ${result.stderr || result.stdout}`);
    }
  } catch (error) {
    console.error(`[channels] OCG daemon start failed: ${error instanceof Error ? error.message : String(error)}`);
  }
}

async function sendOcgNotification(target: NotifyTarget, text: string) {
  await ensureOcgDaemon();
  ocgAdmin ??= new OcgHttpPort();
  return ocgAdmin.send(target.channel, target.target, text, target.accountId ?? '');
}

/**
 * One host request from an engine tool. The engine tool is waiting on its own worker; this handler
 * must answer exactly once, and must not block the engine notification fan-out.
 */
async function handleHostRequest(workspace: string, params: Record<string, unknown>): Promise<void> {
  const requestId = typeof params.requestId === 'string' ? params.requestId : '';
  if (!requestId) return;
  try {
    if (!subscriptionService) throw new Error('watch service is unavailable');
    const result = await subscriptionService.handleHostRequest(workspace, params);
    await supervisor?.call(workspace, 'host/respond', { requestId, ok: true, result }, settings.approvalPolicy ?? 'ask');
  } catch (error) {
    const code = error instanceof SubscriptionError ? error.code : 'HOST_REQUEST_FAILED';
    const message = error instanceof Error ? error.message : String(error);
    console.error(`[observations] host request ${requestId} failed: ${code}: ${message}`);
    await supervisor?.call(workspace, 'host/respond', {
      requestId,
      ok: false,
      error: { code, message },
    }, settings.approvalPolicy ?? 'ask').catch((respondError: Error) => {
      console.error(`[observations] could not answer host request ${requestId}: ${respondError.message}`);
    });
  }
}

/**
 * Channel list for the settings panel. OCG 1.3.4 answers every /ocg/v1 route except health
 * with MAILBOX_DISABLED until a channel is routed to the mailbox, so fall back to the CLI,
 * which still reports the running channels and their transport.
 */
async function adminChannelList(): Promise<{ ok: boolean; channels: OcgChannel[]; statusOnly?: boolean; warning?: string }> {
  ocgAdmin ??= new OcgHttpPort();
  const listed = await ocgAdmin.channels();
  if (listed.ok) return { ok: true, channels: listed.data?.channels ?? [] };
  const status = await runOcg(['status', '--json'], 30_000);
  if (status.code !== 0) return { ok: false, channels: [], warning: listed.error ?? 'OCG channel list unavailable' };
  try {
    const text = status.stdout.trim();
    const start = text.indexOf('{');
    const end = text.lastIndexOf('}');
    if (start < 0 || end <= start) throw new Error('no JSON object');
    const body = JSON.parse(text.slice(start, end + 1)) as { channels?: unknown[] };
    return { ok: true, channels: channelsFromStatus(body.channels ?? []), statusOnly: true, warning: listed.error };
  } catch {
    return { ok: false, channels: [], warning: listed.error ?? 'OCG channel list unavailable' };
  }
}
/** Keep idle timeouts from suspending the bridge; the display may still turn off. */
function setChannelKeepAwake(enabled: boolean): void {
  if (enabled) {
    if (channelKeepAwakeId === null) {
      channelKeepAwakeId = powerSaveBlocker.start('prevent-app-suspension');
      console.log('[channels] holding a power request while the IM bridge is enabled');
    }
    return;
  }
  if (channelKeepAwakeId !== null) {
    powerSaveBlocker.stop(channelKeepAwakeId);
    channelKeepAwakeId = null;
    console.log('[channels] released the IM bridge power request');
  }
}
function firstTextPart(content: unknown): string | null {
  if (!Array.isArray(content)) return null;
  for (const part of content as Array<{ type?: unknown; text?: unknown }>) {
    if (String(part?.type ?? '').toLowerCase() === 'text' && typeof part?.text === 'string' && part.text.trim()) return part.text.trim().slice(0, 80);
  }
  return null;
}
function readRenamedSessionTitle(workspace: string, sessionId: string): string | null {
  try {
    const sidecar = path.join(sessionsDirOf(workspace), 'titles.json');
    if (!existsSync(sidecar)) return null;
    const renamed = (JSON.parse(readFileSync(sidecar, 'utf8')) as Record<string, string>)?.[sessionId];
    return typeof renamed === 'string' && renamed.trim() ? renamed.trim() : null;
  } catch {
    return null;
  }
}
function readFirstUserText(workspace: string, sessionId: string): string | null {
  const sessionsDir = sessionsDirOf(workspace);
  try {
    const file = path.join(sessionsDir, `${sessionId}.data`);
    if (existsSync(file) && statSync(file).size <= 15 * 1024 * 1024) {
      const data = JSON.parse(readFileSync(file, 'utf8')) as { messages?: unknown[]; history?: unknown[] };
      for (const list of [data.history, data.messages]) {
        if (!Array.isArray(list)) continue;
        for (const message of list as Array<{ role?: unknown; content?: unknown }>) {
          if (String(message?.role ?? '').toLowerCase() !== 'user') continue;
          const text = firstTextPart(message.content);
          if (text) return text;
        }
      }
      return null;
    }
  } catch {
    return null;
  }
  return readFirstUserTextFromLlmLog(sessionsDir, sessionId);
}
function readSessionTitle(workspace: string, sessionId: string): string | null {
  return readRenamedSessionTitle(workspace, sessionId) ?? readFirstUserText(workspace, sessionId);
}
function summarizeWorkspace(workspace: string): WorkspaceSessionSummary {
  const summary: WorkspaceSessionSummary = {
    path: workspace, count: 0, latestSessionId: null, latestTitle: null, latestUpdatedAt: 0, recentSessions: [], archivedSessions: [],
  };
  if (!existsSync(workspace)) return summary;
  try {
    const sessionsDir = sessionsDirOf(workspace);
    const entries = listWorkspaceSessions(sessionsDir);
    const { listed, archived } = archivedSessions?.split(entries) ?? { listed: entries, archived: [] };
    summary.count = listed.length;
    summary.archivedSessions = archived;
    const sorted = [...listed].sort((a, b) => b.updatedAt - a.updatedAt);
    if (sorted[0]) {
      summary.latestUpdatedAt = sorted[0].updatedAt;
      summary.latestSessionId = sorted[0].id;
      summary.latestTitle = readSessionTitle(workspace, sorted[0].id);
    }
    summary.recentSessions = sorted.filter((entry, idx) => idx < 15 || restoredSessions.has(entry.id)).map((entry, idx) => ({
      sessionId: entry.id,
      title: idx === 0 ? summary.latestTitle : readSessionTitle(workspace, entry.id),
      updatedAt: entry.updatedAt,
    }));
  } catch {
    // no sessions directory yet
  }
  return summary;
}
function buildWorkspaceSummaries(): ProjectSummary[] {
  const scheduled = scheduledWorkspaces(schedulesFile());
  return listProjects(settings, defaultWorkspacePath()).map(({ path: workspace, pinned }) => ({
    ...summarizeWorkspace(workspace),
    pinned,
    scheduledTasks: scheduled.get(normalizeWorkspaceKey(workspace)) ?? 0,
    channels: channelsRoutedTo(workspace),
  }));
}
function channelsRoutedTo(workspace: string): string[] {
  if (settings.channelsBridgeEnabled !== true) return [];
  const bound = (settings.channelBindings ?? []).filter((binding) => binding?.workspace?.trim() && sameWorkspace(binding.workspace, workspace));
  return [...new Set(bound.map((binding) => binding.match?.channel).filter((channel): channel is string => Boolean(channel)))];
}
function authStatus(): AuthStatus { return authStatusOf(loadAuthEntries()); }
function listAuthServers(): AuthServerEntry[] { return authServersOf(loadAuthEntries()); }

type ProviderReloadState = 'reloaded' | 'pending' | 'no_engine';

function providerListView(): Record<string, unknown> {
  const loaded = loadProviderStore();
  const status = authStatus();
  const activeServerHost = status.loggedIn ? extractHost(status.serverUrl) : null;
  return storeView(loaded.store, providersFile(), loaded.error, {
    signedIn: status.loggedIn,
    activeServerHost,
    pendingReloadWorkspaces: [...providerPendingReload],
    newChatAgent: settings.newChatAgent,
  }) as unknown as Record<string, unknown>;
}

function notifyProvidersChanged(reason: string, reloadState?: ProviderReloadState): void {
  send('providers:changed', reloadState ? { reason, reloadState } : { reason });
}

/**
 * Sets what new chats start with (`forNewChats`), or only what everything else uses. A model serves both, so
 * choosing one for new chats moves the rest along; an agent of its own can only run chats and leaves it alone.
 */
async function changeDefault(connectionId: string, model: string | null | undefined, forNewChats: boolean): Promise<Record<string, unknown>> {
  try {
    const target = String(connectionId ?? '').trim();
    const loaded = loadProviderStore();
    if (loaded.error) return { ok: false, error: loaded.error };
    const { store } = loaded;
    if (target.toLowerCase() === 'server' && !authStatus().loggedIn) return { ok: false, error: 'sign in to core-ai server first' };
    const before = JSON.stringify(store);
    const agent = store.profiles.find((profile) => profile.id.toLowerCase() === target.toLowerCase() && runsOwnAgent(profile));
    if (model) setConnectionModel(store, target, model);
    if (!agent || !forNewChats) setDefaultConnection(store, target);
    if (JSON.stringify(store) !== before) saveProviderStore(store);
    if (forNewChats && settings.newChatAgent !== agent?.id) {
      if (agent) settings.newChatAgent = agent.id;
      else delete settings.newChatAgent;
      saveSettings();
    }
    // The window shows the choice at once; an engine that is just starting is waited for.
    notifyProvidersChanged('setDefault');
    // An agent's chats name their model when they are created, so running engines need not know.
    const reloadState = agent || JSON.stringify(store) === before ? undefined : await reloadEnginesForProviderChange();
    if (reloadState) notifyProvidersChanged('setDefault', reloadState);
    return { ok: true, reloadState, ...providerListView() };
  } catch (error) {
    return { ok: false, error: error instanceof Error ? error.message : String(error) };
  }
}

function usableProviderDefault(defaultConnection: string | null | undefined, hasProfile: (id: string) => boolean, signedIn: boolean): boolean {
  if (!defaultConnection) return false;
  if (defaultConnection === 'server') return signedIn;
  return hasProfile(defaultConnection);
}

function trackProviderTurnStatus(workspace: string, method: string, params: Record<string, unknown>): void {
  let sessionId = '';
  let status = '';
  if (method === 'status_change') {
    sessionId = typeof params.sessionId === 'string' ? params.sessionId : '';
    status = String(params.status ?? '').toLowerCase();
  } else if (method === 'session/event') {
    const event = params.event && typeof params.event === 'object' ? params.event as Record<string, unknown> : null;
    const type = typeof event?.type === 'string' ? event.type : '';
    sessionId = typeof params.sessionId === 'string' ? params.sessionId : '';
    if (type === 'status_change') {
      status = String(event?.status ?? '').toLowerCase();
    } else if (type === 'turn_complete' || type === 'error') {
      status = 'idle';
    } else {
      return;
    }
  } else {
    return;
  }
  if (!sessionId) return;
  // Whoever started the turn (the user, a message, a scheduled task), a working session has to be in sight.
  if (status === 'running' && archivedSessions?.remove(sessionId)) send('sessions:unarchived', { workspace, sessionId });
  const running = providerRunningSessions.get(workspace) ?? new Set<string>();
  if (status === 'running') running.add(sessionId);
  else running.delete(sessionId);
  if (running.size > 0) {
    providerRunningSessions.set(workspace, running);
    return;
  }
  providerRunningSessions.delete(workspace);
  if (providerPendingReload.has(workspace)) void applyProviderReload(workspace, true);
}

/** Why a project, or one session of it, cannot be put away now; null when nothing in it is going on. */
function busyReason(workspace: string, sessionId?: string): string | null {
  const subject = (id: string): string => {
    if (sessionId) return 'it';
    const title = readSessionTitle(workspace, id);
    return title ? `“${title}”` : 'a conversation in it';
  };
  // Asked first: such a session does not get done by waiting. Background subagents ask after the turn has ended.
  const waiting = waitingApprovals.list()
    .find((approval) => sameWorkspace(approval.workspace, workspace) && (!sessionId || approval.sessionId === sessionId));
  if (waiting) return `${subject(waiting.sessionId)} is waiting for your approval`;
  for (const [running, sessions] of providerRunningSessions) {
    if (!sameWorkspace(running, workspace)) continue;
    const working = sessionId ? [...sessions].find((id) => id === sessionId) : [...sessions][0];
    if (working) return `${subject(working)} is still working. Stop it or wait until it is done`;
  }
  return null;
}

function countRunningSessions(): number {
  let total = 0;
  for (const sessions of providerRunningSessions.values()) total += sessions.size;
  return total;
}

function triggerThrottledSilentUpdateCheck(): void {
  if (!updateService) return;
  const lastCheck = updateService.lastCheckTimestamp();
  if (lastCheck === 0) return;
  const phase = updateService.snapshot().phase;
  if (phase !== 'up-to-date' && phase !== 'error') return;
  if (Date.now() - lastCheck < UPDATE_RECHECK_INTERVAL_MS) return;
  void updateService.check({ silent: true });
}

async function applyProviderReload(workspace: string, notifyAfterReload = false): Promise<boolean> {
  if (providerReloadInFlight.has(workspace)) return false;
  providerReloadInFlight.add(workspace);
  try {
    if (!supervisor) return false;
    return await supervisor.withLifecycleLock(workspace, async () => {
      if (!supervisor) return false;
      const quiesce = await supervisor.quiesce(workspace, 3_000);
      if (quiesce.status === 'busy') {
        providerPendingReload.add(workspace);
        return false;
      }
      try {
        await supervisor.restart(workspace);
      } catch {
        if (quiesce.status === 'idle') await supervisor.resumeIntake(workspace);
        providerPendingReload.add(workspace);
        return false;
      }
      providerPendingReload.delete(workspace);
      send('engine:reloaded', { workspace });
      if (notifyAfterReload) notifyProvidersChanged('reloaded', 'reloaded');
      return true;
    });
  } finally {
    providerReloadInFlight.delete(workspace);
  }
}

/** Applies a provider edit: idle engines restart now, busy ones after their last turn ends. */
async function reloadEnginesForProviderChange(): Promise<ProviderReloadState> {
  if (!supervisor) return 'no_engine';
  await supervisor.startsSettled();
  const workspaces = supervisor.runningWorkspaces();
  if (workspaces.length === 0) return 'no_engine';
  let anyPending = false;
  let anyReloaded = false;
  for (const workspace of workspaces) {
    const running = providerRunningSessions.get(workspace);
    if (running && running.size > 0) {
      providerPendingReload.add(workspace);
      anyPending = true;
    } else {
      const reloaded = await applyProviderReload(workspace, false);
      if (reloaded) anyReloaded = true;
      else if (providerPendingReload.has(workspace)) anyPending = true;
    }
  }
  if (anyPending) return 'pending';
  return anyReloaded ? 'reloaded' : 'no_engine';
}

/**
 * Plugin installs, grants and revocations change the engine's skill roots. Reuse the provider
 * safe-point rule: an engine with a running turn is reloaded after that turn instead of being
 * killed mid-flight.
 */
async function reloadEnginesAtSafePoint(): Promise<void> {
  await reloadEnginesForProviderChange();
}

const chatGptTestIssuer = loopbackOverride(process.env.CORE_AI_CHATGPT_ISSUER);
const chatGptPlan = new ChatGptPlan({
  accountsFile: path.join(os.homedir(), '.core-ai', 'chatgpt-plan.json'),
  issuer: chatGptTestIssuer ?? 'https://auth.openai.com',
  apiUrl: loopbackOverride(process.env.CORE_AI_CHATGPT_API) ?? 'https://api.openai.com/v1',
  // A test server signs in by itself; the person at this computer should not see a browser window.
  openBrowser: (url) => void (chatGptTestIssuer ? fetch(url).catch(() => undefined) : shell.openExternal(url)),
  request: (url, init) => net.fetch(url, init),
  loadStore: () => loadProviderStore(),
  saveStore: (store) => saveProviderStore(store),
  serverSignedIn: () => authStatus().loggedIn,
  onConnectionChanged: async () => notifyProvidersChanged('chatgpt', await reloadEnginesForProviderChange()),
  onStatus: () => send('chatgpt:changed', null),
});

/** The engine does not know the system proxy. It uses this one for the ChatGPT plan only, not for the commands it runs. */
async function openAiProxyEnv(): Promise<Record<string, string>> {
  const proxy = httpProxyOf(await session.defaultSession.resolveProxy('https://api.openai.com').catch(() => ''));
  return proxy ? { CORE_AI_OPENAI_PROXY: proxy } : {};
}

function registerChatGptIpc(): void {
  const guarded = (channel: string, action: (clientId: string | null) => unknown): void => {
    ipcMain.handle(channel, (event, clientId: unknown) => {
      if (!isMainFrameSender(event)) return null;
      return action(typeof clientId === 'string' ? clientId : null);
    });
  };
  guarded('chatgpt:status', () => chatGptPlan.status());
  guarded('chatgpt:signIn', async (clientId) => {
    const result = await chatGptPlan.signIn(clientId);
    showMainWindow();
    return result;
  });
  guarded('chatgpt:cancelSignIn', () => chatGptPlan.cancelSignIn());
  guarded('chatgpt:use', (clientId) => chatGptPlan.use(clientId ?? ''));
  guarded('chatgpt:signOut', (clientId) => chatGptPlan.signOut(clientId ?? ''));
  guarded('chatgpt:refreshModels', async () => {
    await chatGptPlan.refreshModels();
    return chatGptPlan.status();
  });
}

const antigravity = new Antigravity({
  resolve: () => resolveExecutable('agy'),
  run: runCli,
  startSignIn: startAgySignIn,
  // A test signs in by itself; the person at this computer should not see a browser window.
  openBrowser: (url) => void (process.env.CORE_AI_ANTIGRAVITY_NO_BROWSER === '1' ? undefined : shell.openExternal(url)),
  loadStore: () => loadProviderStore(),
  saveStore: (store) => saveProviderStore(store),
  serverSignedIn: () => authStatus().loggedIn,
  onConnectionChanged: async () => {
    keepNewChatAgent();
    notifyProvidersChanged('antigravity', await reloadEnginesForProviderChange());
  },
  onStatus: () => send('antigravity:changed', null),
});

function keepNewChatAgent(): void {
  const { store, error } = loadProviderStore();
  if (error) return;
  const agent = newChatAgentAfter(store, authStatus().loggedIn, settings.newChatAgent);
  if (settings.newChatAgent === agent) return;
  if (agent) settings.newChatAgent = agent;
  else delete settings.newChatAgent;
  saveSettings();
}

function registerAntigravityIpc(): void {
  const guarded = (channel: string, action: (text: string) => unknown): void => {
    ipcMain.handle(channel, (event, text: unknown) => (isMainFrameSender(event) ? action(typeof text === 'string' ? text : '') : null));
  };
  guarded('antigravity:status', () => antigravity.status());
  guarded('antigravity:connect', async () => {
    const result = await antigravity.connect();
    showMainWindow();
    return result;
  });
  guarded('antigravity:submitCode', (code) => antigravity.submitCode(code));
  guarded('antigravity:cancel', () => antigravity.cancel());
  guarded('antigravity:refresh', () => antigravity.refresh());
  guarded('antigravity:disconnect', () => antigravity.disconnect());
}

function savedProviderKey(store: ReturnType<typeof loadProviderStore>['store'], idOrType: string | null | undefined): string | null {
  if (!idOrType) return null;
  const target = idOrType.trim().toLowerCase();
  const profile = store.profiles.find((item) => item.id.toLowerCase() === target || (item.type ?? '').toLowerCase() === target);
  return profile?.apiKey ?? null;
}

function saveAuthEntry(serverUrl: string, apiKey: string, userId: string | null, name: string | null, insecure: boolean): void {
  writeAuthEntries(withSavedEntry(loadAuthEntries(), serverUrl, apiKey, userId, name, insecure));
}
/** Flips the per-server TLS opt-in the CLI engine reads; the engine re-reads auth.json per request. */
function setAuthInsecure(serverUrl: string, insecure: boolean): AuthStatus {
  const entries = loadAuthEntries();
  if (!entries.some((entry) => normalizeServerUrl(entry.server_url) === serverUrl)) {
    throw new Error(`environment is not signed in: ${serverUrl}`);
  }
  writeAuthEntries(withInsecure(entries, serverUrl, insecure));
  remoteConversations?.close();
  return authStatus();
}
function removeAuthEntries(serverUrl: string): void { writeAuthEntries(without(loadAuthEntries(), serverUrl)); }
async function fetchUserProfile(serverUrl: string, apiKey: string, insecure: boolean): Promise<{ id?: string; name?: string } | null> {
  if (insecure) return fetchUserProfileInsecure(serverUrl, apiKey);
  try {
    const response = await fetch(`${serverUrl}/api/user/me`, { headers: { Authorization: `Bearer ${apiKey}` } });
    return response.status === 200 ? await response.json() as { id?: string; name?: string } : null;
  } catch {
    return null;
  }
}
/**
 * A self-signed server never reaches Chromium's fetch — the certificate is rejected before a
 * response exists. The explicit opt-in therefore asks through node:https with verification off.
 */
function fetchUserProfileInsecure(serverUrl: string, apiKey: string): Promise<{ id?: string; name?: string } | null> {
  return new Promise((resolve) => {
    let target: URL;
    try {
      target = new URL(`${serverUrl}/api/user/me`);
    } catch {
      resolve(null);
      return;
    }
    const options = {
      hostname: target.hostname,
      port: target.port || (target.protocol === 'http:' ? 80 : 443),
      path: `${target.pathname}${target.search}`,
      method: 'GET',
      headers: { Authorization: `Bearer ${apiKey}` },
      timeout: 15_000,
    };
    const handler = (response: http.IncomingMessage): void => {
      const chunks: Buffer[] = [];
      response.on('data', (chunk: Buffer) => chunks.push(chunk));
      response.on('end', () => {
        if (response.statusCode !== 200) {
          resolve(null);
          return;
        }
        try {
          resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')) as { id?: string; name?: string });
        } catch {
          resolve(null);
        }
      });
    };
    const request = target.protocol === 'http:'
      ? http.request(options, handler)
      : https.request({ ...options, rejectUnauthorized: false }, handler);
    request.on('timeout', () => request.destroy());
    request.on('error', () => resolve(null));
    request.end();
  });
}
function normalizeServerUrl(value: string): string {
  const trimmed = value.trim().replace(/\/+$/, '');
  return /^https?:\/\//.test(trimmed) ? trimmed : '';
}
async function loginViaBrowser(serverUrl: string, insecure: boolean): Promise<AuthStatus> {
  const key = await waitForBrowserCallback(serverUrl, (url) => void shell.openExternal(url));
  const profile = await fetchUserProfile(serverUrl, key, insecure);
  saveAuthEntry(serverUrl, key, profile?.id ?? null, profile?.name ?? null, insecure);
  remoteConversations?.close();
  providerRunningSessions.clear();
  providerPendingReload.clear();
  await supervisor?.shutdownAll();
  const next = authStatus();
  notifyProvidersChanged('auth:login');
  return next;
}
async function loginWithApiKey(serverUrl: string, apiKey: string, insecure: boolean): Promise<AuthStatus> {
  const profile = await fetchUserProfile(serverUrl, apiKey, insecure);
  if (!profile) {
    throw new Error(insecure
      ? 'API key rejected by the server (GET /api/user/me failed)'
      : 'API key rejected by the server, or its certificate is not trusted — tick "Self-signed certificate" for a local server (GET /api/user/me failed)');
  }
  saveAuthEntry(serverUrl, apiKey, profile.id ?? null, profile.name ?? null, insecure);
  remoteConversations?.close();
  providerRunningSessions.clear();
  providerPendingReload.clear();
  await supervisor?.shutdownAll();
  const next = authStatus();
  notifyProvidersChanged('auth:login');
  return next;
}
function saveSettings(): void {
  try {
    writeFileSync(settingsFile(), JSON.stringify(settings, null, 2));
  } catch (error) {
    console.error('failed to save desktop settings', error);
  }
}
function markReleaseNotesSeen(): void {
  settings.releaseNotesSeenVersion = clientVersion;
  saveSettings();
}
function resolveEnginePath(): string {
  if (process.env.CORE_AI_ENGINE_PATH) return process.env.CORE_AI_ENGINE_PATH;
  if (app.isPackaged) return path.join(process.resourcesPath, 'engine', process.platform === 'win32' ? 'core-ai-cli.exe' : 'core-ai-cli');
  const repoRoot = path.resolve(app.getAppPath(), '..');
  const executable = process.platform === 'win32' ? 'core-ai-cli.bat' : 'core-ai-cli';
  return path.join(repoRoot, 'build', 'core-ai-cli', 'install', 'core-ai-cli', 'bin', executable);
}
/**
 * The desktop store keys everything by a canonical workspace path; the engine reports the same
 * value in its trustState. When the engine is not running yet, canonicalize locally so a save
 * before the first session still lands in the right per-workspace file.
 */
function canonicalWorkspaceKey(workspace: string): string {
  try {
    return realpathSync.native(workspace);
  } catch {
    return path.resolve(workspace);
  }
}
/**
 * Only workspaces the app has recorded (chosen by the user or the daily default) may start an engine. One that
 * left the list still counts while something of it goes on without the list: an engine this process started, or
 * scheduled tasks, which the user has to be able to open and turn off.
 */
function isKnownWorkspace(workspace: string): boolean {
  if (typeof workspace !== 'string' || !workspace) return false;
  if ([defaultWorkspacePath(), ...(settings.workspaces ?? [])].some((entry) => sameWorkspace(entry, workspace))) return true;
  return supervisor?.isRunning(workspace) === true || scheduledWorkspaces(schedulesFile()).has(normalizeWorkspaceKey(workspace));
}
/**
 * Probes the engine's `app-server --help` once in the background; an older engine simply keeps
 * file-based MCP. Spawning is async so a slow engine never freezes the window.
 */
let desktopMcpProbe: Promise<boolean> | null = null;
function desktopMcpSupported(enginePath: string): Promise<boolean> {
  if (desktopMcpProbe) return desktopMcpProbe;
  desktopMcpProbe = new Promise<boolean>((resolve) => {
    const isScript = process.platform === 'win32' && /\.(bat|cmd)$/i.test(enginePath);
    const child = isScript
      ? spawn('cmd.exe', ['/c', enginePath, 'app-server', '--help'], { windowsHide: true })
      : spawn(enginePath, ['app-server', '--help'], { windowsHide: true });
    let output = '';
    let settled = false;
    const finish = (supported: boolean) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve(supported);
    };
    const timer = setTimeout(() => {
      child.kill();
      finish(false);
    }, 20_000);
    timer.unref?.();
    child.stdout?.on('data', (chunk: Buffer) => (output += chunk.toString()));
    child.stderr?.on('data', (chunk: Buffer) => (output += chunk.toString()));
    child.on('error', () => finish(false));
    child.on('exit', () => finish(output.includes('--desktop-mcp')));
  });
  return desktopMcpProbe;
}
function resolveSkillsRoot(): string {
  if (app.isPackaged) return path.join(process.resourcesPath, 'skills');
  return path.resolve(app.getAppPath(), '..', 'docs', 'skills');
}
function resolveSkillSourceDir(): string {
  return path.join(resolveSkillsRoot(), 'gui-automation');
}
/**
 * Installs the skills this launch should own. Always-local: no network, no auth. The gated
 * capabilities only install when their runtime is actually ready, so the model is never told
 * about a daemon that is not there.
 */
function installConfiguredBuiltins(): void {
  if (!builtinSkills) return;
  if (builtinSkills.error) console.error(`[skills] ${builtinSkills.error}`);
  const defaults = builtinSkills.installDefaults((entry) => entry.name !== 'browser-use' || settings.browserSkillEnabled !== false);
  const installs: Array<{ name: string; result: ReturnType<BuiltinSkills['install']> }> = [];
  if (settings.computerUse === true && cuaManager?.readyForSkill()) {
    installs.push({ name: 'gui-automation', result: builtinSkills.install('gui-automation') });
  }
  if (settings.channelsSkillEnabled === true
    || (settings.channelsSkillEnabled !== false && resolveExecutable('ocg'))) {
    installs.push({ name: 'ocg', result: builtinSkills.install('ocg') });
  }
  for (const item of [...defaults.map((result) => ({ name: 'default', result })), ...installs]) {
    if (!item.result.ok) console.error(`[skills] ${item.name}: ${item.result.detail}`);
  }
}
/**
 * Keeps a separately installed CLI in step with the engine this app now bundles: a desktop
 * update swaps resources/engine, but the CLI `--upgrade` writes into ~/.core-ai/bin would
 * otherwise keep the version it was installed with. Runs once per bundled engine version and
 * never downgrades a CLI that is already newer.
 */
function verifiedBundledEngineSha256(enginePath: string, manifestSha256: string | null): string | null {
  // On macOS, electron-builder runs `codesign` on the bundled CLI after stage-engine wrote engine.json,
  // changing its Mach-O bytes. Verify its signature with codesign before computing the runtime hash.
  if (process.platform === 'darwin') {
    const check = spawnSync('/usr/bin/codesign', ['--verify', '--strict', enginePath], {
      stdio: 'ignore',
      timeout: 10_000,
    });
    if (check.status === 0) {
      return createHash('sha256').update(readFileSync(enginePath)).digest('hex');
    }
  }
  return manifestSha256;
}

async function syncBundledCli(): Promise<void> {
  if (!app.isPackaged) return;
  const enginePath = resolveEnginePath();
  const manifest = readEngineManifest(enginePath);
  if (!manifest || settings.cliSyncedEngineVersion === manifest.version) return;
  const targets = standaloneCliTargets({
    homeDir: os.homedir(),
    searchPath: runtimeSearchDirs().join(path.delimiter),
    excludeDirs: [path.dirname(enginePath)],
  });
  const outcomes = await syncStandaloneClis({
    bundledBinary: enginePath,
    bundledVersion: manifest.version,
    bundledSha256: verifiedBundledEngineSha256(enginePath, manifest.sha256),
    targets,
  });
  for (const outcome of outcomes) {
    if (outcome.status === 'updated') console.log(`[cli] updated ${outcome.path} ${outcome.from} → ${outcome.to}`);
    else if (outcome.status === 'failed') console.error(`[cli] could not update ${outcome.path}: ${outcome.reason}`);
    else if (outcome.status === 'skipped') console.log(`[cli] left ${outcome.path} alone: ${outcome.reason}`);
  }
  // A locked binary or failed bundled checksum should retry on the next launch.
  if (outcomes.some((outcome) => outcome.status === 'failed' || (outcome.status === 'skipped' && /checksum/i.test(outcome.reason ?? '')))) {
    return;
  }
  settings.cliSyncedEngineVersion = manifest.version;
  saveSettings();
}
async function prepareForUpdateQuit(): Promise<void> {
  quitting = true;
  updateTeardown = 'running';
  try {
    mcpService?.notifyShutdown();
    await browserManager?.stop();
    scheduleWaker?.stop();
    runResumer?.stop();
    approvalNotifier.dispose();
    channelBridge?.stop();
    subscriptionService?.stop();
    await supervisor?.shutdownAll();
    toolUsage.close();
    usageTracker?.close();
    usageTracker = null;
    watchStore?.close();
    watchStore = null;
    subscriptionService = null;
  } finally {
    updateTeardown = 'done';
  }
}

async function runDesktopInstaller(installerPath: string, version: string): Promise<void> {
  try {
    if (process.platform === 'darwin') {
      await stageAndQuitWithSquirrel(autoUpdater, installerPath, version, async () => {
        await prepareForUpdateQuit();
        // quitAndInstall() returns before Squirrel relaunches the app and reports a failure only here.
        autoUpdater.once('error', (error) => void restartAfterFailedUpdate(error));
      });
      return;
    }
    await prepareForUpdateQuit();
    await new Promise<void>((resolve, reject) => {
      const child = spawn(installerPath, installArgs(), { detached: true, stdio: 'ignore' });
      child.once('spawn', () => { child.unref(); resolve(); });
      child.once('error', reject);
    });
  } catch (error) {
    // Before the teardown nothing has been stopped, so the caller only has to report the failure.
    if (updateTeardown !== 'none') await restartAfterFailedUpdate(error);
    throw error;
  }
  app.exit(0);
}

/** The teardown cannot be undone in place; a fresh start is what brings every service back. */
async function restartAfterFailedUpdate(error: unknown): Promise<void> {
  const reason = error instanceof Error ? error.message : String(error);
  console.error(`[update] installer did not start: ${reason}`);
  const options = {
    type: 'error' as const,
    title: 'core-ai-desktop',
    message: 'The update could not be installed',
    detail: `${reason}\n\ncore-ai-desktop has to restart to keep working.`,
    buttons: ['Restart'],
  };
  if (mainWindow?.isVisible()) await dialog.showMessageBox(mainWindow, options);
  else await dialog.showMessageBox(options);
  app.relaunch();
  app.exit(0);
}
function send(channel: string, payload: unknown): void { mainWindow?.webContents.send(channel, payload); }

const panelIpc = new PanelIpc({
  isAppWindow: (event) => isMainFrameSender(event),
  isKnownWorkspace: (workspace) => isKnownWorkspace(workspace),
  isRestricted: (workspace) => {
    const trust = supervisor?.trustState(workspace);
    return trust?.state === 'restricted' && trust.engineRestricted;
  },
  send,
});

/**
 * The composer's voice button records through getUserMedia. Electron grants no media permission by
 * default once a handler is installed, so allow audio capture for this app and deny the rest.
 */
function allowMicrophonePermission(): void {
  session.defaultSession.setPermissionRequestHandler((_webContents, permission, callback, details) => {
    // Non-media permissions keep Electron's default (granted) behavior; only the camera is narrowed.
    if (permission !== 'media') {
      callback(true);
      return;
    }
    const mediaTypes = 'mediaTypes' in details && Array.isArray(details.mediaTypes) ? details.mediaTypes : [];
    callback(mediaTypes.length === 0 || (mediaTypes.includes('audio') && !mediaTypes.includes('video')));
  });
  session.defaultSession.setPermissionCheckHandler((_webContents, permission, _origin, details) => {
    return permission !== 'media' || details.mediaType !== 'video';
  });
}

function createWindow(): void {
  const windowIcon = path.join(__dirname, 'logo.png');
  const bounds = restorableWindowBounds();
  const preloadPath = path.join(__dirname, 'preload.js');
  const rendererPath = path.join(__dirname, 'renderer', 'index.html');
  mainWindow = new BrowserWindow({
    ...(bounds ? { x: bounds.x, y: bounds.y } : {}),
    width: bounds?.width ?? WINDOW_DEFAULT.width,
    height: bounds?.height ?? WINDOW_DEFAULT.height,
    minWidth: WINDOW_MIN.width,
    minHeight: WINDOW_MIN.height,
    show: false,
    backgroundColor: windowBackground(),
    title: 'core-ai-desktop',
    ...(process.platform === 'darwin'
      ? { titleBarStyle: 'hiddenInset' as const, trafficLightPosition: { x: 14, y: 15 } }
      : {}),
    icon: existsSync(windowIcon) ? windowIcon : undefined,
    webPreferences: { preload: preloadPath, contextIsolation: true, nodeIntegration: false, plugins: true },
  });
  mainWindow.removeMenu();
  if (settings.windowMaximized) mainWindow.maximize();
  mainWindow.once('ready-to-show', () => mainWindow?.show());
  mainWindow.on('resize', scheduleWindowStateSave);
  mainWindow.on('move', scheduleWindowStateSave);
  mainWindow.on('maximize', scheduleWindowStateSave);
  mainWindow.on('unmaximize', scheduleWindowStateSave);
  mainWindow.on('focus', () => {
    approvalNotifier.onWindowFocus();
    triggerThrottledSilentUpdateCheck();
  });
  mainWindow.on('blur', () => approvalNotifier.onWindowBlur());
  mainWindow.on('close', (event) => {
    flushWindowStateSave();
    // The X button parks the app in the system tray instead of quitting; the tray menu is the way out.
    if (quitting || !tray) return;
    event.preventDefault();
    if (mainWindow) windowParker.park(mainWindow);
  });
  void mainWindow.loadFile(rendererPath);
  // Model output is rendered as sanitized markdown, and the sanitizer allows unknown protocols so
  // absolute paths (`C:\…`, `/home/…`) survive. Only the transcript rewrites anchors through
  // shell:openExternal, so the window itself must refuse every other top-level navigation: a
  // `file:`/custom-protocol link in an artifact or memory preview must not replace the app.
  const appUrl = pathToFileURL(rendererPath).toString();
  mainWindow.webContents.on('will-navigate', (event, url) => {
    if (url === appUrl || url.startsWith(`${appUrl}#`)) return;
    event.preventDefault();
    if (/^https?:\/\//i.test(url)) void shell.openExternal(url);
  });
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//i.test(url)) void shell.openExternal(url);
    return { action: 'deny' };
  });
  mainWindow.webContents.on('before-input-event', (event, input) => {
    if (input.type === 'keyDown' && input.key === 'F12') {
      mainWindow?.webContents.toggleDevTools();
      event.preventDefault();
    }
  });
  mainWindow.on('closed', () => {
    windowParker.cancel();
    mainWindow = null;
    pluginPageHost?.closeAll();
    void browserManager?.stop();
    browserManager?.attachWindow(null);
  });
  browserManager?.attachWindow(mainWindow);
  panelIpc.attachWindow(mainWindow);
}

function stagingRoot(): string {
  return path.join(os.homedir(), '.core-ai', 'app-server', 'staging');
}

const ATTACHMENT_FILTERS = [
  {
    name: 'Images and documents',
    extensions: ['png', 'jpg', 'jpeg', 'gif', 'webp', 'pdf', 'md', 'txt', 'log', 'json', 'yaml', 'yml',
      'toml', 'csv', 'xml', 'html', 'css', 'js', 'ts', 'py', 'java', 'go', 'sh', 'ps1', 'sql',
      'doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx'],
  },
  { name: 'Images', extensions: ['png', 'jpg', 'jpeg', 'gif', 'webp'] },
  {
    name: 'Documents',
    extensions: ['pdf', 'doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx', 'md', 'txt', 'log', 'json', 'yaml', 'yml', 'csv', 'xml'],
  },
  { name: 'All files', extensions: ['*'] },
];
async function attachPreviews(attachments: StagedAttachment[]): Promise<void> {
  await Promise.all(attachments.map(async (attachment) => {
    if (attachment.kind !== 'image') return;
    try {
      const image = await nativeImage.createThumbnailFromPath(attachment.path, { width: 1024, height: 1024 });
      if (image.isEmpty()) return;
      const jpeg = image.toJPEG(82);
      attachment.preview = jpeg.length ? `data:image/jpeg;base64,${jpeg.toString('base64')}` : image.toDataURL();
    } catch { /* optional preview */ }
  }));
}

function ensureWindowOnVisibleDisplay(win: BrowserWindow): void {
  if (win.isDestroyed() || win.isFullScreen()) return;
  const bounds = win.getBounds();
  const displays = screen.getAllDisplays();
  if (!displays.length) return;
  const visible = displays.some(({ workArea }) => (
    bounds.x + bounds.width > workArea.x + 80
    && bounds.x < workArea.x + workArea.width - 80
    && bounds.y + bounds.height > workArea.y + 48
    && bounds.y < workArea.y + workArea.height - 48
  ));
  if (visible) return;
  const workArea = screen.getPrimaryDisplay().workArea;
  const width = Math.min(Math.max(bounds.width, WINDOW_MIN.width), workArea.width);
  const height = Math.min(Math.max(bounds.height, WINDOW_MIN.height), workArea.height);
  const x = Math.round(workArea.x + Math.max(0, (workArea.width - width) / 2));
  const y = Math.round(workArea.y + Math.max(0, (workArea.height - height) / 2));
  win.setBounds({ x, y, width, height });
}

function showMainWindow(): void {
  if (!mainWindow || mainWindow.isDestroyed()) createWindow();
  if (!mainWindow) return;
  windowParker.cancel();
  if (process.platform === 'darwin') app.show();
  if (mainWindow.isMinimized()) mainWindow.restore();
  ensureWindowOnVisibleDisplay(mainWindow);
  mainWindow.show();
  if (process.platform === 'darwin') app.focus({ steal: true });
  mainWindow.focus();
}
/** The tray outlives the window: closing the window only hides it, so the icon must always exist. */
function ensureTray(): void {
  if (tray) return;
  try {
    const iconName = process.platform === 'darwin' ? 'trayTemplate.png' : 'logo.png';
    const icon = nativeImage.createFromPath(path.join(__dirname, iconName));
    if (icon.isEmpty()) throw new Error(`Could not load ${iconName}`);
    tray = new Tray(icon);
    tray.setToolTip('core-ai-desktop');
    tray.on('click', showMainWindow);
    tray.setContextMenu(Menu.buildFromTemplate([
      { label: 'Open core-ai-desktop', click: showMainWindow },
      {
        label: 'Scheduled tasks',
        click: () => {
          showMainWindow();
          void mainWindow?.webContents.executeJavaScript("window.dispatchEvent(new CustomEvent('coreai-nav-go', { detail: 'schedules' }))");
        },
      },
      { type: 'separator' },
      { label: 'Quit', click: () => app.quit() },
    ]));
  } catch (error) {
    // Without a tray the window must keep quitting on close, so the app is never left unreachable.
    console.error(`[tray] could not create the tray icon: ${error instanceof Error ? error.message : String(error)}`);
  }
}

function configureBackgroundScheduling(): void {
  if (!settings.backgroundScheduling) {
    scheduleWaker?.stop();
    scheduleWaker = null;
    return;
  }
  if (!scheduleWaker && supervisor) {
    scheduleWaker = new ScheduleWaker({
      knownWorkspaces: () => [...(settings.workspaces ?? []), defaultWorkspacePath()],
      schedulesFile: schedulesFile(),
      sessionFileExists: (workspace, sessionId) => sessionExistsInDir(sessionsDirOf(workspace), sessionId),
      isRunning: (workspace) => supervisor?.isRunning(workspace) ?? false,
      ensureRunning: (workspace) => supervisor?.ensureRunning(workspace, settings.approvalPolicy ?? 'ask') ?? Promise.resolve(),
      onError: (message) => console.error(`[schedule-waker] ${message}`),
    });
    scheduleWaker.start();
  }
}
const approvalNotifier = new ApprovalNotifier({
  isWindowFocused: () => Boolean(mainWindow && !mainWindow.isDestroyed() && mainWindow.isVisible() && !mainWindow.isMinimized() && mainWindow.isFocused()),
  notify: (alert) => {
    if (quitting || settings.systemNotifications === false || !Notification.isSupported()) return;
    const notification = new Notification({ title: alert.title, body: alert.body });
    const release = (): void => { shownSystemNotifications.delete(notification); };
    shownSystemNotifications.add(notification);
    if (shownSystemNotifications.size > 50) {
      const oldest = shownSystemNotifications.values().next().value;
      if (oldest) shownSystemNotifications.delete(oldest);
    }
    notification.on('close', release);
    notification.on('failed', release);
    notification.on('click', () => {
      release();
      showMainWindow();
      send('approvals:focus', { approvalId: alert.approvalId, workspace: alert.workspace, sessionId: alert.sessionId });
    });
    notification.show();
  },
  flashFrame: (flag) => {
    if (mainWindow && !mainWindow.isDestroyed()) mainWindow.flashFrame(flag);
  },
  bounceDock: () => {
    if (process.platform === 'darwin') app.dock?.bounce('informational');
  },
});

const waitingApprovals = new WaitingApprovals(() => {
  const current = waitingApprovals.list();
  send('approvals:waiting', approvalsForWindow());
  approvalNotifier.update(current);
  channelBridge?.onApprovalsWaiting(current);
});

function approvalsForWindow(): Array<WaitingApproval & { title: string | null }> {
  return waitingApprovals.list().map((approval) => ({ ...approval, title: readSessionTitle(approval.workspace, approval.sessionId) }));
}

/** The user continued a session by hand: whoever watches the interrupted run watches its continuation from now on. */
function followManualContinue(workspace: string, result: Record<string, unknown> | null): void {
  if (result?.status !== 'continued') return;
  const taskRun = (result.taskRun ?? {}) as Record<string, unknown>;
  void subscriptionService?.followContinuation({
    workspace,
    sessionId: String(result.sessionId ?? ''),
    interruptedRunId: String(result.interruptedRunId ?? ''),
    taskRunId: String(taskRun.taskRunId ?? ''),
    runGeneration: Number(taskRun.runGeneration ?? 0),
  }).catch((error: Error) => console.error(`[observations] watch did not follow the continued run: ${error.message}`))
    // the continued run may have ended before every watch was moved
    .finally(() => subscriptionService?.runsSettled());
}

/** Continues what the last app run left unfinished, and what an engine restart cuts off while the app runs. */
function startRunResumer(ledger: RunLedger): void {
  const leftovers = ledger.list();
  runResumer = new RunResumer({
    ledger,
    enabled: () => settings.continueInterrupted !== false,
    workspaceExists: (workspace) => existsSync(workspace),
    startEngine: async (workspace) => {
      if (!supervisor) throw new Error('engine supervisor not ready');
      await supervisor.ensureRunning(workspace, settings.approvalPolicy ?? 'ask');
      return supervisor.capabilities(workspace);
    },
    callEngine: (workspace, method, params) => {
      if (!supervisor) return Promise.reject(new Error('engine supervisor not ready'));
      return supervisor.call(workspace, method, params, settings.approvalPolicy ?? 'ask');
    },
    sessionTitle: (workspace, sessionId) => readSessionTitle(workspace, sessionId),
    onContinued: (run) => subscriptionService?.followContinuation(run),
    onReport: (report) => send('runs:resumed', report),
    onSettled: () => subscriptionService?.runsSettled(),
    log: (line) => console.log(`[resume] ${line}`),
  });
  if (leftovers.length > 0) setTimeout(() => void runResumer?.resume(leftovers), RESUME_DELAY_MS);
}

function remoteConversationClient(): RemoteConversationClient {
  if (!remoteConversations) {
    remoteConversations = new RemoteConversationClient({
      loadEntries: () => loadAuthEntries(),
      onPush: (event) => { if (mainWindow && !mainWindow.isDestroyed()) mainWindow.webContents.send('remote:push', event); },
    });
  }
  return remoteConversations;
}

/** Home data always reads the stored login at call time, so a fresh sign-in needs no restart. */
function homeDataClient(): HomeDataClient {
  if (!homeData) homeData = new HomeDataClient({ loadEntries: () => loadAuthEntries() });
  return homeData;
}

/** Workspaces the renderer may open sessions in, as the user opened them. */
function openableWorkspaces(): string[] {
  return [...new Set([...(settings.workspaces ?? []), defaultWorkspacePath()])].filter((workspace) => existsSync(workspace));
}

function createUsageTracker(): UsageTracker {
  return new UsageTracker({
    store: UsageStore.open(path.join(app.getPath('userData'), 'usage', 'usage.db')),
    home: os.homedir(),
    knownWorkspaces: openableWorkspaces,
    sessionTitle: (workspace, sessionId) => readSessionTitle(workspace, sessionId),
    isRunning: (workspace, sessionId) => providerRunningSessions.get(workspace)?.has(sessionId) === true,
    defaultConnection: () => effectiveDefaultConnection(loadProviderStore().store, authStatus().loggedIn).connectionId,
    // A signed-in server can offer any model, so nothing rules it out as the one that served it.
    connectionsOffering: (model) => authStatus().loggedIn ? [] : loadProviderStore().store.profiles
      .filter((profile) => profile.models.includes(model) || profile.defaultModel === model)
      .map((profile) => profile.id),
    connectionLabel: (connectionId) => connectionId === 'server'
      ? 'core-ai server'
      : resolveProfile(loadProviderStore().store, connectionId)?.label || null,
    onChanged: () => send('usage:changed', {}),
    log: (line) => console.log(`[usage] ${line}`),
  });
}

function startToolUsageWorker(): WorkerHandle {
  const child = utilityProcess.fork(
    path.join(__dirname, 'toolUsageWorker.js'),
    [path.join(app.getPath('userData'), 'usage', 'tools.db')],
    { serviceName: 'core-ai usage reader' },
  );
  return {
    postMessage: (message) => child.postMessage(message),
    onMessage: (listener) => child.on('message', listener),
    onExit: (listener) => child.on('exit', listener),
    kill: () => child.kill(),
  };
}

/** Turn boundaries are the only moments the ledger can change. */
function trackUsage(method: string, params: Record<string, unknown>): void {
  if (method !== 'session/event' && method !== 'status_change') return;
  const event = params.event && typeof params.event === 'object' ? params.event as Record<string, unknown> : null;
  const type = method === 'status_change' ? method : event?.type;
  if (type === 'status_change' || type === 'turn_complete' || type === 'error') usageTracker?.schedule();
}

const REMOTE_ATTACHMENT_TYPES = new Set(['IMAGE', 'VIDEO', 'PDF', 'FILE']);

/** Rejects rows that could not have come from uploadAttachment; the renderer is not a data source here. */
function normalizeRemoteAttachments(raw: unknown): RemoteAttachment[] {
  if (!Array.isArray(raw)) return [];
  const attachments: RemoteAttachment[] = [];
  for (const value of raw) {
    if (!value || typeof value !== 'object') continue;
    const row = value as Record<string, unknown>;
    const type = String(row.type ?? '').toUpperCase();
    const category = String(row.category ?? '');
    const container = String(row.container ?? '');
    const blobName = String(row.blobName ?? '');
    if (!REMOTE_ATTACHMENT_TYPES.has(type)) continue;
    if (category !== 'multimodal' && category !== 'sandbox') continue;
    if (!container || !blobName) continue;
    attachments.push({
      url: String(row.url ?? ''),
      type: type as RemoteAttachment['type'],
      fileName: String(row.fileName ?? ''),
      contentType: String(row.contentType ?? ''),
      category,
      container,
      blobName,
    });
  }
  return attachments;
}

/** Everything the sidebar menus change about projects and archived sessions. */
function registerProjectIpc(): void {
  const guarded = (channel: string, action: (workspace: string, ...args: unknown[]) => ActionResult): void => {
    ipcMain.handle(channel, (event, workspace: unknown, ...args: unknown[]): ActionResult => {
      if (!isMainFrameSender(event)) return { ok: false, error: 'only available from the app window' };
      if (typeof workspace !== 'string' || !isKnownWorkspace(workspace)) return { ok: false, error: 'unknown workspace' };
      return action(workspace, ...args);
    });
  };
  guarded('workspace:pin', (workspace, pinned) => {
    if (pinned === true && !existsSync(workspace)) return { ok: false, error: 'its folder does not exist' };
    Object.assign(settings, pinProject(settings, workspace, pinned === true));
    saveSettings();
    return { ok: true };
  });
  guarded('workspace:remove', (workspace) => {
    if (sameWorkspace(workspace, defaultWorkspacePath())) return { ok: false, error: 'today’s default project always stays in the list' };
    const busy = busyReason(workspace);
    if (busy) return { ok: false, error: busy };
    beforeRemoval.set(normalizeWorkspaceKey(workspace), normalizeProjects(settings));
    Object.assign(settings, removeProject(settings, workspace));
    saveSettings();
    return { ok: true };
  });
  ipcMain.handle('workspace:undoRemove', (event, workspace: unknown): ActionResult => {
    const before = isMainFrameSender(event) && typeof workspace === 'string' && workspace
      ? beforeRemoval.get(normalizeWorkspaceKey(workspace)) : undefined;
    if (!before) return { ok: false, error: 'it was not removed since the app started' };
    Object.assign(settings, restoreProject(settings, before, workspace as string));
    saveSettings();
    return { ok: true };
  });
  guarded('session:archive', (workspace, sessionId, archive) => {
    if (typeof sessionId !== 'string' || !sessionId || !archivedSessions) return { ok: false, error: 'unknown conversation' };
    if (archive !== true) {
      if (!archivedSessions.restore(sessionId)) return { ok: false, error: 'the change could not be saved' };
      restoredSessions.add(sessionId);
      return { ok: true };
    }
    const busy = busyReason(workspace, sessionId);
    if (busy) return { ok: false, error: busy };
    if (!sessionExistsInDir(sessionsDirOf(workspace), sessionId)) return { ok: false, error: 'it has not been saved yet' };
    return archivedSessions.add(sessionId, readSessionTitle(workspace, sessionId)) ? { ok: true } : { ok: false, error: 'the change could not be saved' };
  });
  ipcMain.handle('session:busy', (event, workspace: unknown, sessionId: unknown): boolean =>
    isMainFrameSender(event) && typeof workspace === 'string' && typeof sessionId === 'string' && sessionId !== ''
      && busyReason(workspace, sessionId) !== null);
}

function registerIpc(): void {
  registerProjectIpc();
  ipcMain.handle('app:info', () => ({
    enginePath: resolveEnginePath(), engineExists: existsSync(resolveEnginePath()), desktopVersion: clientVersion,
    engineVersion: readEngineManifest(resolveEnginePath())?.version ?? null,
    electron: process.versions.electron, node: process.versions.node, userData: app.getPath('userData'), homedir: os.homedir(),
    defaultWorkspacePath: defaultWorkspacePath(), defaultExists: existsSync(defaultWorkspacePath()), startupWorkspace: resolveStartupWorkspace(),
    schedulesFile: schedulesFile(), packaged: app.isPackaged, platform: process.platform,
  }));
  ipcMain.handle('settings:get', () => settings);
  ipcMain.handle('settings:set', async (_event, patch: DesktopSettings) => {
    const previousPolicy = settings.approvalPolicy ?? 'ask';
    const previousSdkBroker = settings.sdkBrokerEnabled === true;
    settings = { ...settings, ...patch };
    if (!isChatBackgroundFile(settings.chatBackgroundImage)) {
      delete settings.chatBackgroundImage;
      delete settings.chatBackgroundName;
    }
    if (typeof settings.chatBackgroundName !== 'string') delete settings.chatBackgroundName;
    migrateChatBackgroundDefaults(settings);
    settings.chatBackgroundOpacity = normalizeChatBackgroundOpacity(settings.chatBackgroundOpacity);
    settings.chatMessageOpacity = normalizeChatMessageOpacity(settings.chatMessageOpacity);
    if (patch.chatLinkTarget !== undefined) settings.chatLinkTarget = normalizeLinkTarget(patch.chatLinkTarget);
    if (patch.notifyTarget !== undefined) settings.notifyTarget = normalizeNotifyTarget(patch.notifyTarget);
    if (patch.notifySessions !== undefined) settings.notifySessions = normalizeNotifySessions(patch.notifySessions);
    if (patch.systemNotifications !== undefined) settings.systemNotifications = patch.systemNotifications !== false;
    if (typeof patch.backgroundScheduling === 'boolean') configureBackgroundScheduling();
    if (typeof patch.launchAtLogin === 'boolean') applyLaunchAtLogin();
    if (typeof patch.autoUpdate === 'boolean') updateService?.setAutoDownload(patch.autoUpdate);
    saveSettings();
    applyColorScheme();
    let skillsChanged = false;
    if (typeof patch.browserSkillEnabled === 'boolean') {
      const result = patch.browserSkillEnabled ? builtinSkills?.install('browser-use') : builtinSkills?.remove('browser-use');
      if (result && !result.ok) console.error(`[skills] browser-use: ${result.detail}`);
      skillsChanged = true;
    }
    if (typeof patch.channelsSkillEnabled === 'boolean') {
      const result = patch.channelsSkillEnabled ? builtinSkills?.install('ocg') : builtinSkills?.remove('ocg');
      if (result && !result.ok) console.error(`[skills] ocg: ${result.detail}`);
      skillsChanged = true;
    }
    if (skillsChanged) await supervisor?.shutdownAll();
    const nextPolicy = settings.approvalPolicy ?? 'ask';
    if (settings.lastWorkspace && (nextPolicy !== previousPolicy
        || (settings.sdkBrokerEnabled === true) !== previousSdkBroker)) {
      await supervisor?.restart(settings.lastWorkspace);
    }
    return settings;
  });
  ipcMain.handle('chatBackground:pick', async () => {
    const parent = mainWindow && !mainWindow.isDestroyed() ? mainWindow : null;
    const source = await chooseChatBackgroundFile(parent);
    if (!source) return { ok: true, canceled: true, settings };
    try {
      const previous = settings.chatBackgroundImage;
      const dir = chatBackgroundDir();
      const staged = stageChatBackground(source, dir);
      settings.chatBackgroundImage = staged.image;
      settings.chatBackgroundName = staged.name;
      settings.chatBackgroundOpacity = normalizeChatBackgroundOpacity(settings.chatBackgroundOpacity);
      settings.chatMessageOpacity = normalizeChatMessageOpacity(settings.chatMessageOpacity);
      saveSettings();
      if (previous && previous !== staged.image) removeChatBackground(previous, dir);
      return { ok: true, settings };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error), settings };
    }
  });
  ipcMain.handle('chatBackground:clear', () => {
    const previous = settings.chatBackgroundImage;
    delete settings.chatBackgroundImage;
    delete settings.chatBackgroundName;
    saveSettings();
    removeChatBackground(previous, chatBackgroundDir());
    return { ok: true, settings };
  });
  ipcMain.handle('workspace:choose', async () => {
    // The folders of earlier default projects are inside ~/.core-ai, which the picker leaves out otherwise.
    const result = await dialog.showOpenDialog({ properties: ['openDirectory', 'showHiddenFiles'] });
    if (result.canceled || !result.filePaths.length) return null;
    rememberWorkspace(result.filePaths[0]);
    return settings.lastWorkspace;
  });
  ipcMain.handle('workspace:trust', async (event, workspace: string) => {
    if (!isMainFrameSender(event) || !isKnownWorkspace(workspace) || !supervisor) return null;
    return supervisor.ensureTrustState(workspace, settings.approvalPolicy ?? 'ask').catch(() => null);
  });
  ipcMain.handle('workspace:setTrust', async (event, workspace: string, trusted: boolean) => {
    if (!isMainFrameSender(event)) return { ok: false, error: 'workspace trust is only available from the app window' };
    if (typeof workspace !== 'string' || !workspace || !supervisor || !workspaceTrustStore) {
      return { ok: false, error: 'workspace trust is not available' };
    }
    if (!isKnownWorkspace(workspace)) return { ok: false, error: 'unknown workspace' };
    const activeSupervisor = supervisor;
    const trustStore = workspaceTrustStore;
    try {
      return await activeSupervisor.withLifecycleLock(workspace, async () => {
        const wasRunning = activeSupervisor.isRunning(workspace);
        if (wasRunning) {
          const quiesce = await activeSupervisor.quiesce(workspace, 3_000);
          if (quiesce.status === 'busy') {
            return { ok: false, error: 'Cannot change workspace trust while a turn is running' };
          }
        }
        if (!trusted) {
          const existingKey = activeSupervisor.trustState(workspace)?.key;
          const desktopMode = existingKey
            ? existingKey.endsWith('#desktop-mcp')
            : await desktopMcpSupported(resolveEnginePath());
          const revokeKey = existingKey ?? (desktopMode
            ? `${canonicalWorkspaceKey(workspace)}#desktop-mcp`
            : canonicalWorkspaceKey(workspace));
          try {
            await trustStore.revoke(revokeKey);
          } catch (error) {
            if (wasRunning) await activeSupervisor.resumeIntake(workspace);
            throw error;
          }
          // Dispose immediately so MCP child processes stop now, then refresh restricted trust state.
          await activeSupervisor.restart(workspace);
          const restricted = await activeSupervisor.ensureTrustState(workspace, settings.approvalPolicy ?? 'ask').catch(() => null);
          return { ok: true, trust: restricted };
        }
        const current = activeSupervisor.trustState(workspace)
          ?? await activeSupervisor.ensureTrustState(workspace, settings.approvalPolicy ?? 'ask');
        if (!current) {
          if (wasRunning) await activeSupervisor.resumeIntake(workspace);
          return { ok: false, error: 'the engine did not report a trust state' };
        }
        try {
          await trustStore.trust(current.key, current.fingerprint);
        } catch (error) {
          if (wasRunning) await activeSupervisor.resumeIntake(workspace);
          throw error;
        }
        await activeSupervisor.restart(workspace);
        const next = await activeSupervisor.ensureTrustState(workspace, settings.approvalPolicy ?? 'ask').catch(() => null);
        return { ok: true, trust: next };
      });
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('workspace:default', () => defaultWorkspace());
  ipcMain.handle('mcp:list', async (event, workspace: string) => {
    if (!isMainFrameSender(event) || !mcpService || !isKnownWorkspace(workspace)) {
      return { ok: false, error: 'MCP settings are only available from the app window' };
    }
    try {
      return { ok: true, ...(await mcpService.list(workspace)) };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('mcp:save', async (event, workspace: string, request: Record<string, unknown>) => {
    if (!isMainFrameSender(event) || !mcpService || !isKnownWorkspace(workspace)) {
      return { ok: false, error: 'MCP settings are only available from the app window' };
    }
    try {
      const result = await mcpService.save(workspace, request as unknown as Parameters<McpService['save']>[1]);
      return { ok: true, ...result };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('mcp:setEnabled', async (event, workspace: string, id: string, enabled: boolean) => {
    if (!isMainFrameSender(event) || !mcpService || !isKnownWorkspace(workspace)) {
      return { ok: false, error: 'MCP settings are only available from the app window' };
    }
    try {
      return { ok: true, ...(await mcpService.setEnabled(workspace, String(id ?? ''), enabled === true)) };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('mcp:remove', async (event, workspace: string, id: string) => {
    if (!isMainFrameSender(event) || !mcpService || !isKnownWorkspace(workspace)) {
      return { ok: false, error: 'MCP settings are only available from the app window' };
    }
    try {
      return { ok: true, ...(await mcpService.remove(workspace, String(id ?? ''))) };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('mcp:status', async (event, workspace: string) => {
    if (!isMainFrameSender(event) || !mcpService || !isKnownWorkspace(workspace)) {
      return { ok: false, error: 'MCP settings are only available from the app window' };
    }
    try {
      return { ok: true, status: await mcpService.status(workspace) };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('mcp:test', async (event, workspace: string, name: string, targetRevision?: number) => {
    if (!isMainFrameSender(event) || !mcpService || !isKnownWorkspace(workspace)) {
      return { ok: false, error: 'MCP settings are only available from the app window' };
    }
    try {
      const revision = typeof targetRevision === 'number' && Number.isFinite(targetRevision) ? targetRevision : undefined;
      return { ok: true, result: await mcpService.test(workspace, String(name ?? ''), revision) };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('mcp:importPreview', async (event, workspace: string) => {
    if (!isMainFrameSender(event) || !isKnownWorkspace(workspace)) {
      return { ok: false, error: 'MCP import is only available from the app window' };
    }
    try {
      return { ok: true, sources: await previewImports(workspace) };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('mcp:import', async (event, workspace: string, request: { servers?: unknown; mode?: unknown }) => {
    if (!isMainFrameSender(event) || !mcpService || !isKnownWorkspace(workspace)) {
      return { ok: false, error: 'MCP import is only available from the app window' };
    }
    const mode = request?.mode === 'replace' || request?.mode === 'rename' ? request.mode : 'skip';
    const servers = Array.isArray(request?.servers) ? request.servers : [];
    const drafts = servers
      .filter((entry): entry is { name: string; config: Record<string, unknown> } =>
        Boolean(entry) && typeof entry === 'object'
        && typeof (entry as { name?: unknown }).name === 'string'
        && Boolean((entry as { config?: unknown }).config) && typeof (entry as { config?: unknown }).config === 'object')
      .map((entry) => ({
        name: entry.name.trim(),
        config: entry.config,
        enabled: true,
      }))
      .filter((draft) => draft.name.length > 0);
    if (drafts.length === 0) return { ok: false, error: 'nothing to import' };
    try {
      return { ok: true, ...(await mcpService.importServers(workspace, drafts, mode)) };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('workspaces:summaries', () => buildWorkspaceSummaries());
  ipcMain.handle('auth:status', () => authStatus());
  ipcMain.handle('auth:servers', () => listAuthServers());
  ipcMain.handle('auth:switch', async (_event, serverUrl: string) => {
    const normalized = normalizeServerUrl(serverUrl ?? '');
    if (!normalized) throw new Error('invalid server url');
    const entries = loadAuthEntries();
    if (!entries.some((entry) => normalizeServerUrl(entry.server_url) === normalized)) {
      throw new Error(`environment is not signed in: ${normalized}`);
    }
    writeAuthEntries(withActive(entries, normalized));
    remoteConversations?.close();
    providerRunningSessions.clear();
    providerPendingReload.clear();
    await supervisor?.shutdownAll();
    const next = authStatus();
    notifyProvidersChanged('auth:switch');
    return next;
  });
  ipcMain.handle('auth:login', async (_event, serverUrl: string, insecure: boolean) => {
    const normalized = normalizeServerUrl(serverUrl ?? '');
    if (!normalized) throw new Error('invalid server url');
    return loginViaBrowser(normalized, insecure === true);
  });
  ipcMain.handle('auth:loginWithKey', async (_event, serverUrl: string, apiKey: string, insecure: boolean) => {
    const normalized = normalizeServerUrl(serverUrl ?? '');
    if (!normalized || !apiKey?.trim()) throw new Error('invalid server url or empty api key');
    return loginWithApiKey(normalized, apiKey.trim(), insecure === true);
  });
  ipcMain.handle('auth:setInsecure', (_event, serverUrl: string, insecure: boolean) => {
    const normalized = normalizeServerUrl(serverUrl ?? '');
    if (!normalized) throw new Error('invalid server url');
    return setAuthInsecure(normalized, insecure === true);
  });
  ipcMain.handle('auth:logout', async () => {
    const active = activeAuthEntry(loadAuthEntries());
    if (!active) return authStatus();
    const confirm = await dialog.showMessageBox({
      type: 'question', buttons: ['Sign out', 'Cancel'], defaultId: 1, cancelId: 1,
      message: `Sign out of ${active.server_url}?`, detail: 'The saved credential will be deleted. The CLI and this app share the same sign-in.',
    });
    if (confirm.response !== 0) return { ...authStatus(), canceled: true };
    removeAuthEntries(active.server_url);
    remoteConversations?.close();
    providerRunningSessions.clear();
    providerPendingReload.clear();
    await supervisor?.shutdownAll();
    const next = authStatus();
    notifyProvidersChanged('auth:logout');
    return next;
  });
  ipcMain.handle('providers:list', () => providerListView());
  ipcMain.handle('providers:save', async (_event, payload: { profile: ProviderDraft; apiKey?: string | null; clearApiKey?: boolean; makeDefault?: boolean }) => {
    try {
      const loaded = loadProviderStore();
      if (loaded.error) return { ok: false, error: loaded.error };
      const store = loaded.store;
      const profile = upsertProfile(store, payload.profile, payload.apiKey, payload.clearApiKey === true);
      const signedIn = authStatus().loggedIn;
      if (payload.makeDefault === true && !usableProviderDefault(store.default, (id) => store.profiles.some((item) => item.id === id), signedIn)) {
        store.default = profile.id;
      }
      saveProviderStore(store);
      const reloadState = await reloadEnginesForProviderChange();
      notifyProvidersChanged('save', reloadState);
      return { ok: true, reloadState, profile: toProfileView(profile), ...providerListView() };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('providers:delete', async (_event, id: string) => {
    try {
      const loaded = loadProviderStore();
      if (loaded.error) return { ok: false, error: loaded.error };
      const store = loaded.store;
      deleteProfile(store, String(id ?? ''));
      if (!usableProviderDefault(store.default, (item) => store.profiles.some((profile) => profile.id === item), authStatus().loggedIn)) {
        store.default = fallbackConnection(store, authStatus().loggedIn);
      }
      saveProviderStore(store);
      const reloadState = await reloadEnginesForProviderChange();
      notifyProvidersChanged('delete', reloadState);
      return { ok: true, reloadState, ...providerListView() };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('providers:setDefault', (_event, connectionId: string, model?: string | null) => changeDefault(connectionId, model, false));
  ipcMain.handle('providers:setNewChat', (_event, connectionId: string, model?: string | null) => changeDefault(connectionId, model, true));
  ipcMain.handle('providers:rename', async (_event, payload: { id: string; newId: string; clearReasoningEffortMap?: boolean; addLegacyAlias?: boolean; newPreset?: string | null; newLabel?: string }) => {
    try {
      const loaded = loadProviderStore();
      if (loaded.error) return { ok: false, error: loaded.error };
      const store = loaded.store;
      const renamed = renameProfile(store, String(payload?.id ?? ''), String(payload?.newId ?? ''), {
        clearReasoningEffortMap: payload?.clearReasoningEffortMap === true,
        addLegacyAlias: payload?.addLegacyAlias !== false,
        newPreset: payload?.newPreset,
        newLabel: payload?.newLabel,
      });
      saveProviderStore(store);
      const reloadState = await reloadEnginesForProviderChange();
      notifyProvidersChanged('rename', reloadState);
      return { ok: true, reloadState, profile: toProfileView(renamed), ...providerListView() };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('providers:test', async (_event, payload: { id?: string; baseUrl?: string; apiKey?: string | null }) => {
    const loaded = loadProviderStore();
    const targetId = String(payload?.id ?? '').toLowerCase();
    const baseUrl = payload?.baseUrl || loaded.store.profiles.find((profile) => profile.id.toLowerCase() === targetId)?.baseUrl || '';
    const apiKey = payload?.apiKey?.trim() ? payload.apiKey.trim() : savedProviderKey(loaded.store, payload?.id);
    return probeModels(baseUrl, apiKey);
  });
  ipcMain.handle('providers:discover', async (_event, payload: { id?: string; baseUrl?: string; apiKey?: string | null }) => {
    const loaded = loadProviderStore();
    const targetId = String(payload?.id ?? '').toLowerCase();
    const baseUrl = payload?.baseUrl || loaded.store.profiles.find((profile) => profile.id.toLowerCase() === targetId)?.baseUrl || '';
    const apiKey = payload?.apiKey?.trim() ? payload.apiKey.trim() : savedProviderKey(loaded.store, payload?.id);
    return probeModels(baseUrl, apiKey);
  });
  ipcMain.handle('providers:reset', async () => {
    try {
      const file = providersFile();
      if (existsSync(file)) renameSync(file, `${file}.bad-${Date.now()}`);
      saveProviderStore(blankStore());
      const reloadState = await reloadEnginesForProviderChange();
      notifyProvidersChanged('reset', reloadState);
      return { ok: true, reloadState, ...providerListView() };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('engine:capabilities', async (event, workspace: string) => {
    if (!isMainFrameSender(event)) return [];
    const target = String(workspace ?? '');
    if (!target || !supervisor || !isKnownWorkspace(target)) return [];
    // The window just opened this workspace: the IM bridge's default route follows it.
    rememberWorkspace(target);
    try {
      if (!supervisor.isRunning(target)) await supervisor.ensureRunning(target, settings.approvalPolicy ?? 'ask');
      return supervisor.capabilities(target);
    } catch (error) {
      console.error(`[engine] capabilities probe failed: ${error instanceof Error ? error.message : String(error)}`);
      return [];
    }
  });
  ipcMain.handle('engine:restart', async (event, workspace: string) => {
    if (!isMainFrameSender(event) || !isKnownWorkspace(workspace)) return;
    rememberWorkspace(workspace);
    await supervisor?.restart(workspace);
  });
  ipcMain.handle('attachments:pick', async () => {
    const preset = process.env.COREAI_TEST_PICK_FILES;
    if (preset) return { paths: preset.split(';').map((entry) => entry.trim()).filter(Boolean) };
    const options = { title: 'Attach files', properties: ['openFile', 'multiSelections'] as Array<'openFile' | 'multiSelections'>, filters: ATTACHMENT_FILTERS };
    const result = mainWindow ? await dialog.showOpenDialog(mainWindow, options) : await dialog.showOpenDialog(options);
    return { paths: result.canceled ? [] : result.filePaths };
  });
  ipcMain.handle('attachments:check', (_event, paths: string[]) =>
    checkAttachments(Array.isArray(paths) ? paths.filter((entry): entry is string => typeof entry === 'string' && entry.trim().length > 0) : []));
  ipcMain.handle('attachments:stage', async (_event, sessionId: string, paths: string[]) => {
    const id = String(sessionId ?? '').trim();
    if (!id) return { attachments: [], skipped: [{ name: '', reason: 'no session is open yet' }] };
    const files = Array.isArray(paths) ? paths.filter((entry): entry is string => typeof entry === 'string' && entry.trim().length > 0) : [];
    const result = await stageAttachments(stagingRoot(), id, files);
    await attachPreviews(result.attachments);
    return result;
  });
  ipcMain.handle('attachments:stageBuffers', async (_event, sessionId: string, entries: StagedBufferInput[]) => {
    const id = String(sessionId ?? '').trim();
    if (!id) return { attachments: [], skipped: [{ name: '', reason: 'no session is open yet' }] };
    const inputs = Array.isArray(entries) ? entries : [];
    const result = await stageBuffers(stagingRoot(), id, inputs);
    await attachPreviews(result.attachments);
    return result;
  });
  ipcMain.handle('attachments:remove', async (_event, stagedPath: string) => removeStaged(stagingRoot(), String(stagedPath ?? '')));
  ipcMain.handle('browser:start', async (_event, url?: string) => browserManager?.start(url) ?? null);
  ipcMain.handle('browser:stop', async () => browserManager?.stop() ?? null);
  ipcMain.handle('browser:status', () => browserManager?.status() ?? null);
  ipcMain.handle('browser:setBounds', (_event, bounds: unknown) => browserManager?.setBounds(isBounds(bounds) ? bounds : null));
  ipcMain.handle('browser:navigate', (_event, url: string) => browserManager?.navigate(String(url ?? '')) ?? null);
  ipcMain.handle('browser:back', () => browserManager?.goBack() ?? null);
  ipcMain.handle('browser:forward', () => browserManager?.goForward() ?? null);
  ipcMain.handle('browser:reload', () => browserManager?.reload() ?? null);
  ipcMain.handle('browser:stopLoading', () => browserManager?.stopLoading() ?? null);
  ipcMain.handle('browser:newTab', (_event, url?: string) => browserManager?.newTab(url) ?? null);
  ipcMain.handle('browser:closeTab', (_event, id: string) => browserManager?.closeTab(String(id ?? '')) ?? null);
  ipcMain.handle('browser:selectTab', (_event, id: string) => browserManager?.selectTab(String(id ?? '')) ?? null);
  ipcMain.handle('computer:status', async () => {
    if (!cuaManager) return null;
    const status = await cuaManager.status(settings.computerUse === true);
    const latest = await latestCuaVersion();
    return {
      ...status,
      cli: {
        ...status.cli,
        latest,
        updateAvailable: status.cli.present && isNewerVersion(latest, status.cli.version),
      },
    };
  });
  ipcMain.handle('computer:installCli', () => cuaManager?.installCli() ?? { ok: false, detail: 'computer use manager unavailable' });
  ipcMain.handle('computer:updateCli', () => cuaManager?.updateCli() ?? { ok: false, detail: 'computer use manager unavailable' });
  ipcMain.handle('computer:enable', async () => {
    if (!cuaManager) return { ok: false, steps: [] };
    const result = await cuaManager.enable();
    if (result.ok) {
      settings.computerUse = true;
      saveSettings();
      const skill = builtinSkills?.install('gui-automation');
      if (skill && !skill.ok) console.error(`[skills] gui-automation: ${skill.detail}`);
      await supervisor?.shutdownAll();
    }
    return result;
  });
  ipcMain.handle('computer:disable', async () => {
    settings.computerUse = false;
    saveSettings();
    const skill = builtinSkills?.remove('gui-automation');
    if (skill && !skill.ok) console.error(`[skills] gui-automation: ${skill.detail}`);
    await supervisor?.shutdownAll();
    return cuaManager?.status(false) ?? null;
  });
  ipcMain.handle('computer:removeService', async () => {
    if (!cuaManager) return { ok: false, detail: 'computer use manager unavailable' };
    const result = await cuaManager.removeService();
    if (result.ok) {
      settings.computerUse = false;
      saveSettings();
      const skill = builtinSkills?.remove('gui-automation');
      if (skill && !skill.ok) console.error(`[skills] gui-automation: ${skill.detail}`);
      await supervisor?.shutdownAll();
    }
    return result;
  });
  ipcMain.handle('builtinSkills:list', () => ({
    error: builtinSkills?.error ?? null,
    skills: builtinSkills?.list() ?? [],
  }));
  ipcMain.handle('builtinSkills:install', async (_event, name: string, force?: boolean) => {
    if (!builtinSkills) return { ok: false, changed: false, files: 0, detail: 'built-in skills manager unavailable' };
    const skillName = String(name ?? '');
    const result = force ? builtinSkills.restore(skillName) : builtinSkills.install(skillName);
    if (result.ok && skillName === 'browser-use') {
      settings.browserSkillEnabled = true;
      saveSettings();
    } else if (result.ok && skillName === 'ocg') {
      settings.channelsSkillEnabled = true;
      saveSettings();
    }
    if (result.changed) await supervisor?.shutdownAll();
    return result;
  });
  ipcMain.handle('builtinSkills:remove', async (_event, name: string) => {
    if (!builtinSkills) return { ok: false, changed: false, files: 0, detail: 'built-in skills manager unavailable' };
    const skillName = String(name ?? '');
    const result = builtinSkills.remove(skillName);
    if (result.ok && skillName === 'browser-use') {
      settings.browserSkillEnabled = false;
      saveSettings();
    } else if (result.ok && skillName === 'ocg') {
      settings.channelsSkillEnabled = false;
      saveSettings();
    }
    if (result.changed) await supervisor?.shutdownAll();
    return result;
  });
  ipcMain.handle('browser:toolStatus', () => browserUseStatus());
  ipcMain.handle('browser:installTool', async () => {
    const result = await installBrowserUse();
    if (result.ok) {
      const skill = builtinSkills?.install('browser-use');
      if (skill && !skill.ok) console.error(`[skills] browser-use: ${skill.detail}`);
      if (skill?.changed) await supervisor?.shutdownAll();
    }
    return { ...result, status: await browserUseStatus() };
  });
  ipcMain.handle('channels:status', () => ocgStatus());
  ipcMain.handle('channels:setEnabled', async (_event, enabled: boolean) => {
    const value = enabled === true;
    settings.channelsSkillEnabled = value;
    saveSettings();
    const result = value ? builtinSkills?.install('ocg') : builtinSkills?.remove('ocg');
    if (result && !result.ok) console.error(`[skills] ocg: ${result.detail}`);
    await supervisor?.shutdownAll();
    return { enabled: value, status: await ocgStatus(), skill: result ?? null };
  });
  ipcMain.handle('channels:installTool', async () => {
    const wasInstalled = resolveExecutable('ocg') !== null;
    const result = await installOcg();
    if (result.ok) {
      const skill = builtinSkills?.install('ocg');
      if (skill && !skill.ok) console.error(`[skills] ocg: ${skill.detail}`);
      if (skill?.changed) await supervisor?.shutdownAll();
      if (wasInstalled) {
        const restarted = await restartOcgDaemon();
        if (!restarted) {
          console.error('[channels] OCG daemon restart failed after install/update');
          result.detail = `${result.detail} (daemon restart failed)`;
        }
      }
    }
    return { ...result, status: await ocgStatus() };
  });
  ipcMain.handle('channels:adminOverview', async () => {
    ocgAdmin ??= new OcgHttpPort();
    const health = await ocgAdmin.health();
    if (!health.ok || (health.apiVersion ?? 0) < 1) {
      return { ok: false, error: health.error ?? 'OCG daemon does not advertise /ocg/v1' };
    }
    const listed = await adminChannelList();
    return {
      ok: true,
      version: health.version,
      agentType: health.agentType,
      mailbox: health.mailbox,
      channels: listed.channels,
      ...(listed.statusOnly ? { statusOnly: true } : {}),
      ...(listed.warning ? { warning: listed.warning } : {}),
    };
  });
  ipcMain.handle('channels:routeToDesktop', async (_event, channelId: string) => {
    ocgAdmin ??= new OcgHttpPort();
    return routeChannelToDesktop(String(channelId ?? ''), {
      run: (args, timeoutMs) => runOcg(args, timeoutMs),
      channels: async () => {
        const listed = await adminChannelList();
        return listed.ok
          ? { ok: true, data: { channels: listed.channels } }
          : { ok: false, error: listed.warning ?? 'OCG channel list unavailable' };
      },
      restartChannel: (id) => ocgAdmin!.restartChannel(id),
    });
  });
  ipcMain.handle('channels:adminOp', async (_event, channelId: string, op: string, accountId?: string) => {
    ocgAdmin ??= new OcgHttpPort();
    if (op === 'start') return ocgAdmin.startChannel(channelId, accountId);
    if (op === 'stop') return ocgAdmin.stopChannel(channelId, accountId);
    if (op === 'restart') return ocgAdmin.restartChannel(channelId, accountId);
    return { ok: false, error: `unknown channel operation: ${op}` };
  });
  ipcMain.handle('channels:loginStart', async (_event, channelId: string, accountId?: string) => {
    ocgAdmin ??= new OcgHttpPort();
    const result = await ocgAdmin.startLogin(channelId, accountId ?? 'default');
    if (!result.ok || !result.data) return result;
    let qrImage: string | undefined;
    try {
      qrImage = await QRCode.toDataURL(result.data.qrDataUrl, { width: 280, margin: 1 });
    } catch { /* the caller can still show the raw QR payload */ }
    return { ok: true, ...result.data, ...(qrImage ? { qrImage } : {}) };
  });
  ipcMain.handle('channels:loginStatus', async (_event, channelId: string, loginId: string) => {
    ocgAdmin ??= new OcgHttpPort();
    const result = await ocgAdmin.loginStatus(channelId, loginId);
    return result.ok ? { ok: true, ...result.data } : result;
  });
  ipcMain.handle('channels:loginCancel', async (_event, channelId: string, loginId: string) => {
    ocgAdmin ??= new OcgHttpPort();
    const result = await ocgAdmin.cancelLogin(channelId, loginId);
    return result.ok ? { ok: true, ...result.data } : result;
  });
  ipcMain.handle('channels:bridgeStatus', (): ChannelBridgeState | null => channelBridge?.snapshot() ?? null);
  ipcMain.handle('channels:bridgeSetEnabled', (_event, enabled: boolean): ChannelBridgeState | null => {
    const value = enabled === true;
    settings.channelsBridgeEnabled = value;
    saveSettings();
    if (value) {
      setChannelKeepAwake(true);
      channelBridge?.start();
      void ensureOcgDaemon();
    } else {
      channelBridge?.stop();
      setChannelKeepAwake(false);
    }
    return channelBridge?.snapshot() ?? null;
  });
  ipcMain.handle('observations:list', (): Record<string, unknown> => {
    if (!subscriptionService) return { ok: false, error: 'WATCH_SERVICE_UNAVAILABLE' };
    return subscriptionService.listForUi();
  });
  ipcMain.handle('observations:cancel', (_event, watchId: string): Record<string, unknown> => {
    if (!subscriptionService) return { ok: false, error: 'WATCH_SERVICE_UNAVAILABLE' };
    return subscriptionService.cancelForUi(watchId);
  });
  ipcMain.handle('notifications:targets', async () => {
    await ensureOcgDaemon();
    const result = await ocgTargets();
    return result.ok
      ? { ok: true, targets: result.data?.targets ?? [] }
      : { ok: false, error: result.error ?? 'OCG targets are unavailable' };
  });
  ipcMain.handle('notifications:sessionGet', (_event, workspace: string, sessionId: string): boolean => {
    if (typeof workspace !== 'string' || !workspace || typeof sessionId !== 'string' || !sessionId) return false;
    return isNotifySessionEnabled(settings.notifySessions, workspace, sessionId);
  });
  ipcMain.handle('notifications:sessionSet', (_event, workspace: string, sessionId: string, enabled: boolean): boolean => {
    if (typeof workspace !== 'string' || !workspace || typeof sessionId !== 'string' || !sessionId) return false;
    settings.notifySessions = withNotifySession(settings.notifySessions, workspace, sessionId, enabled === true);
    saveSettings();
    return enabled === true;
  });
  ipcMain.handle('notifications:test', async () => {
    const target = settings.notifyTarget;
    if (!target) return { ok: false, error: 'Notification channel is not configured' };
    return sendOcgNotification(target, 'Notification test — core-ai-desktop');
  });
  // Turning the switch on must prove the channel; a failure is surfaced so the user can warm it up.
  ipcMain.handle('notifications:verify', async (_event, workspace?: string, sessionId?: string) => {
    const target = settings.notifyTarget;
    if (!target) return { ok: false, error: 'Notification channel is not configured' };
    const title = typeof workspace === 'string' && workspace && typeof sessionId === 'string' && sessionId
      ? readSessionTitle(workspace, sessionId)
      : null;
    return sendOcgNotification(target, notifyHandshakeText(title));
  });
  ipcMain.handle('approvals:waiting', () => approvalsForWindow());
  ipcMain.handle('runs:lastResumed', () => runResumer?.lastReport() ?? null);
  ipcMain.handle('update:status', () => updateService?.snapshot() ?? null);
  ipcMain.handle('update:check', async () => updateService?.check() ?? null);
  ipcMain.handle('update:download', async () => updateService?.download() ?? null);
  ipcMain.handle('update:install', async () => updateService?.install() ?? null);
  ipcMain.handle('update:runningSessions', () => countRunningSessions());
  ipcMain.handle('update:notesSeen', () => markReleaseNotesSeen());
  ipcMain.handle('engine:call', async (event, workspace: string, method: string, params: Record<string, unknown>): Promise<CallEnvelope> => {
    if (!isMainFrameSender(event)) return { ok: false, error: { code: 0, message: 'engine calls are only available from the app window' } };
    if (!supervisor) return { ok: false, error: { code: 0, message: 'engine supervisor not ready' } };
    if (typeof workspace !== 'string' || !workspace) return { ok: false, error: { code: 0, message: 'workspace is required' } };
    if (!isKnownWorkspace(workspace)) return { ok: false, error: { code: 0, message: 'unknown workspace' } };
    // Internal surfaces have their own typed IPC handlers; letting the renderer address them by
    // method name would bypass their validation (MCP config, trust writes, intake quiescing).
    if (isInternalRpc(String(method ?? ''))) return { ok: false, error: { code: -32601, message: `method not available: ${method}` } };
    try {
      // Deleting a session deletes its transcript; count what it used first.
      if (method === 'session/delete') await usageTracker?.sync().catch(() => undefined);
      const settleApproval = method === 'session/approve'
        ? waitingApprovals.answering(
          workspace,
          String(params?.sessionId ?? ''),
          String(params?.callId ?? ''),
          typeof params?.approvalId === 'string' ? params.approvalId : null,
        ) : null;
      const beforeApprovalRev = method === 'session/resume' ? waitingApprovals.revision() : 0;
      const result = await supervisor.call(workspace, method, params ?? {}, settings.approvalPolicy ?? 'ask');
      settleApproval?.();
      if (method === 'session/resume' && result && typeof result === 'object') {
        const openState = result as { pendingApprovals?: OpenStateApproval[]; pendingApproval?: OpenStateApproval };
        const pending = Array.isArray(openState.pendingApprovals)
          ? openState.pendingApprovals
          : openState.pendingApproval ? [openState.pendingApproval] : null;
        if (pending) {
          waitingApprovals.syncFromOpenState(workspace, String(params?.sessionId ?? ''), pending, beforeApprovalRev);
        }
      }
      if (method === 'session/delete' && Array.isArray(params?.sessionIds)) {
        for (const id of params.sessionIds) {
          waitingApprovals.sessionDeleted(workspace, String(id));
          archivedSessions?.remove(String(id));
        }
      }
      if (method === 'session/rename') archivedSessions?.retitle(String(params?.sessionId ?? ''), String(params?.title ?? '').trim());
      if (method === 'session/continue') followManualContinue(workspace, result as Record<string, unknown> | null);
      return { ok: true, result };
    } catch (error) {
      if (error instanceof RpcCallError) return { ok: false, error: { code: error.code, message: error.message, data: error.data } };
      return { ok: false, error: { code: 0, message: error instanceof Error ? error.message : String(error) } };
    }
  });
  ipcMain.handle('usage:report', async (event, query: UsageQuery): Promise<UsageEnvelope<UsageReport>> => {
    if (!isMainFrameSender(event)) return { ok: false, code: 'forbidden', message: 'usage is only available from the app window' };
    if (!usageTracker) return { ok: false, code: 'unavailable', message: 'the usage database could not be opened' };
    try {
      return { ok: true, result: await usageTracker.report(query ?? { range: '7d' }) };
    } catch (error) {
      return { ok: false, code: 'failed', message: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('plans:list', (event) => isMainFrameSender(event) ? planQuotas.installed() : []);
  ipcMain.handle('plans:read', (event, id: unknown, force: unknown) =>
    isMainFrameSender(event) ? planQuotas.read(id, force === true) : null);
  ipcMain.handle('usage:tools', async (event, range: unknown): Promise<UsageEnvelope<ToolUsageReport>> => {
    if (!isMainFrameSender(event)) return { ok: false, code: 'forbidden', message: 'usage is only available from the app window' };
    try {
      return { ok: true, result: await toolUsage.report(rangeStart(normalizeRange(range), Date.now())) };
    } catch (error) {
      return { ok: false, code: 'failed', message: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('usage:cloud', async (event, range: unknown): Promise<UsageEnvelope<CloudUsage>> => {
    if (!isMainFrameSender(event)) return { ok: false, code: 'forbidden', message: 'usage is only available from the app window' };
    try {
      const { from, to, dates } = cloudWindow(normalizeRange(range), Date.now());
      const usage = await homeDataClient().tokenUsage(from, to);
      return { ok: true, result: { ...usage, days: fillCloudDays(dates, usage.days) } };
    } catch (error) {
      const code = error instanceof HomeDataError ? error.code : 'failed';
      return { ok: false, code, message: error instanceof Error ? error.message : String(error) };
    }
  });
  // Direct remote conversations: the main process holds the credential and the event stream; the
  // renderer gets only typed commands and normalized pushes.
  ipcMain.handle('remote:servers', () => remoteConversationClient().servers());
  ipcMain.handle('remote:capabilities', (_event, serverUrl: string) => remoteConversationClient().capabilities(String(serverUrl ?? '')));
  ipcMain.handle('remote:agents', (_event, serverUrl: string, query: string, limit?: number) =>
    remoteConversationClient().agents(String(serverUrl ?? ''), String(query ?? ''), Number(limit) || 50));
  ipcMain.handle('remote:sessions', (_event, serverUrl: string, offset?: number, limit?: number) =>
    remoteConversationClient().sessions(String(serverUrl ?? ''), Number(offset) || 0, Number(limit) || 30));
  ipcMain.handle('remote:create', (_event, serverUrl: string, agentId: string) =>
    remoteConversationClient().create(String(serverUrl ?? ''), String(agentId ?? '')));
  ipcMain.handle('remote:fork', (_event, serverUrl: string, sessionId: string, options?: Record<string, unknown>) =>
    remoteConversationClient().fork(String(serverUrl ?? ''), String(sessionId ?? ''), {
      upToMessageSeq: typeof options?.upToMessageSeq === 'number' ? options.upToMessageSeq : undefined,
      targetAgentId: typeof options?.targetAgentId === 'string' ? options.targetAgentId : undefined,
      detachAgent: options?.detachAgent === true,
      title: typeof options?.title === 'string' ? options.title : undefined,
      prompt: typeof options?.prompt === 'string' ? options.prompt : undefined,
    }));
  ipcMain.handle('remote:snapshot', (_event, serverUrl: string, sessionId: string) =>
    remoteConversationClient().snapshot(String(serverUrl ?? ''), String(sessionId ?? '')));
  ipcMain.handle('remote:history', (_event, serverUrl: string, sessionId: string, beforeSeq?: number | null, limit?: number) =>
    remoteConversationClient().history(String(serverUrl ?? ''), String(sessionId ?? ''), beforeSeq == null ? null : Number(beforeSeq), Number(limit) || 50));
  ipcMain.handle('remote:send', (_event, serverUrl: string, sessionId: string, message: string, attachments?: unknown) =>
    remoteConversationClient().send(String(serverUrl ?? ''), String(sessionId ?? ''), String(message ?? ''),
      normalizeRemoteAttachments(attachments)));
  // The renderer picks a local file; main streams it to the server's storage and returns the
  // descriptor, so the renderer never handles storage credentials or raw bytes.
  ipcMain.handle('remote:uploadAttachment', async (_event, serverUrl: string, sessionId: string, filePath: string) => {
    const upload = await remoteConversationClient().uploadAttachment(
      String(serverUrl ?? ''), String(sessionId ?? ''), String(filePath ?? ''));
    if (upload.contentType.startsWith('image/') && filePath) {
      try {
        const image = await nativeImage.createThumbnailFromPath(String(filePath), { width: 1024, height: 1024 });
        if (!image.isEmpty()) {
          const jpeg = image.toJPEG(82);
          upload.preview = jpeg.length ? `data:image/jpeg;base64,${jpeg.toString('base64')}` : image.toDataURL();
        }
      } catch {
        // a missing preview never blocks the upload
      }
    }
    return upload;
  });
  ipcMain.handle('remote:cancel', (_event, serverUrl: string, sessionId: string) =>
    remoteConversationClient().cancel(String(serverUrl ?? ''), String(sessionId ?? '')));
  ipcMain.handle('remote:rename', (_event, serverUrl: string, sessionId: string, title: string) =>
    remoteConversationClient().rename(String(serverUrl ?? ''), String(sessionId ?? ''), String(title ?? '')));
  ipcMain.handle('remote:subscribe', (_event, serverUrl: string, sessionId: string) => {
    remoteConversationClient().subscribe(String(serverUrl ?? ''), String(sessionId ?? ''));
    return true;
  });
  ipcMain.handle('remote:unsubscribe', (_event, serverUrl: string, sessionId: string) => {
    remoteConversationClient().unsubscribe(String(serverUrl ?? ''), String(sessionId ?? ''));
    return true;
  });
  panelIpc.register();
  registerChatGptIpc();
  registerAntigravityIpc();
  ipcMain.handle('artifacts:base', (_event, workspace: string) => artifactBase(String(workspace ?? '')));
  // The renderer keeps live artifact entries the engine's scan does not cover yet; this tells it which
  // of those still exist, so a file deleted from the workspace drops out instead of leaving a broken preview.
  ipcMain.handle('artifacts:existing', (_event, workspace: string, relativePaths: string[]) => {
    if (typeof workspace !== 'string' || !workspace || !Array.isArray(relativePaths)) return [];
    return relativePaths.filter((relativePath) => {
      if (typeof relativePath !== 'string' || !relativePath) return false;
      const absolute = resolveInsideWorkspace(workspace, relativePath);
      if (!absolute) return false;
      try {
        return statSync(absolute).isFile();
      } catch {
        return false;
      }
    });
  });
  ipcMain.handle('shell:openPath', async (_event, workspace: string, relativePath: string) => {
    const absolute = resolveInsideWorkspace(workspace, relativePath);
    if (!absolute) return 'path escapes the workspace';
    return (await shell.openPath(absolute)) || null;
  });
  ipcMain.handle('shell:revealPath', (_event, workspace: string, relativePath: string) => {
    const absolute = resolveInsideWorkspace(workspace, relativePath);
    if (absolute) shell.showItemInFolder(absolute);
  });
  // The artifact panel's Copy action: the OS path is what the user pastes into a terminal or another app.
  ipcMain.handle('shell:copyPath', (_event, workspace: string, relativePath: string) => {
    const absolute = resolveInsideWorkspace(workspace, relativePath);
    if (!absolute) return null;
    try {
      if (!statSync(absolute).isFile()) return null;
    } catch {
      return null;
    }
    clipboard.writeText(absolute);
    return absolute;
  });
  ipcMain.handle('shell:copyImage', async (_event, input: { workspace?: string; relativePath?: string; dataUrl?: string }) => {
    try {
      let image: Electron.NativeImage | null = null;
      if (input && typeof input.workspace === 'string' && typeof input.relativePath === 'string' && input.workspace && input.relativePath) {
        const absolute = resolveInsideWorkspace(input.workspace, input.relativePath);
        if (!absolute) return { ok: false, error: 'path escapes the workspace' };
        if (!statSync(absolute).isFile()) return { ok: false, error: 'file not found' };
        image = nativeImage.createFromPath(absolute);
        if (image.isEmpty()) return { ok: false, unsupported: true };
      } else if (input && typeof input.dataUrl === 'string' && input.dataUrl) {
        const decoded = decodeImageDataUrl(input.dataUrl);
        if (!decoded) return { ok: false, error: 'invalid image data' };
        const fromBuf = nativeImage.createFromBuffer(decoded.buffer);
        image = fromBuf.isEmpty() ? nativeImage.createFromDataURL(input.dataUrl) : fromBuf;
        if (image.isEmpty()) return { ok: false, unsupported: true };
      } else {
        return { ok: false, error: 'missing image source' };
      }
      const png = image.toPNG();
      if (!png.length) return { ok: false, unsupported: true };
      await clipboard.write([
        new ElectronClipboardItem({
          'image/png': new Blob([new Uint8Array(png)], { type: 'image/png' }),
        }),
      ]);
      return { ok: true };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('shell:copyImageAt', (event, x: number, y: number) => {
    if (!Number.isFinite(x) || !Number.isFinite(y)) return false;
    try {
      event.sender.copyImageAt(Math.round(x), Math.round(y));
      return true;
    } catch {
      return false;
    }
  });
  ipcMain.handle('shell:saveFile', async (_event, input: { workspace?: string; relativePath?: string; dataUrl?: string; defaultName?: string }) => {
    try {
      let sourcePath: string | null = null;
      let decodedBuffer: Buffer | null = null;
      let fileName = 'image.png';
      if (input && typeof input.workspace === 'string' && typeof input.relativePath === 'string' && input.workspace && input.relativePath) {
        const absolute = resolveInsideWorkspace(input.workspace, input.relativePath);
        if (!absolute) return { ok: false, error: 'path escapes the workspace' };
        if (!statSync(absolute).isFile()) return { ok: false, error: 'file not found' };
        sourcePath = absolute;
        fileName = defaultSaveName({ defaultName: input.defaultName, relativePath: input.relativePath });
      } else if (input && typeof input.dataUrl === 'string' && input.dataUrl) {
        const decoded = decodeImageDataUrl(input.dataUrl);
        if (!decoded) return { ok: false, error: 'invalid image data' };
        decodedBuffer = decoded.buffer;
        fileName = defaultSaveName({ defaultName: input.defaultName, fallbackExt: decoded.ext });
      } else {
        return { ok: false, error: 'missing file source' };
      }
      const options: Electron.SaveDialogOptions = {
        defaultPath: path.join(app.getPath('downloads'), fileName),
        filters: saveDialogFiltersFor(fileName),
      };
      const owner = mainWindow && !mainWindow.isDestroyed() ? mainWindow : undefined;
      const result = owner ? await dialog.showSaveDialog(owner, options) : await dialog.showSaveDialog(options);
      if (result.canceled || !result.filePath) return { ok: false, canceled: true };
      if (sourcePath) copyFileSync(sourcePath, result.filePath);
      else if (decodedBuffer) writeFileSync(result.filePath, decodedBuffer);
      return { ok: true, path: result.filePath };
    } catch (error) {
      return { ok: false, error: error instanceof Error ? error.message : String(error) };
    }
  });
  ipcMain.handle('shell:openExternal', async (_event, url: string) => {
    if (typeof url === 'string' && /^https?:\/\//i.test(url)) await shell.openExternal(url);
  });
  // Blob refs in a transcript record point at the engine's session sidecars; the renderer may open
  // them, but only inside the owning session's .blobs directory.
  ipcMain.handle('transcript:openBlob', async (_event, sessionId: string, blobPath: string) => {
    const id = String(sessionId ?? '');
    if (!/^[A-Za-z0-9._-]+$/.test(id)) return { ok: false, error: 'invalid session id' };
    const root = path.resolve(os.homedir(), '.core-ai', 'sessions');
    const target = path.resolve(String(blobPath ?? ''));
    const relative = path.relative(root, target);
    if (!relative || relative.startsWith('..') || path.isAbsolute(relative)) {
      return { ok: false, error: 'path outside session storage' };
    }
    if (!relative.split(path.sep).includes(`${id}.blobs`)) {
      return { ok: false, error: 'path outside session blobs' };
    }
    const error = await shell.openPath(target);
    return error ? { ok: false, error } : { ok: true };
  });

  // Plugin IPC is a separate surface from the legacy engine bridge: every handler is bound to the
  // main window's top frame and returns a typed envelope instead of throwing across IPC.
  ipcMain.handle('plugins:list', (event) => {
    if (!isMainFrameSender(event)) return [];
    return pluginHost?.list() ?? [];
  });
  ipcMain.handle('plugins:contributions', (event) => {
    if (!isMainFrameSender(event)) return [];
    return pluginHost?.contributions() ?? [];
  });
  ipcMain.handle('plugins:installFolder', async (event) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin install is only available from the app window');
    if (!pluginHost) return pluginFailure('unavailable', 'plugin host is not ready');
    const picked = await dialog.showOpenDialog({ properties: ['openDirectory'] });
    if (picked.canceled || !picked.filePaths.length) return null;
    return pluginOperation(() => pluginHost!.installFolder(picked.filePaths[0]));
  });
  ipcMain.handle('plugins:installZip', async (event) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin install is only available from the app window');
    if (!pluginHost) return pluginFailure('unavailable', 'plugin host is not ready');
    const picked = await dialog.showOpenDialog({ properties: ['openFile'], filters: [{ name: 'Plugin archive', extensions: ['zip'] }] });
    if (picked.canceled || !picked.filePaths.length) return null;
    return pluginOperation(() => pluginHost!.installZip(picked.filePaths[0]));
  });
  ipcMain.handle('plugins:enable', async (event, pluginId: string) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin management is only available from the app window');
    if (!pluginHost || !validPluginId(pluginId)) return pluginFailure('invalid_id', 'invalid plugin id');
    return pluginOperation(() => pluginHost!.setEnabled(pluginId, true));
  });
  ipcMain.handle('plugins:disable', async (event, pluginId: string) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin management is only available from the app window');
    if (!pluginHost || !validPluginId(pluginId)) return pluginFailure('invalid_id', 'invalid plugin id');
    return pluginOperation(() => pluginHost!.setEnabled(pluginId, false));
  });
  ipcMain.handle('plugins:grant', async (event, pluginId: string, capabilities: string[]) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin management is only available from the app window');
    if (!pluginHost || !validPluginId(pluginId) || !Array.isArray(capabilities)) {
      return pluginFailure('invalid_request', 'invalid plugin grant request');
    }
    return pluginOperation(() => pluginHost!.grant(pluginId, capabilities.filter((capability): capability is string => typeof capability === 'string')));
  });
  ipcMain.handle('plugins:revoke', async (event, pluginId: string) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin management is only available from the app window');
    if (!pluginHost || !validPluginId(pluginId)) return pluginFailure('invalid_id', 'invalid plugin id');
    return pluginOperation(() => pluginHost!.revoke(pluginId));
  });
  ipcMain.handle('plugins:authorizeServices', async (event, pluginId: string, input: unknown) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin management is only available from the app window');
    if (!pluginHost || !validPluginId(pluginId) || !input || typeof input !== 'object') {
      return pluginFailure('invalid_request', 'invalid service authorization request');
    }
    const record = input as Record<string, unknown>;
    const provides = Array.isArray(record.provides) ? record.provides.filter((item): item is string => typeof item === 'string') : [];
    const requires = Array.isArray(record.requires) ? record.requires.filter((item): item is string => typeof item === 'string') : [];
    return pluginOperation(() => pluginHost!.authorizeServices(pluginId, { provides, requires }));
  });
  ipcMain.handle('plugins:remove', async (event, pluginId: string) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin management is only available from the app window');
    if (!pluginHost || !validPluginId(pluginId)) return pluginFailure('invalid_id', 'invalid plugin id');
    return pluginOperation(async () => {
      await pluginHost!.remove(pluginId);
      return null;
    });
  });
  ipcMain.handle('plugins:setSetting', async (event, pluginId: string, key: string, value: string | number | boolean) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin management is only available from the app window');
    if (!pluginHost || !validPluginId(pluginId) || typeof key !== 'string' || !key) return pluginFailure('invalid_request', 'invalid plugin setting');
    if (typeof value !== 'string' && typeof value !== 'number' && typeof value !== 'boolean') {
      return pluginFailure('invalid_request', 'invalid plugin setting value');
    }
    return pluginOperation(() => pluginHost!.setSetting(pluginId, key, value));
  });
  ipcMain.handle('plugins:registryInstall', async (event, pluginId: string) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin install is only available from the app window');
    if (!pluginHost || !validPluginId(pluginId)) return pluginFailure('invalid_id', 'invalid plugin id');
    const entry = activeAuthEntry(loadAuthEntries());
    if (!entry) return pluginFailure('not_signed_in', 'sign in to use the server plugin registry');
    const downloadDir = path.join(app.getPath('temp'), 'core-ai-plugin-downloads');
    let archive: string | null = null;
    try {
      const plugin = await getRegistryPlugin(entry, pluginId);
      archive = await downloadRegistryPlugin(entry, plugin, downloadDir);
      return await pluginOperation(() => pluginHost!.installZip(archive as string));
    } catch (error) {
      const code = (error as { code?: unknown }).code;
      return pluginFailure(typeof code === 'string' ? code : 'registry_install_failed',
        error instanceof Error ? error.message : String(error));
    } finally {
      if (archive) {
        try {
          rmSync(archive, { force: true });
        } catch {
          // best-effort cleanup
        }
      }
    }
  });
  ipcMain.handle('pluginPage:open', async (event, request: unknown) => {
    if (!isMainFrameSender(event)) return pluginFailure('forbidden', 'plugin pages are only available from the app window');
    if (!pluginPageHost || !mainWindow) return pluginFailure('unavailable', 'plugin page host is not ready');
    const input = request && typeof request === 'object' ? request as Record<string, unknown> : {};
    if (typeof input.pluginId !== 'string' || typeof input.pageId !== 'string' || typeof input.workspace !== 'string') {
      return pluginFailure('invalid_request', 'pluginId, pageId and workspace are required');
    }
    try {
      const opened = await pluginPageHost.open({
        window: mainWindow,
        workspace: input.workspace,
        pluginId: input.pluginId,
        pageId: input.pageId,
        bounds: pluginPageBounds(input.bounds),
        artifactPath: typeof input.artifactPath === 'string' ? input.artifactPath : undefined,
      });
      return { ok: true, ...opened };
    } catch (error) {
      const code = error instanceof PluginPageError ? error.code : 'page_failed';
      return pluginFailure(code, error instanceof Error ? error.message : String(error));
    }
  });

  ipcMain.handle('pluginPage:setBounds', (event, token: string, bounds: unknown) => {
    if (!isMainFrameSender(event) || typeof token !== 'string') return false;
    return pluginPageHost?.setBoundsByToken(token, pluginPageBounds(bounds)) ?? false;
  });

  ipcMain.handle('pluginPage:close', (event, token: string) => {
    if (!isMainFrameSender(event) || typeof token !== 'string') return false;
    return pluginPageHost?.close(token) ?? false;
  });
}

function pluginPageBounds(value: unknown): { x: number; y: number; width: number; height: number } {
  const input = value && typeof value === 'object' ? value as Record<string, unknown> : {};
  const number = (key: string): number => typeof input[key] === 'number' && Number.isFinite(input[key]) ? input[key] as number : 0;
  return { x: number('x'), y: number('y'), width: number('width'), height: number('height') };
}

type PluginOperationResult = { ok: true; plugin: PluginView | null } | { ok: false; code: string; message: string };

function pluginFailure(code: string, message: string): PluginOperationResult {
  return { ok: false, code, message };
}

async function pluginOperation(action: () => Promise<PluginView | null>): Promise<PluginOperationResult> {
  try {
    return { ok: true, plugin: await action() };
  } catch (error) {
    const code = (error as { code?: unknown }).code;
    return pluginFailure(typeof code === 'string' ? code : 'plugin_failed', error instanceof Error ? error.message : String(error));
  }
}

function validPluginId(value: unknown): value is string {
  return typeof value === 'string' && /^[a-z0-9][a-z0-9._-]{0,63}$/.test(value);
}

function isMainFrameSender(event: Electron.IpcMainInvokeEvent | Electron.IpcMainEvent): boolean {
  const contents = mainWindow?.webContents;
  return Boolean(contents) && event.sender === contents && event.senderFrame === contents.mainFrame;
}
const INTERNAL_RPC_PREFIXES = ['mcp/', 'workspace/', 'host/'];
const INTERNAL_RPC_METHODS = new Set(['engine/quiesce', 'engine/resumeIntake', 'initialize', 'shutdown']);
function isInternalRpc(method: string): boolean {
  return INTERNAL_RPC_METHODS.has(method) || INTERNAL_RPC_PREFIXES.some((prefix) => method.startsWith(prefix));
}
function resolveInsideWorkspace(workspace: string, relativePath: string): string | null {
  const root = path.resolve(workspace);
  const absolute = path.resolve(root, relativePath);
  const relative = path.relative(root, absolute);
  return relative && !relative.startsWith('..') && !path.isAbsolute(relative) ? absolute : null;
}

interface BoundsPayload { x: number; y: number; width: number; height: number }

function isBounds(value: unknown): value is BoundsPayload {
  if (!value || typeof value !== 'object') return false;
  const bounds = value as Record<string, unknown>;
  return ['x', 'y', 'width', 'height'].every((key) => typeof bounds[key] === 'number' && Number.isFinite(bounds[key]));
}

// Packaged macOS GUI launches inherit launchd's minimal PATH (/usr/bin:/bin:/usr/sbin:/sbin),
// causing Homebrew/npm/local binaries (`node`, `ocg`, `uv`) and plugin terminal commands to fail.
if (app.isPackaged && process.platform === 'darwin') {
  process.env.PATH = runtimeSearchDirs().join(path.delimiter);
}
// A dev/E2E instance must not share the packaged app's userData: the single-instance lock and
// settings.json live there, and the second window would quit before it ever opened.
if (process.env.CORE_AI_DESKTOP_USER_DATA) app.setPath('userData', path.resolve(process.env.CORE_AI_DESKTOP_USER_DATA));
const gotLock = app.requestSingleInstanceLock();
if (!gotLock) app.quit();
else {
  app.on('second-instance', () => {
    if (!mainWindow) createWindow();
    windowParker.cancel();
    if (mainWindow?.isMinimized()) mainWindow.restore();
    mainWindow?.show();
    mainWindow?.focus();
  });
  void app.whenReady().then(() => {
    const firstRun = !existsSync(settingsFile());
    settings = loadSettings();
    // On a new install everything is new; only later updates are worth announcing.
    if (firstRun) markReleaseNotesSeen();
    allowMicrophonePermission();
    applyColorScheme();
    applyLaunchAtLogin();
    ensureTray();
    nativeTheme.on('updated', () => mainWindow?.setBackgroundColor(windowBackground()));
    browserManager = new BrowserManager({
      onState: (status) => send('browser:state', status),
    });
    cuaManager = new CuaManager({
      skillSourceDir: resolveSkillSourceDir(),
      desktopVersion: clientVersion,
      installSkill: () => builtinSkills?.install('gui-automation')
        ?? { ok: false, detail: 'built-in skills manager unavailable' },
      skillStatus: () => {
        const status = builtinSkills?.status('gui-automation');
        if (!status) {
          return {
            installed: false, managed: false, upToDate: false, detail: 'not installed', files: 0,
            targetDir: path.join(os.homedir(), '.core-ai', 'skills', 'gui-automation'),
            sourceDir: resolveSkillSourceDir(),
          };
        }
        return {
          installed: status.installed || Boolean(status.coveredBy),
          managed: status.managed,
          upToDate: status.upToDate,
          detail: status.coveredBy ? `provided by ${status.coveredBy}` : status.detail,
          files: 0,
          targetDir: status.targetDir,
          sourceDir: status.sourceDir,
        };
      },
    });
    // Which models a plan includes changes over time; nothing waits for the answer.
    void chatGptPlan.refreshModels();
    keepNewChatAgent();
    void antigravity.refresh();
    builtinSkills = new BuiltinSkills({
      skillsRoot: resolveSkillsRoot(),
      desktopVersion: clientVersion,
      onLog: (message) => console.log(`[skills] ${message}`),
    });
    installConfiguredBuiltins();
    pluginHost = new PluginHost({
      root: path.join(os.homedir(), '.core-ai', 'plugin-store'),
      log: (line) => console.log(`[plugins] ${line}`),
      onChanged: () => {
        pluginPageHost?.closeAll();
        send('plugins:changed', {});
        void reloadEnginesAtSafePoint();
      },
    });
    workspaceTrustStore = new WorkspaceTrustStore(path.join(os.homedir(), '.core-ai', 'plugin-store'));
    const macInPlaceInstall = process.platform === 'darwin' && app.isPackaged && isMacAppSignedForAutoUpdate();
    updateService = new UpdateService({
      currentVersion: clientVersion,
      isPackaged: app.isPackaged,
      downloadDir: path.join(app.getPath('temp'), 'core-ai-desktop-updates'),
      macInPlaceInstall,
      autoDownload: settings.autoUpdate !== false,
      onState: (state) => send('update:state', state),
      install: (installerPath, version) => runDesktopInstaller(installerPath, version),
      openFile: async (filePath) => {
        await shell.openPath(filePath);
      },
    });
    // A crash mid-download or an older app version leaves non-installable files behind; the check
    // below then prunes every cached installer of another release.
    const abandoned = updateService.cleanupAbandoned();
    if (abandoned.length) console.log(`[update] removed ${abandoned.length} abandoned download(s)`);
    // Startup update check (design §4.7): a newer release badges the Settings row in the sidebar
    // without the user opening About, and auto-download starts fetching it in the background.
    // Delayed so window paint and engine start-up go first, and skipped when the About panel
    // already triggered a check.
    setTimeout(() => {
      if (updateService?.snapshot().phase === 'idle') void updateService.check({ silent: true });
    }, UPDATE_CHECK_DELAY_MS);
    // The window usually stays open in the tray for days, so a release published after launch
    // must still be found silently — jitter avoids synchronized GitHub API bursts across a team.
    const scheduleNextRecheck = (): void => {
      const jitter = Math.round((Math.random() * 2 - 1) * UPDATE_RECHECK_JITTER_MS);
      const timer = setTimeout(() => {
        const phase = updateService?.snapshot().phase;
        if (phase !== 'downloading' && phase !== 'installing') void updateService?.check({ silent: true });
        scheduleNextRecheck();
      }, UPDATE_RECHECK_INTERVAL_MS + jitter);
      timer.unref();
    };
    scheduleNextRecheck();
    // A desktop update also brings a new bundled engine; refresh the standalone CLI after the
    // window and engine start-up have had the disk to themselves.
    setTimeout(() => {
      void syncBundledCli().catch((error: Error) => console.error(`[cli] sync failed: ${error.message}`));
    }, CLI_SYNC_DELAY_MS);
    const mcpStore = new McpStore(path.join(app.getPath('userData'), 'mcp'));
    archivedSessions = new ArchivedSessions({
      file: path.join(app.getPath('userData'), 'sessions', 'archived.json'),
      log: (line) => console.error(`[archive] ${line}`),
    });
    const ledger = new RunLedger({
      file: path.join(app.getPath('userData'), 'sessions', 'active-runs.json'),
      log: (line) => console.error(`[resume] ${line}`),
    });
    supervisor = new EngineSupervisor({
      enginePath: resolveEnginePath(),
      clientVersion,
      desktopMcp: () => desktopMcpSupported(resolveEnginePath()),
      onTrustState: async (_workspace, trustState) => {
        if (trustState.migratedFromLegacy && trustState.migration) {
          await workspaceTrustStore?.applyMigration(trustState.migration);
        }
      },
      mcpConfigProvider: async (_workspace, workspaceKey) => {
        const { servers } = await mcpStore.list(workspaceKey);
        const enabled = servers.filter((server) => server.enabled);
        const payload: Array<{ name: string; config: Record<string, unknown> }> = [];
        const secrets: Record<string, Record<string, string>> = {};
        for (const server of enabled) {
          payload.push({ name: server.name, config: server.config });
          const values = await mcpStore.serverSecrets(workspaceKey, server.id);
          if (Object.keys(values).length > 0) {
            secrets[server.name] = values;
          }
        }
        mcpRedactor.registerSecretMap(secrets);
        return { servers: payload, secrets };
      },
      extraEnv: async (workspace: string) => {
        const enginePath = resolveEnginePath();
        let env: Record<string, string> = {
          ...(browserManager?.engineEnv() ?? {}),
          ...(cuaManager?.engineEnv(settings.computerUse === true) ?? {}),
          ...(await pluginHost?.engineEnv() ?? {}),
          CORE_AI_CLI_BIN: enginePath,
          CORE_AI_AGY_BIN: resolveExecutable('agy') ?? '',
          ...(await openAiProxyEnv()),
          CORE_AI_BROWSER_TOOL: resolveExecutable('browser-use') ? 'ready' : 'missing',
          CORE_AI_SDK_BROKER: settings.sdkBrokerEnabled === true ? 'true' : 'false',
        };
        env = withExecutableOnPath(env, path.dirname(enginePath));
        for (const dir of runtimeSearchDirs()) {
          env = withExecutableOnPath(env, dir);
        }
        for (const tool of ['browser-use', 'ocg']) {
          const file = resolveExecutable(tool);
          if (file) env = withExecutableOnPath(env, path.dirname(file));
        }
        return env;
      },
      onEvent: (workspace, method, params) => {
        trackProviderTurnStatus(workspace, method, params);
        trackUsage(method, params);
        ledger.onEngineEvent(workspace, method, params);
        waitingApprovals.onEngineEvent(workspace, method, params);
        pluginPageHost?.onEngineEvent(workspace, method, params);
        channelBridge?.onEngineEvent(workspace, method, params);
        completionNotifier?.onEngineEvent(workspace, method, params);
        systemNotifier?.onEngineEvent(workspace, method, params);
        mcpService?.onEngineEvent(workspace, method, params);
        if (method === 'host/request') void handleHostRequest(workspace, params);
        if (method === 'session/lifecycle' && !quitting) subscriptionService?.onEngineEvent(workspace, method, params);
        if (method === 'session/event' && !quitting) subscriptionService?.onSessionEvent(workspace, params);
        send('engine:event', { workspace, method, params });
      },
      onStopped: (workspace) => {
        // Nothing runs in a dead engine: a stale entry would hold back every later provider reload.
        providerRunningSessions.delete(workspace);
        ledger.engineStopped(workspace);
        waitingApprovals.engineStopped(workspace);
        if (!quitting) runResumer?.engineStopped(workspace);
      },
      onLog: (workspace, line) => {
        const safeLine = mcpRedactor.redact(line);
        console.error(`[engine ${workspace}] ${safeLine}`);
        send('engine:log', { workspace, line: safeLine });
      },
    });
    mcpService = new McpService(
      mcpStore,
      supervisor,
      (workspace) => supervisor?.trustState(workspace)?.workspaceKey ?? canonicalWorkspaceKey(workspace),
      () => settings.approvalPolicy ?? 'ask',
      (workspace, line) => {
        const safeLine = mcpRedactor.redact(line);
        console.log(`[mcp ${workspace}] ${safeLine}`);
        send('engine:log', { workspace, line: safeLine });
      },
      {
        runningSessionCount: (workspace) => {
          const target = supervisor?.normalizeWorkspace(workspace) ?? workspace;
          for (const [ws, sessions] of providerRunningSessions.entries()) {
            if ((supervisor?.normalizeWorkspace(ws) ?? ws) === target) return sessions.size;
          }
          return 0;
        },
        onReloaded: (workspace, revision) => send('engine:reloaded', { workspace, revision }),
        onSecretsSaved: (secrets) => mcpRedactor.register(Object.values(secrets)),
      },
    );
    pluginPageHost = new PluginPageHost({
      pluginHost: () => pluginHost,
      supervisor: () => supervisor,
      approvalPolicy: () => settings.approvalPolicy ?? 'ask',
      preloadPath: path.join(__dirname, 'pluginPagePreload.js'),
      onLog: (line) => console.log(`[plugins] ${line}`),
      home: () => homeDataClient(),
      notify: async (text) => {
        const target = settings.notifyTarget;
        if (!target) return { ok: false, error: 'Notification target is not configured' };
        return sendOcgNotification(target, text);
      },
      browser: {
        status: () => browserManager?.status() ?? { running: false, tabs: [], activeId: null },
        tabs: () => browserManager?.listTargets() ?? [],
        open: async (url) => {
          if (!browserManager) throw new Error('the managed browser is not ready');
          if (!browserManager.running) {
            await browserManager.start();
            const status = browserManager.navigate(url);
            return { targetId: status.activeId, url: status.url, title: status.title };
          }
          return browserManager.createTarget(url, false);
        },
        navigate: (url) => {
          if (!browserManager) throw new Error('the managed browser is not ready');
          return browserManager.navigate(url);
        },
        close: async (targetId) => {
          if (!browserManager) throw new Error('the managed browser is not ready');
          await browserManager.closeTarget(targetId);
        },
        activate: (targetId) => {
          browserManager?.activateTarget(targetId);
        },
      },
      terminal: {
        commands: async (pluginId) => pluginHost?.terminalCommands(pluginId) ?? [],
        run: async (pluginId, commandId, workspace) => {
          const commands = await pluginHost?.terminalCommands(pluginId) ?? [];
          const command = commands.find((item) => item.commandId === commandId);
          if (!command) throw new Error(`terminal command is not granted: ${commandId}`);
          console.log(`[plugins] terminal ${pluginId}/${commandId}: ${command.operation}`);
          const result = await runPluginTerminal(command, { workspace });
          console.log(`[plugins] terminal ${pluginId}/${commandId} exit=${result.exitCode ?? result.signal ?? '?'} ${result.durationMs}ms`);
          return result;
        },
      },
    });
    originStore = new OriginStore();
    try {
      watchStore = WatchStore.open(path.join(app.getPath('userData'), 'observations', 'observations.db'));
      subscriptionService = new SubscriptionService({
        store: watchStore,
        origins: originStore,
        callEngine: (workspace, method, params) => {
          if (!supervisor) return Promise.reject(new Error('engine supervisor not ready'));
          return supervisor.call(workspace, method, params, settings.approvalPolicy ?? 'ask');
        },
        send: async (target, text) => {
          const result = await sendOcgNotification({
            channel: target.channel,
            target: target.target,
            accountId: target.accountId,
          }, text);
          return { ok: result.ok === true, error: result.error, code: result.code };
        },
        sessionTitle: (workspace, sessionId) => readSessionTitle(workspace, sessionId),
        log: (line) => console.log(`[observations] ${line}`),
        onDelivery: (delivery) => send('observations:delivery', delivery),
        // Only until the first attempt: a run that could not be continued has stopped as far as its watcher knows.
        mayContinue: (workspace, sessionId, taskRunId) => settings.continueInterrupted !== false
          && ledger.list(workspace).some((run) => run.sessionId === sessionId && run.taskRunId === taskRunId && run.attempts === 0),
      });
      subscriptionService.start();
    } catch (error) {
      const detail = error instanceof Error ? error.message : String(error);
      console.error(`[observations] durable watch store unavailable: ${detail}`);
      watchStore = null;
      subscriptionService = null;
    }
    try {
      usageTracker = createUsageTracker();
      usageTracker.schedule(USAGE_SCAN_DELAY_MS);
    } catch (error) {
      console.error(`[usage] ledger unavailable: ${error instanceof Error ? error.message : String(error)}`);
      usageTracker = null;
    }
    completionNotifier = new CompletionNotifier({
      isEnabled: (workspace, sessionId) => isNotifySessionEnabled(settings.notifySessions, workspace, sessionId),
      target: () => settings.notifyTarget ?? null,
      send: async (target, text) => sendOcgNotification(target, text),
      sessionTitle: (workspace, sessionId) => readSessionTitle(workspace, sessionId),
      log: (line) => console.log(`[notifications] ${line}`),
      onDelivery: (result) => send('notifications:delivery', result),
    });
    systemNotifier = new SystemNotifier({
      isEnabled: () => settings.systemNotifications !== false,
      isWindowActive: () => {
        const win = mainWindow;
        return !!win && !win.isDestroyed() && win.isVisible() && !win.isMinimized() && win.isFocused();
      },
      sessionTitle: (workspace, sessionId) => readSessionTitle(workspace, sessionId),
      notify: (notice, onClick) => {
        if (quitting || !Notification.isSupported()) return;
        const notification = new Notification({ title: notice.title, body: notice.body });
        const release = (): void => { shownSystemNotifications.delete(notification); };
        shownSystemNotifications.add(notification);
        if (shownSystemNotifications.size > 50) {
          const oldest = shownSystemNotifications.values().next().value;
          if (oldest) shownSystemNotifications.delete(oldest);
        }
        notification.on('close', release);
        notification.on('failed', release);
        notification.on('click', () => {
          release();
          onClick();
        });
        notification.show();
      },
      openSession: (workspace, sessionId) => {
        showMainWindow();
        send('notifications:openSession', { workspace, sessionId });
      },
      log: (line) => console.log(`[notifications] ${line}`),
    });
    channelBridge = new ChannelBridge({
      workspace: (message) => resolveBridgeWorkspace(message),
      agent: (message) => resolveBridgeAgent(message),
      callEngine: (workspace, method, params) => {
        if (!supervisor) return Promise.reject(new Error('engine supervisor not ready'));
        return supervisor.call(workspace, method, params, settings.approvalPolicy ?? 'ask');
      },
      ocg: createOcgPort({ wait: ocgWait, reply: ocgReply, ack: ocgAck, send: ocgSend }),
      storeFile: path.join(app.getPath('userData'), 'channels', 'bridge.json'),
      consumer: 'core-ai-desktop',
      origins: originStore ?? undefined,
      sessionTitle: (workspace, sessionId) => readSessionTitle(workspace, sessionId),
      firstUserText: (workspace, sessionId) => readFirstUserText(workspace, sessionId),
      stageMedia: async (sessionId, sourcePaths) => {
        const result = await stageAttachments(stagingRoot(), sessionId, sourcePaths);
        for (const skip of result.skipped) console.log(`[channels] media skipped: ${skip.name}: ${skip.reason}`);
        return result.attachments;
      },
      onState: (state) => send('channels:state', state),
      onSession: (event) => send('channels:session', event),
      log: (line) => console.log(`[channels] ${line}`),
    });
    if (settings.channelsBridgeEnabled) {
      setChannelKeepAwake(true);
      channelBridge.start();
      void ensureOcgDaemon();
    }
    registerIpc();
    registerChatBackgroundProtocol(chatBackgroundDir());
    registerArtifactProtocol();
    configureBackgroundScheduling();
    startRunResumer(ledger);
    createWindow();
    browserManager.attachWindow(mainWindow);
    app.on('activate', () => {
      if (!mainWindow) createWindow();
      else showMainWindow();
    });
    if (process.env.COREAI_BROWSER_AUTOSTART === '1') {
      void browserManager.start().catch((error: Error) => {
        console.error(`[browser] autostart failed: ${error.message}`);
      });
    }
  });
  app.on('window-all-closed', () => {
    if (tray) return;
    app.quit();
  });
  app.on('before-quit', (event) => {
    // Quitting now would drop the update: the app exits by itself once the installer has started.
    if (updateTeardown === 'running') {
      event.preventDefault();
      return;
    }
    if (quitting || !supervisor) return;
    event.preventDefault();
    quitting = true;
    mcpService?.notifyShutdown();
    void browserManager?.stop();
    panelIpc.shutdown();
    scheduleWaker?.stop();
    runResumer?.stop();
    approvalNotifier.dispose();
    channelBridge?.stop();
    subscriptionService?.stop();
    const failsafe = setTimeout(() => {
      toolUsage.close();
      usageTracker?.close();
      watchStore?.close();
      app.exit(0);
    }, 8_000);
    void supervisor.shutdownAll().finally(() => {
      clearTimeout(failsafe);
      toolUsage.close();
      usageTracker?.close();
      usageTracker = null;
      watchStore?.close();
      watchStore = null;
      subscriptionService = null;
      app.exit(0);
    });
  });
}
