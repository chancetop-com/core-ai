/**
 * Isolated WebContentsView host for plugin pages. A page gets its own in-memory session
 * partition, a fixed preload bridge, no Node integration and no network: package files and
 * generated media are the only URLs it can load.
 */
import { BrowserWindow, WebContentsView, ipcMain, nativeTheme, session, type IpcMainInvokeEvent, type Session } from 'electron';
import { randomUUID } from 'node:crypto';
import { promises as fs } from 'node:fs';
import path from 'node:path';
import type { PluginTerminalCommandDescriptor, ResolvedPluginPage } from './pluginStore';
import type { PluginHost } from './PluginHost';
import type { EngineSupervisor } from '../engine/EngineSupervisor';
import type { HomeDataClient } from '../home/HomeDataClient';
import { assetUrl, pageUrl } from './pluginPagePaths.js';
import { contentTypeFor, isArtifactPathAllowed, resolveInsideWorkspace } from '../artifacts/artifactPath';
import {
  installPluginAssetProtocol,
  installPluginPageProtocol,
  removePluginPageProtocols,
} from './PluginPageProtocol.js';

export interface PluginPageBounds {
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface PluginPageHostOptions {
  pluginHost: () => PluginHost | null;
  supervisor: () => EngineSupervisor | null;
  approvalPolicy?: () => string;
  preloadPath: string;
  onLog?: (line: string) => void;
  notify?: (text: string) => Promise<{ ok: boolean; error?: string }>;
  /** Server-side home data; the page gets typed read/write calls, never the credential or a URL. */
  home?: () => HomeDataClient | null;
  browser?: {
    status: () => unknown;
    open: (url: string) => Promise<unknown>;
    navigate: (url: string) => unknown;
    close: (targetId: string) => Promise<void>;
    activate: (targetId: string) => void;
    tabs: () => unknown[];
  };
  terminal?: {
    commands: (pluginId: string) => Promise<PluginTerminalCommandDescriptor[]>;
    run: (pluginId: string, commandId: string, workspace: string) => Promise<unknown>;
  };
}

export interface OpenPluginPageOptions {
  window: BrowserWindow;
  workspace: string;
  pluginId: string;
  pageId: string;
  bounds: PluginPageBounds;
  artifactPath?: string;
}

interface PageInstance {
  token: string;
  window: BrowserWindow;
  pluginId: string;
  pageId: string;
  workspace: string;
  packageDir: string;
  page: ResolvedPluginPage;
  artifactPath?: string;
  ses: Session;
  view: WebContentsView;
  closed: boolean;
  events: Set<string>;
  notifyTimes: number[];
  terminalTimes: number[];
  homeWriteTimes: number[];
}

export class PluginPageError extends Error {
  readonly code: string;

  constructor(code: string, message: string) {
    super(message);
    this.name = 'PluginPageError';
    this.code = code;
  }
}

const ALLOWED_SCHEMES = new Set(['coreai-plugin-page:', 'coreai-plugin-asset:']);
const MAX_ARTIFACT_BYTES = 2 * 1024 * 1024;
const MAX_IMPORT_BYTES = 10 * 1024 * 1024;
const IMAGE_IMPORT_EXTENSIONS: Record<string, string> = {
  '.png': 'png',
  '.jpg': 'jpg',
  '.jpeg': 'jpg',
  '.webp': 'webp',
  '.gif': 'gif',
};
const PLUGIN_EVENTS: Record<string, string> = {
  status_change: 'session.status',
  turn_complete: 'turn.completed',
  tool_start: 'tool.started',
  tool_result: 'tool.finished',
  error: 'turn.failed',
  plan_update: 'plan.updated',
  task_status: 'task.updated',
  batch_tool_start: 'tool.batch_started',
  agent_wait: 'agent.wait',
  custom: 'custom',
};
const PLUGIN_EVENT_TYPES = new Set(Object.values(PLUGIN_EVENTS));

export class PluginPageHost {
  private readonly instances = new Map<string, PageInstance>();
  private readonly options: PluginPageHostOptions;

  constructor(options: PluginPageHostOptions) {
    this.options = options;
    ipcMain.handle('pluginPage:call', (event, token: string, method: string, params: unknown) =>
      this.call(event, token, method, params));
  }

  async open(options: OpenPluginPageOptions): Promise<{ token: string; title: string }> {
    const host = this.options.pluginHost();
    if (!host) throw new PluginPageError('unavailable', 'plugin host is not ready');
    if (!options.workspace || typeof options.workspace !== 'string') {
      throw new PluginPageError('invalid_request', 'workspace is required');
    }
    const page = await host.resolvePage(options.pluginId, options.pageId);
    if (!page) throw new PluginPageError('not_available', 'plugin page is not active or is not permitted');
    if (!page.granted.includes('ui.pages')) throw new PluginPageError('not_granted', 'ui.pages is not granted');

    const token = randomUUID();
    const partition = `plugin-page-${token}`;
    const ses = session.fromPartition(partition);
    configureSession(ses);
    installPluginPageProtocol(ses, page.dir);
    if (page.granted.includes('media.assets.read')) installPluginAssetProtocol(ses, options.workspace);

    const view = new WebContentsView({
      webPreferences: {
        preload: this.options.preloadPath,
        partition,
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: true,
        webSecurity: true,
        additionalArguments: [`--coreai-plugin-page-token=${token}`],
      },
    });
    const instance: PageInstance = {
      token,
      window: options.window,
      pluginId: options.pluginId,
      pageId: options.pageId,
      workspace: options.workspace,
      packageDir: page.dir,
      page,
      artifactPath: typeof options.artifactPath === 'string' ? options.artifactPath : undefined,
      ses,
      view,
      closed: false,
      events: new Set(),
      notifyTimes: [],
      terminalTimes: [],
      homeWriteTimes: [],
    };
    this.instances.set(token, instance);
    this.wireWebContents(instance);
    options.window.contentView.addChildView(view);
    this.setBounds(instance, options.bounds);
    this.options.onLog?.(`plugin page opened: ${options.pluginId}/${options.pageId}`);
    try {
      await view.webContents.loadURL(pageUrl(page.view));
    } catch (error) {
      this.close(token);
      throw new PluginPageError('load_failed', `plugin page failed to load: ${messageOf(error)}`);
    }
    return { token, title: page.title };
  }

  setBoundsByToken(token: string, bounds: PluginPageBounds): boolean {
    const instance = this.instances.get(token);
    if (!instance) return false;
    this.setBounds(instance, bounds);
    return true;
  }

  close(token: string): boolean {
    const instance = this.instances.get(token);
    if (!instance) return false;
    instance.closed = true;
    this.instances.delete(token);
    try {
      instance.window.contentView.removeChildView(instance.view);
    } catch {
      // the window may already be gone
    }
    try {
      instance.view.webContents.close();
    } catch {
      // already destroyed
    }
    removePluginPageProtocols(instance.ses);
    this.options.onLog?.(`plugin page closed: ${instance.pluginId}/${instance.pageId}`);
    return true;
  }

  closeAll(): void {
    for (const token of [...this.instances.keys()]) this.close(token);
  }

  closeForPlugin(pluginId: string): void {
    for (const instance of [...this.instances.values()]) {
      if (instance.pluginId === pluginId) this.close(instance.token);
    }
  }

  private setBounds(instance: PageInstance, bounds: PluginPageBounds): void {
    const content = instance.window.getContentBounds();
    const width = clampInt(bounds.width, 1, content.width);
    const height = clampInt(bounds.height, 1, content.height);
    const x = clampInt(bounds.x, 0, Math.max(0, content.width - width));
    const y = clampInt(bounds.y, 0, Math.max(0, content.height - height));
    instance.view.setBounds({ x, y, width, height });
  }

  private wireWebContents(instance: PageInstance): void {
    const contents = instance.view.webContents;
    contents.setWindowOpenHandler(() => ({ action: 'deny' }));
    contents.on('will-navigate', (event) => event.preventDefault());
    contents.on('will-redirect', (event) => event.preventDefault());
    contents.on('did-fail-load', (_event, code, description, url) => {
      this.options.onLog?.(`plugin page failed to load (${code} ${description}): ${url}`);
    });
    contents.on('will-attach-webview', (event) => event.preventDefault());
    contents.on('render-process-gone', (_event, details) => {
      this.options.onLog?.(`plugin page renderer gone (${details.reason}); closing`);
      this.close(instance.token);
    });
  }

  private async call(event: IpcMainInvokeEvent, token: string, method: string, params: unknown): Promise<unknown> {
    const instance = this.instances.get(token);
    if (!instance || instance.closed) throw new PluginPageError('not_open', 'plugin page is not open');
    if (event.sender !== instance.view.webContents) throw new PluginPageError('forbidden', 'wrong page sender');
    await this.refreshPage(instance);
    const args = isRecord(params) ? params : {};
    switch (method) {
      case 'context':
        return {
          pluginId: instance.page.pluginId,
          pluginName: instance.page.pluginName,
          pageId: instance.page.pageId,
          scope: instance.page.scope,
          workspace: instance.workspace,
          capabilities: instance.page.granted,
          artifactPath: instance.artifactPath ?? null,
          theme: nativeTheme.shouldUseDarkColors ? 'dark' : 'light',
        };
      case 'assets.list':
        this.requireCapability(instance, 'media.assets.read');
        return this.listAssets(instance);
      case 'assets.import':
        this.requireCapability(instance, 'media.assets.write');
        return this.importAsset(instance, args);
      case 'media.models':
        this.requireCapability(instance, 'media.models.read');
        return this.engine(instance, 'media/models', {});
      case 'media.generate':
        this.requireCapability(instance, 'media.generate');
        return this.trustedEngine(instance, 'media/generate', { ...args, _owner: pageOwner(instance) });
      case 'media.jobs.get':
        this.requireCapability(instance, 'media.generate');
        return this.trustedEngine(instance, 'media/jobs/get', { ...args, _owner: pageOwner(instance) });
      case 'media.jobs.list':
        this.requireCapability(instance, 'media.generate');
        return this.trustedEngine(instance, 'media/jobs/list', { _owner: pageOwner(instance) });
      case 'sessions.list':
        this.requireCapability(instance, 'sessions.read');
        return this.engine(instance, 'session/list', { limit: 50, cursor: typeof args.cursor === 'number' ? args.cursor : 0 });
      case 'sessions.rename':
        this.requireCapability(instance, 'sessions.write');
        if (typeof args.sessionId !== 'string' || typeof args.title !== 'string' || !args.title.trim()) {
          throw new PluginPageError('invalid_request', 'sessionId and title are required');
        }
        return this.trustedEngine(instance, 'session/rename', { sessionId: args.sessionId, title: args.title });
      case 'schedules.list':
        this.requireCapability(instance, 'schedules.read');
        return this.engine(instance, 'schedules/list', {
          scope: 'workspace',
          enabledOnly: args.enabledOnly === true,
        });
      case 'schedules.get':
        this.requireCapability(instance, 'schedules.read');
        return this.engine(instance, 'schedules/get', {
          id: await this.workspaceScheduleId(instance, args.id),
          runsLimit: typeof args.runsLimit === 'number' ? args.runsLimit : 20,
        });
      case 'schedules.update':
        this.requireCapability(instance, 'schedules.write');
        return this.trustedEngine(instance, 'schedules/update', await this.scheduleUpdate(instance, args));
      case 'schedules.delete':
        this.requireCapability(instance, 'schedules.write');
        return this.trustedEngine(instance, 'schedules/delete', { id: await this.workspaceScheduleId(instance, args.id) });
      case 'schedules.trigger':
        this.requireCapability(instance, 'schedules.write');
        return this.trustedEngine(instance, 'schedules/trigger', { id: await this.workspaceScheduleId(instance, args.id) });
      case 'memory.list':
        this.requireCapability(instance, 'memory.read');
        return this.engine(instance, 'memory/list', { limit: 200, cursor: typeof args.cursor === 'number' ? args.cursor : 0 });
      case 'memory.read':
        this.requireCapability(instance, 'memory.read');
        if (typeof args.path !== 'string') throw new PluginPageError('invalid_request', 'path is required');
        return this.engine(instance, 'memory/read', { path: args.path });
      case 'memory.write':
        this.requireCapability(instance, 'memory.write');
        if (typeof args.path !== 'string' || typeof args.content !== 'string') {
          throw new PluginPageError('invalid_request', 'path and content are required');
        }
        return this.engine(instance, 'memory/write', {
          path: args.path,
          content: args.content,
          mode: typeof args.mode === 'string' ? args.mode : 'append',
        });
      case 'workspace.summary':
        this.requireCapability(instance, 'workspace.read');
        return this.workspaceSummary(instance);
      case 'home.status':
        return this.homeCall(() => this.homeStatus());
      case 'home.reports':
        this.requireCapability(instance, 'reports.read');
        return this.homeCall(() => this.homeClient().reports(
          typeof args.offset === 'number' ? args.offset : 0,
          typeof args.limit === 'number' ? args.limit : 20,
        ));
      case 'home.report':
        this.requireCapability(instance, 'reports.read');
        return this.homeCall(() => this.homeClient().report(homeId(args.id)));
      case 'home.reportData':
        this.requireCapability(instance, 'reports.read');
        return this.homeCall(() => this.homeClient().reportData(homeId(args.id), {
          rangeKind: typeof args.rangeKind === 'string' ? args.rangeKind : undefined,
          days: typeof args.days === 'number' ? args.days : undefined,
          pageSize: typeof args.pageSize === 'number' ? args.pageSize : undefined,
          offset: typeof args.offset === 'number' ? args.offset : undefined,
        }));
      case 'home.todos':
        this.requireCapability(instance, 'todos.read');
        return this.homeCall(() => this.homeClient().todos());
      case 'home.todo.create':
        this.requireCapability(instance, 'todos.write');
        this.homeWrite(instance);
        return this.homeCall(() => this.homeClient().createTodo({
          title: homeText(args.title, 200),
          description: typeof args.description === 'string' ? args.description : undefined,
          priority: typeof args.priority === 'string' ? args.priority : undefined,
        }));
      case 'home.todo.update':
        this.requireCapability(instance, 'todos.write');
        this.homeWrite(instance);
        return this.homeCall(() => this.homeClient().updateTodo(homeId(args.id), {
          title: typeof args.title === 'string' ? args.title : undefined,
          description: typeof args.description === 'string' ? args.description : undefined,
          completed: typeof args.completed === 'boolean' ? args.completed : undefined,
          priority: typeof args.priority === 'string' ? args.priority : undefined,
          dueDate: typeof args.dueDate === 'string' ? args.dueDate : undefined,
        }));
      case 'home.todo.delete':
        this.requireCapability(instance, 'todos.write');
        this.homeWrite(instance);
        return this.homeCall(() => this.homeClient().deleteTodo(homeId(args.id)));
      case 'home.todoDigest':
        this.requireCapability(instance, 'todos.read');
        return this.homeCall(() => this.homeClient().todoDigest(typeof args.date === 'string' ? args.date : undefined));
      case 'usage.summary':
        this.requireCapability(instance, 'usage.read');
        return this.engine(instance, 'usage/summary', { range: typeof args.range === 'string' ? args.range : 'all' });
      case 'storage.get':
        this.requireCapability(instance, 'plugin.storage');
        return { value: await this.storage().storageGet(instance.pluginId, storageKey(args.key)) };
      case 'storage.keys':
        this.requireCapability(instance, 'plugin.storage');
        return { keys: await this.storage().storageKeys(instance.pluginId) };
      case 'storage.set':
        this.requireCapability(instance, 'plugin.storage');
        await this.storage().storageSet(instance.pluginId, storageKey(args.key), storageValue(args.value));
        return { ok: true };
      case 'storage.delete':
        this.requireCapability(instance, 'plugin.storage');
        return { deleted: await this.storage().storageDelete(instance.pluginId, storageKey(args.key)) };
      case 'events.subscribe':
        this.requireCapability(instance, 'events.read');
        return this.subscribeEvents(instance, args.types);
      case 'services.list':
        return this.listServices(instance);
      case 'artifacts.read':
        this.requireCapability(instance, 'artifacts.read');
        return this.readArtifact(instance);
      case 'browser.status':
        this.requireCapability(instance, 'browser.control');
        return this.browser().status();
      case 'browser.tabs':
        this.requireCapability(instance, 'browser.control');
        return { tabs: this.browser().tabs() };
      case 'browser.open':
        this.requireCapability(instance, 'browser.control');
        return this.browser().open(browserUrl(args.url));
      case 'browser.navigate':
        this.requireCapability(instance, 'browser.control');
        return this.browser().navigate(browserUrl(args.url));
      case 'browser.activate':
        this.requireCapability(instance, 'browser.control');
        this.browser().activate(targetId(args.targetId));
        return { ok: true };
      case 'browser.close':
        this.requireCapability(instance, 'browser.control');
        await this.browser().close(targetId(args.targetId));
        return { ok: true };
      case 'terminal.commands':
        this.requireCapability(instance, 'terminal.exec');
        return { commands: await this.terminalCommands(instance) };
      case 'terminal.run':
        this.requireCapability(instance, 'terminal.exec');
        return this.runTerminal(instance, args.commandId);
      case 'sandbox.providers':
        this.requireCapability(instance, 'sandbox.provider');
        return { providers: await this.sandboxProviders(instance) };
      case 'sandbox.status':
        this.requireCapability(instance, 'sandbox.provider');
        return {
          execution: 'disabled',
          reason: 'sandbox execution is not implemented in this build; providers are descriptors only',
        };
      case 'agents.actions':
        this.requireCapability(instance, 'agents.orchestrate');
        return { actions: await this.agentActions(instance) };
      case 'agents.status':
        this.requireCapability(instance, 'agents.orchestrate');
        return {
          execution: 'disabled',
          reason: 'agent orchestration is disabled: per-action approval, budget, audit and session isolation are not implemented',
        };
      case 'notify.send':
        this.requireCapability(instance, 'notification.send');
        return this.sendNotification(instance, args.text);
      default:
        throw new PluginPageError('unknown_method', `unknown page method: ${method}`);
    }
  }

  /** Re-reads the grant on every call: revoke/disable takes effect before the next bridge call. */
  private async refreshPage(instance: PageInstance): Promise<void> {
    const host = this.options.pluginHost();
    const page = host ? await host.resolvePage(instance.pluginId, instance.pageId) : null;
    if (!page) {
      this.close(instance.token);
      throw new PluginPageError('not_available', 'plugin page is no longer active or permitted');
    }
    instance.page = page;
  }

  private requireCapability(instance: PageInstance, capability: string): void {
    if (!instance.page.granted.includes(capability)) {
      throw new PluginPageError('not_granted', `${capability} is not granted to this plugin`);
    }
  }

  private async listAssets(instance: PageInstance): Promise<{ files: unknown[] }> {
    const result = await this.engine(instance, 'artifacts/list', { limit: 200 }) as {
      files?: Array<Record<string, unknown>>;
    };
    const files = Array.isArray(result?.files) ? result.files : [];
    return {
      files: files
        .filter((file) => (file.kind === 'image' || file.kind === 'video')
          && typeof file.path === 'string'
          && file.path.startsWith('.core-ai/media/'))
        .map((file) => ({
          name: file.name,
          kind: file.kind,
          size: file.size,
          createdAt: file.createdAt,
          url: assetUrl(String(file.path)),
        })),
    };
  }

  private async importAsset(instance: PageInstance, args: Record<string, unknown>): Promise<{ file: Record<string, unknown> }> {
    const name = typeof args.name === 'string' ? args.name.trim() : '';
    const data = typeof args.data === 'string' ? args.data : '';
    if (!name || name.length > 200 || !data) throw new PluginPageError('invalid_request', 'name and data are required');
    const extension = IMAGE_IMPORT_EXTENSIONS[path.extname(name).toLowerCase()];
    if (!extension) throw new PluginPageError('unsupported_type', 'only png, jpg, webp and gif imports are supported');
    if (!/^[A-Za-z0-9+/=\s]+$/.test(data)) throw new PluginPageError('invalid_request', 'data must be base64');
    const encoded = data.replace(/\s+/g, '');
    const padding = encoded.endsWith('==') ? 2 : encoded.endsWith('=') ? 1 : 0;
    const byteLength = Math.floor(encoded.length * 3 / 4) - padding;
    if (byteLength <= 0 || byteLength > MAX_IMPORT_BYTES) throw new PluginPageError('too_large', 'reference image is too large');
    const bytes = Buffer.from(encoded, 'base64');
    const relative = `.core-ai/media/imports/import-${randomUUID()}.${extension}`;
    const root = path.resolve(instance.workspace, '.core-ai', 'media', 'imports');
    const target = path.resolve(instance.workspace, ...relative.split('/'));
    if (!target.startsWith(`${root}${path.sep}`)) throw new PluginPageError('invalid_request', 'invalid import path');
    await fs.mkdir(path.dirname(target), { recursive: true, mode: 0o700 });
    await fs.writeFile(target, bytes, { mode: 0o600 });
    return {
      file: {
        name,
        kind: 'image',
        size: bytes.length,
        path: relative,
        url: assetUrl(relative),
      },
    };
  }

  private browser(): NonNullable<PluginPageHostOptions['browser']> {
    const browser = this.options.browser;
    if (!browser) throw new PluginPageError('unavailable', 'the managed browser is not available');
    return browser;
  }

  private async terminalCommands(instance: PageInstance): Promise<Array<Pick<PluginTerminalCommandDescriptor, 'commandId' | 'name' | 'description'>>> {
    const terminal = this.options.terminal;
    if (!terminal) throw new PluginPageError('unavailable', 'terminal.exec is not available');
    const commands = await terminal.commands(instance.pluginId);
    return commands.map((command) => ({
      commandId: command.commandId,
      name: command.name,
      description: command.description,
    }));
  }

  private async sandboxProviders(instance: PageInstance): Promise<Array<Record<string, unknown>>> {
    const host = this.options.pluginHost();
    if (!host) throw new PluginPageError('unavailable', 'plugin host is not ready');
    const providers = await host.sandboxProviders(instance.pluginId);
    return providers.map((provider) => ({
      providerId: provider.providerId,
      name: provider.name,
      description: provider.description,
      isolation: provider.isolation,
      execution: 'reserved',
    }));
  }

  private async agentActions(instance: PageInstance): Promise<Array<Record<string, unknown>>> {
    const host = this.options.pluginHost();
    if (!host) throw new PluginPageError('unavailable', 'plugin host is not ready');
    const actions = await host.agentActions(instance.pluginId);
    return actions.map((action) => ({
      actionId: action.actionId,
      name: action.name,
      description: action.description,
      kind: action.kind,
      execution: 'reserved',
    }));
  }

  private async runTerminal(instance: PageInstance, commandId: unknown): Promise<unknown> {
    if (typeof commandId !== 'string' || !commandId) {
      throw new PluginPageError('invalid_request', 'commandId is required');
    }
    const terminal = this.options.terminal;
    if (!terminal) throw new PluginPageError('unavailable', 'terminal.exec is not available');
    const commands = await terminal.commands(instance.pluginId);
    if (!commands.some((command) => command.commandId === commandId)) {
      throw new PluginPageError('not_found', `terminal command is not granted: ${commandId}`);
    }
    const trust = await this.requireSupervisor().ensureTrustState(instance.workspace, this.approvalPolicy());
    if (trust?.state !== 'trusted') {
      throw new PluginPageError('TRUST_REQUIRED', 'this workspace is restricted; trust it before running plugin commands');
    }
    const now = Date.now();
    instance.terminalTimes = instance.terminalTimes.filter((time) => now - time < 60_000);
    if (instance.terminalTimes.length >= 6) {
      throw new PluginPageError('rate_limited', 'terminal rate limit reached (6/minute)');
    }
    instance.terminalTimes.push(now);
    return terminal.run(instance.pluginId, commandId, instance.workspace);
  }

  private async readArtifact(instance: PageInstance): Promise<Record<string, unknown>> {
    const relative = instance.artifactPath;
    if (!relative || !isArtifactPathAllowed(instance.workspace, relative)) {
      throw new PluginPageError('not_available', 'no artifact is attached to this page');
    }
    const target = resolveInsideWorkspace(instance.workspace, relative);
    if (!target) throw new PluginPageError('not_available', 'artifact is not available');
    const contentType = contentTypeFor(target);
    if (!contentType.startsWith('text/') && contentType !== 'application/json' && contentType !== 'application/xml') {
      throw new PluginPageError('unsupported_type', 'only text artifacts can be read by a plugin page');
    }
    try {
      const stat = await fs.stat(target);
      if (stat.size > MAX_ARTIFACT_BYTES) throw new PluginPageError('too_large', 'artifact is larger than 2 MiB');
      return {
        path: relative,
        contentType,
        size: stat.size,
        content: await fs.readFile(target, 'utf8'),
      };
    } catch (error) {
      if (error instanceof PluginPageError) throw error;
      throw new PluginPageError('read_failed', messageOf(error));
    }
  }

  private async listServices(instance: PageInstance): Promise<Record<string, unknown>> {
    const host = this.options.pluginHost();
    const plugins = host ? await host.list() : [];
    const active = plugins.filter((plugin) => plugin.status === 'active');
    const own = active.find((plugin) => plugin.id === instance.pluginId);
    const hostServices = [
      'memory.read', 'memory.write', 'media.generate', 'sessions.read', 'sessions.write',
      'schedules.read', 'schedules.write', 'plugin.storage', 'events.read', 'notification.send', 'usage.read',
    ];
    const ownProvides = own?.provides ?? [];
    const ownRequires = own?.requires ?? [];
    const authorizedProvides = own?.authorizedProvides ?? [];
    const authorizedRequires = own?.authorizedRequires ?? [];
    const required = ownRequires.map((id) => {
      const providers = active.filter((plugin) => plugin.provides.some((service) => service.id === id));
      const hostProvided = hostServices.includes(id);
      const providerAuthorized = hostProvided || providers.some((plugin) => plugin.authorizedProvides.includes(id));
      return {
        id,
        available: hostProvided || providers.length > 0,
        authorized: authorizedRequires.includes(id) && providerAuthorized,
        providers: providers.map((plugin) => plugin.id),
        host: hostProvided,
      };
    });
    const provided = ownProvides.map((service) => ({
      id: service.id,
      version: service.version ?? null,
      authorized: authorizedProvides.includes(service.id),
    }));
    return {
      host: hostServices,
      plugins: active.map((plugin) => ({
        pluginId: plugin.id,
        provides: plugin.provides,
        requires: plugin.requires,
      })),
      own: {
        provides: ownProvides,
        requires: ownRequires,
        authorizedProvides,
        authorizedRequires,
      },
      required,
      provided,
    };
  }

  private async workspaceScheduleId(instance: PageInstance, value: unknown): Promise<string> {
    if (typeof value !== 'string' || !value) throw new PluginPageError('invalid_request', 'schedule id is required');
    const result = await this.engine(instance, 'schedules/list', { scope: 'workspace' }) as {
      tasks?: Array<Record<string, unknown>>;
    };
    const tasks = Array.isArray(result?.tasks) ? result.tasks : [];
    if (!tasks.some((task) => task.id === value)) {
      throw new PluginPageError('not_found', `scheduled task is not owned by this workspace: ${value}`);
    }
    return value;
  }

  private async scheduleUpdate(instance: PageInstance, args: Record<string, unknown>): Promise<Record<string, unknown>> {
    const params: Record<string, unknown> = { id: await this.workspaceScheduleId(instance, args.id) };
    for (const field of ['name', 'cronExpression', 'timezone', 'input']) {
      if (typeof args[field] === 'string') params[field] = args[field];
    }
    if (typeof args.enabled === 'boolean') params.enabled = args.enabled;
    return params;
  }

  private async workspaceSummary(instance: PageInstance): Promise<Record<string, unknown>> {
    const sessions = instance.page.granted.includes('sessions.read')
      ? await this.engine(instance, 'session/list', { limit: 500, cursor: 0 }) as { sessions?: unknown[] }
      : null;
    const artifacts = instance.page.granted.includes('media.assets.read')
      ? await this.engine(instance, 'artifacts/list', { limit: 500, cursor: 0 }) as { files?: unknown[] }
      : null;
    const memory = instance.page.granted.includes('memory.read')
      ? await this.engine(instance, 'memory/list', { limit: 500, cursor: 0 }) as { files?: unknown[] }
      : null;
    return {
      path: instance.workspace,
      sessionCount: sessions && Array.isArray(sessions.sessions) ? sessions.sessions.length : null,
      artifactCount: artifacts && Array.isArray(artifacts.files) ? artifacts.files.length : null,
      memoryFileCount: memory && Array.isArray(memory.files) ? memory.files.length : null,
    };
  }

  private homeClient(): HomeDataClient {
    const client = this.options.home?.();
    if (!client) throw new PluginPageError('unavailable', 'home data access is not available');
    return client;
  }

  private homeStatus(): Record<string, unknown> {
    const status = this.homeClient().status();
    return {
      signedIn: status.signedIn,
      serverHost: status.serverHost,
      userName: status.userName,
      checkedAt: new Date().toISOString(),
    };
  }

  /**
   * Returns a stable envelope instead of rejecting: a page must be able to tell "no permission"
   * from "offline" without parsing Electron's wrapped error text.
   */
  private async homeCall(action: () => Promise<unknown> | unknown): Promise<Record<string, unknown>> {
    try {
      return { ok: true, value: await action() };
    } catch (error) {
      if (error instanceof PluginPageError) {
        return { ok: false, error: { code: error.code, message: error.message } };
      }
      const code = (error as { code?: unknown }).code;
      const message = error instanceof Error ? error.message : 'home data request failed';
      return {
        ok: false,
        error: { code: typeof code === 'string' ? code : 'server_error', message: message.slice(0, 300) },
      };
    }
  }

  private homeWrite(instance: PageInstance): void {
    const now = Date.now();
    instance.homeWriteTimes = instance.homeWriteTimes.filter((time) => now - time < 60_000);
    if (instance.homeWriteTimes.length >= 30) {
      throw new PluginPageError('rate_limited', 'todo write rate limit reached (30/minute)');
    }
    instance.homeWriteTimes.push(now);
  }

  private storage(): PluginHost {
    const host = this.options.pluginHost();
    if (!host) throw new PluginPageError('unavailable', 'plugin host is not ready');
    return host;
  }

  private async sendNotification(instance: PageInstance, value: unknown): Promise<{ ok: boolean; error?: string }> {
    if (typeof value !== 'string' || !value.trim() || value.length > 2000) {
      throw new PluginPageError('invalid_request', 'notification text must be 1-2000 characters');
    }
    const now = Date.now();
    instance.notifyTimes = instance.notifyTimes.filter((time) => now - time < 60_000);
    if (instance.notifyTimes.length >= 5) {
      throw new PluginPageError('rate_limited', 'notification rate limit reached (5/minute)');
    }
    const notify = this.options.notify;
    if (!notify) throw new PluginPageError('unavailable', 'notifications are not available');
    instance.notifyTimes.push(now);
    try {
      return await notify(value);
    } catch (error) {
      return { ok: false, error: messageOf(error) };
    }
  }

  private subscribeEvents(instance: PageInstance, value: unknown): { types: string[] } {    if (value !== undefined && !Array.isArray(value)) throw new PluginPageError('invalid_request', 'types must be an array');
    const types = Array.isArray(value)
      ? [...new Set(value.filter((item): item is string => typeof item === 'string'))]
      : [];
    if (types.length > 10) throw new PluginPageError('invalid_request', 'at most 10 event types');
    for (const type of types) {
      if (!PLUGIN_EVENT_TYPES.has(type)) throw new PluginPageError('invalid_request', `unsupported event type: ${type}`);
    }
    instance.events = new Set(types);
    return { types: [...instance.events] };
  }

  /** Main forwards engine notifications here; only allowlisted, redacted fields reach a subscribed page. */
  onEngineEvent(workspace: string, method: string, params: Record<string, unknown>): void {
    if (method !== 'session/event') return;
    const sessionId = typeof params.sessionId === 'string' ? params.sessionId : '';
    const raw = params.event;
    if (!sessionId || !raw || typeof raw !== 'object') return;
    const event = raw as Record<string, unknown>;
    const type = typeof event.type === 'string' ? event.type : '';
    const publicType = PLUGIN_EVENTS[type];
    if (!publicType) return;
    const envelope = {
      type: publicType,
      version: 1,
      occurredAt: new Date().toISOString(),
      scope: { workspace, sessionId },
      data: eventData(type, event),
    };
    for (const instance of this.instances.values()) {
      if (instance.closed || instance.workspace !== workspace || !instance.events.has(publicType)) continue;
      try {
        instance.view.webContents.send('pluginPage:event', envelope);
      } catch {
        // page is closing; the close path will remove it
      }
    }
  }

  private approvalPolicy(): string {
    return this.options.approvalPolicy?.() ?? 'ask';
  }

  private async trustedEngine(instance: PageInstance, method: string, params: Record<string, unknown>): Promise<unknown> {
    const supervisor = this.requireSupervisor();
    const policy = this.approvalPolicy();
    const trust = await supervisor.ensureTrustState(instance.workspace, policy);
    if (trust?.state !== 'trusted') {
      throw new PluginPageError('TRUST_REQUIRED', 'this workspace is restricted; trust it before generating media');
    }
    return supervisor.call(instance.workspace, method, params, policy);
  }

  private async engine(instance: PageInstance, method: string, params: Record<string, unknown>): Promise<unknown> {
    return this.requireSupervisor().call(instance.workspace, method, params, this.approvalPolicy());
  }

  private requireSupervisor(): EngineSupervisor {
    const supervisor = this.options.supervisor();
    if (!supervisor) throw new PluginPageError('unavailable', 'engine supervisor is not ready');
    return supervisor;
  }
}

function configureSession(ses: Session): void {
  ses.setPermissionRequestHandler((_contents, _permission, callback) => callback(false));
  ses.setPermissionCheckHandler(() => false);
  ses.webRequest.onBeforeRequest((details, callback) => {
    let scheme: string;
    try {
      scheme = new URL(details.url).protocol;
    } catch {
      callback({ cancel: true });
      return;
    }
    callback({ cancel: !ALLOWED_SCHEMES.has(scheme) });
  });
}

function clampInt(value: unknown, min: number, max: number): number {
  const number = typeof value === 'number' && Number.isFinite(value) ? Math.round(value) : min;
  return Math.max(min, Math.min(max, number));
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === 'object' && !Array.isArray(value);
}

function pageOwner(instance: PageInstance): string {
  return `${instance.pluginId}/${instance.pageId}`;
}

function browserUrl(value: unknown): string {
  if (typeof value !== 'string' || !/^https?:\/\//i.test(value)) {
    throw new PluginPageError('invalid_request', 'browser URL must be http(s)');
  }
  return value;
}

function targetId(value: unknown): string {
  if (typeof value !== 'string' || !value) throw new PluginPageError('invalid_request', 'targetId is required');
  return value;
}

function storageKey(value: unknown): string {
  if (typeof value !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$/.test(value)) {
    throw new PluginPageError('invalid_request', 'invalid storage key');
  }
  return value;
}

function homeId(value: unknown): string {
  if (typeof value !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9._:-]{0,199}$/.test(value)) {
    throw new PluginPageError('invalid_request', 'invalid id');
  }
  return value;
}

function homeText(value: unknown, max: number): string {
  if (typeof value !== 'string' || !value.trim() || value.length > max) {
    throw new PluginPageError('invalid_request', `text must be 1-${max} characters`);
  }
  return value;
}

function storageValue(value: unknown): string {
  if (typeof value !== 'string' || Buffer.byteLength(value, 'utf8') > 64 * 1024) {
    throw new PluginPageError('invalid_request', 'storage value must be a string up to 64 KiB');
  }
  return value;
}

function textField(event: Record<string, unknown>, ...names: string[]): string | null {
  for (const name of names) {
    const value = event[name];
    if (typeof value === 'string' && value) return value;
  }
  return null;
}

function numberField(event: Record<string, unknown>, ...names: string[]): number | null {
  for (const name of names) {
    const value = event[name];
    if (typeof value === 'number' && Number.isFinite(value)) return value;
  }
  return null;
}

function eventData(type: string, event: Record<string, unknown>): Record<string, unknown> {
  switch (type) {
    case 'status_change':
      return { status: textField(event, 'status') };
    case 'turn_complete':
      return {
        turnId: textField(event, 'turn_id', 'turnId'),
        cancelled: event.cancelled === true,
        durationMs: numberField(event, 'duration_ms', 'durationMs'),
        inputTokens: numberField(event, 'input_tokens', 'inputTokens'),
        outputTokens: numberField(event, 'output_tokens', 'outputTokens'),
        cachedTokens: numberField(event, 'cached_tokens', 'cachedTokens'),
        costUsd: numberField(event, 'cost_usd', 'costUsd'),
        maxTurnsReached: event.max_turns_reached === true,
        budgetExhausted: event.budget_exhausted === true,
      };
    case 'tool_start':
      return {
        tool: textField(event, 'toolName', 'tool', 'name'),
        callId: textField(event, 'callId', 'call_id'),
        taskId: textField(event, 'taskId', 'task_id'),
        runInBackground: event.run_in_background === true,
      };
    case 'tool_result':
      return {
        tool: textField(event, 'toolName', 'tool', 'name'),
        callId: textField(event, 'callId', 'call_id'),
        status: textField(event, 'status'),
        durationMs: numberField(event, 'durationMs', 'duration_ms'),
        taskId: textField(event, 'taskId', 'task_id'),
      };
    case 'error':
      return { message: (textField(event, 'message', 'error') ?? 'turn failed').slice(0, 500) };
    case 'plan_update':
      return { status: textField(event, 'status') };
    case 'task_status':
      return { taskId: textField(event, 'taskId', 'task_id'), status: textField(event, 'status') };
    case 'batch_tool_start':
      return { count: numberField(event, 'count') ?? (Array.isArray(event.tools) ? event.tools.length : 0) };
    case 'agent_wait':
      return { reason: textField(event, 'reason') };
    case 'custom':
      return { name: textField(event, 'name') };
    default:
      return {};
  }
}

function messageOf(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
