// Remote direct-conversation view: the desktop's first-class window onto a server-side root agent.
// It owns no agent loop and no local workspace; messages and events are routed by the main process.
// The transcript itself is the local chat view, hosted through RemoteChatHost.createTranscript.
import { attachComposerCollapse, fitComposerInput, type ComposerCollapseController } from './composerCollapse';
import { hasChristmasKeyword, isChristmasEnabled, triggerChristmasBurst } from './christmas';
import { pastedFiles, type PastedFiles, type PastedImage } from './pastedFiles';
import { keepOwnAttachments, normalizeRemoteEvent, normalizeRemoteMessages, type RemoteEvent, type RemoteMessage } from './remoteProtocol';

export interface RemoteTranscriptHandle {
  root: HTMLElement;
  renderHistory(messages: RemoteMessage[], before?: HTMLElement | null): void;
  applyEvent(event: RemoteEvent): void;
  beginTurn(): void;
  scrollToBottom(force?: boolean): void;
  dispose(): void;
}

export interface RemoteChatHost {
  requestRenderContent(): void;
  requestRenderSidebar(): void;
  selectSessionsTab(tab: 'local' | 'server'): void;
  openSignIn(onSuccess?: () => void): void;
  toast(text: string, kind?: string): void;
  /** The local chat transcript, hosted for a server conversation; the remote view owns no renderer. */
  createTranscript(sessionId: string, agentName: string): RemoteTranscriptHandle;
  isPinnedRemote?(sessionId: string): boolean;
  togglePinRemote?(row: { serverUrl: string; sessionId: string; title: string; agentName: string }): void;
}

interface RemoteServer {
  serverUrl: string;
  name: string | null;
  userId: string | null;
  active: boolean;
}

interface RemoteAgent {
  id: string;
  name: string;
  description: string | null;
}

interface RemoteSessionRow {
  id: string;
  agentId: string | null;
  agentName: string | null;
  title: string | null;
  lastMessageAt: string | null;
}

/** The attachment descriptor the server accepts on send; the same shape the web composer produces. */
export interface RemoteAttachmentPayload {
  url: string;
  type: 'IMAGE' | 'VIDEO' | 'PDF' | 'FILE';
  fileName: string;
  contentType: string;
  category: 'multimodal' | 'sandbox';
  container: string;
  blobName: string;
}

type AttachmentKind = 'image' | 'video' | 'pdf' | 'file';

/** An uploaded-by-main file shown in the composer tray and on the optimistic user message. */
interface PendingRemoteAttachment {
  id: string;
  name: string;
  size: number;
  kind: AttachmentKind;
  preview: string | null;
  status: 'uploading' | 'ready' | 'failed';
  descriptor?: RemoteAttachmentPayload;
}

/** A user message the client added itself; history does not persist attachment metadata yet. */
interface RemoteChatMessage extends RemoteMessage {
  attachments?: PendingRemoteAttachment[];
  /** Sending timed out, so only the history can tell whether the server has it. */
  unconfirmed?: boolean;
}

const REMOTE_ICONS = {
  paperclip: '<path d="M21.44 11.05l-9.19 9.19a6 6 0 0 1-8.49-8.49l9.19-9.19a4 4 0 0 1 5.66 5.66l-9.2 9.19a2 2 0 0 1-2.83-2.83l8.49-8.48"/>',
  file: '<path d="M13 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9z"/><polyline points="13 2 13 9 20 9"/>',
  image: '<rect x="3" y="3" width="18" height="18" rx="2" ry="2"/><circle cx="8.5" cy="8.5" r="1.5"/><polyline points="21 15 16 10 5 21"/>',
  x: '<line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>',
} as const;

function remoteIcon(name: keyof typeof REMOTE_ICONS): SVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '2');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  svg.setAttribute('aria-hidden', 'true');
  svg.classList.add('ic');
  svg.innerHTML = REMOTE_ICONS[name];
  return svg;
}

function attachmentKindOf(contentType: string, fileName: string): AttachmentKind {
  if (contentType.startsWith('image/')) return 'image';
  if (contentType.startsWith('video/')) return 'video';
  if (contentType === 'application/pdf' || /\.pdf$/i.test(fileName)) return 'pdf';
  return 'file';
}

function baseNameOf(filePath: string): string {
  const parts = filePath.split(/[\\/]/);
  return parts[parts.length - 1] || filePath;
}

function fmtBytes(size: number): string {
  if (!Number.isFinite(size) || size <= 0) return '';
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(0)} KB`;
  return `${(size / 1024 / 1024).toFixed(1)} MB`;
}

interface RemoteChatState {
  serverUrl: string;
  sessionId: string;
  agentName: string;
  title: string;
  status: 'idle' | 'running' | 'error';
  connection: 'connecting' | 'connected' | 'reconnecting' | 'rejected' | 'closed';
  connectionMessage: string;
  attachmentUpload: boolean;
  attachments: PendingRemoteAttachment[];
  messages: RemoteChatMessage[];
  /** The shared local transcript renderer; this view only feeds it server events. */
  transcript: RemoteTranscriptHandle | null;
  turnActive: boolean;
  loading: boolean;
  subscribing: boolean;
  sending: boolean;
  sendError: string | null;
  historyHasMore: boolean;
  oldestSeq: number | null;
  preTurnMaxSeq: number;
  savedScrollTop: number | null;
}

let host: RemoteChatHost | null = null;
let active: RemoteChatState | null = null;
let mounted: HTMLElement | null = null;
let mountedKey = '';
let statusEl: HTMLElement | null = null;
let composerWrapEl: HTMLElement | null = null;
let composerEl: HTMLTextAreaElement | null = null;
let composerCollapse: ComposerCollapseController | null = null;
let sendButton: HTMLButtonElement | null = null;
let attachButton: HTMLButtonElement | null = null;
let attachTrayEl: HTMLElement | null = null;
let bannerEl: HTMLElement | null = null;
let loadToken = 0;
let pickerEl: HTMLElement | null = null;
let pickerOpening = false;

let cachedServers: RemoteServer[] | null = null;
let cachedSessions: RemoteSessionRow[] = [];
let cachedTotal = 0;
let visibleSessionCount = 12;
let loadingMoreSessions = false;
let cachedServerUrl = '';
let sessionsLoading = false;
let sessionsLoaded = false;
let sessionsError: string | null = null;
let pickerAgents: RemoteAgent[] = [];
let pickerAgentFilter = '';
let pickerSelectedIndex = 0;
let disposePickerKeydown: (() => void) | null = null;
const capabilityCache = new Map<string, Record<string, unknown>>();

async function attachmentUploadSupported(serverUrl: string): Promise<boolean> {
  let capabilities = capabilityCache.get(serverUrl);
  if (!capabilities) {
    try {
      capabilities = await window.coreai.remoteCapabilities(serverUrl);
      if (capabilities) capabilityCache.set(serverUrl, capabilities);
    } catch {
      return false;
    }
  }
  return capabilities?.attachment_upload === true;
}

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text != null) node.textContent = text;
  return node;
}

function toast(text: string, kind = ''): void {
  host?.toast(text, kind);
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

function formatTime(value: string | null | undefined): string {
  if (!value) return '';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
}

function serverHost(serverUrl: string): string {
  try {
    return new URL(serverUrl).host;
  } catch {
    return serverUrl;
  }
}

function activeServers(): RemoteServer[] {
  return (cachedServers ?? []).filter((server) => server.serverUrl);
}

function findServer(serverUrl: string): RemoteServer | null {
  return (cachedServers ?? []).find((server) => server.serverUrl === serverUrl) ?? null;
}

async function loadServers(force = false): Promise<RemoteServer[]> {
  if (cachedServers && !force) return cachedServers;
  try {
    cachedServers = (await window.coreai.remoteServers()) as RemoteServer[];
  } catch {
    cachedServers = [];
  }
  return cachedServers;
}

function preferredServer(): RemoteServer | null {
  return activeServers().find((server) => server.active) ?? activeServers()[0] ?? null;
}

async function loadSessions(force = false): Promise<void> {
  const server = preferredServer();
  if (!server) {
    cachedSessions = [];
    cachedTotal = 0;
    cachedServerUrl = '';
    sessionsLoaded = true;
    sessionsError = null;
    return;
  }
  if (sessionsLoading) return;
  if (sessionsLoaded && !force && cachedServerUrl === server.serverUrl) return;
  sessionsLoading = true;
  sessionsError = null;
  try {
    const result = await window.coreai.remoteSessions(server.serverUrl, 0, 20);
    cachedSessions = (result?.sessions ?? []) as RemoteSessionRow[];
    cachedTotal = typeof result?.total === 'number' ? result.total : cachedSessions.length;
    visibleSessionCount = Math.max(12, Math.min(visibleSessionCount, cachedSessions.length || 12));
    cachedServerUrl = server.serverUrl;
    sessionsLoaded = true;
    sessionsError = null;
  } catch (error) {
    cachedSessions = [];
    cachedTotal = 0;
    cachedServerUrl = server.serverUrl;
    sessionsLoaded = true;
    sessionsError = cleanError(error);
  } finally {
    sessionsLoading = false;
  }
}

async function loadMoreRemoteSessions(): Promise<void> {
  if (loadingMoreSessions) return;
  const server = preferredServer();
  if (!server) return;
  if (visibleSessionCount < cachedSessions.length) {
    visibleSessionCount += 12;
    host?.requestRenderSidebar();
    return;
  }
  if (cachedSessions.length >= cachedTotal) return;
  loadingMoreSessions = true;
  host?.requestRenderSidebar();
  try {
    const result = await window.coreai.remoteSessions(server.serverUrl, cachedSessions.length, 20);
    const nextRows = (result?.sessions ?? []) as RemoteSessionRow[];
    const seen = new Set(cachedSessions.map((r) => r.id));
    for (const row of nextRows) {
      if (!seen.has(row.id)) cachedSessions.push(row);
    }
    if (typeof result?.total === 'number') cachedTotal = result.total;
    else cachedTotal = cachedSessions.length;
    visibleSessionCount = cachedSessions.length;
  } catch (error) {
    toast(`Could not load more conversations: ${cleanError(error)}`, 'error');
  } finally {
    loadingMoreSessions = false;
    host?.requestRenderSidebar();
  }
}

export function getCachedRemoteSessions(): { serverUrl: string; sessions: RemoteSessionRow[] } {
  return { serverUrl: cachedServerUrl, sessions: [...cachedSessions] };
}

export function configureRemoteChat(next: RemoteChatHost): void {
  host = next;
}

export function resetRemoteChatCache(): void {
  cachedServers = null;
  cachedSessions = [];
  cachedTotal = 0;
  visibleSessionCount = 12;
  sessionsLoaded = false;
  sessionsError = null;
  cachedServerUrl = '';
  capabilityCache.clear();
  if (active) deactivateRemoteSession();
}

export function remoteSessionActive(): boolean {
  return active != null;
}

export function activeRemoteSessionId(): string | null {
  return active?.sessionId ?? null;
}

export function activeRemoteServerUrl(): string | null {
  return active?.serverUrl ?? null;
}

export function deactivateRemoteSession(): void {
  if (active) {
    void window.coreai.remoteUnsubscribe(active.serverUrl, active.sessionId).catch(() => undefined);
    active.transcript?.dispose();
  }
  active = null;
  mounted = null;
  mountedKey = '';
  composerWrapEl = null;
  composerEl = null;
  composerCollapse = null;
  sendButton = null;
  attachButton = null;
  attachTrayEl = null;
  statusEl = null;
  bannerEl = null;
}

export function openRemoteConversation(serverUrl: string, sessionId: string, agentName?: string | null, title?: string | null): void {
  if (!serverUrl || !sessionId) return;
  if (active && active.serverUrl === serverUrl && active.sessionId === sessionId) {
    host?.selectSessionsTab('server');
    host?.requestRenderContent();
    return;
  }
  deactivateRemoteSession();
  active = {
    serverUrl,
    sessionId,
    agentName: agentName ?? 'Cloud agent',
    title: title ?? '',
    status: 'idle',
    connection: 'connecting',
    connectionMessage: '',
    attachmentUpload: false,
    attachments: [],
    messages: [],
    transcript: null,
    turnActive: false,
    loading: true,
    subscribing: false,
    sending: false,
    sendError: null,
    historyHasMore: false,
    oldestSeq: null,
    preTurnMaxSeq: 0,
    savedScrollTop: null,
  };
  host?.selectSessionsTab('server');
  host?.requestRenderContent();
  void subscribeAndLoad();
}

async function reconnectRemoteSession(): Promise<void> {
  const current = active;
  if (!current) return;
  current.subscribing = false;
  current.connection = 'connecting';
  current.connectionMessage = '';
  current.sendError = null;
  paintBanner();
  paintStatus();
  await window.coreai.remoteUnsubscribe(current.serverUrl, current.sessionId).catch(() => undefined);
  if (active !== current) return;
  await subscribeAndLoad();
}

async function subscribeAndLoad(): Promise<void> {
  const current = active;
  if (!current) return;
  const token = ++loadToken;
  if (!current.subscribing) {
    current.subscribing = true;
    try {
      await window.coreai.remoteSubscribe(current.serverUrl, current.sessionId);
    } catch (error) {
      current.connection = 'rejected';
      current.connectionMessage = cleanError(error);
    }
  }
  try {
    const snapshot = await window.coreai.remoteSnapshot(current.serverUrl, current.sessionId);
    if (token !== loadToken || active !== current) return;
    if (snapshot?.agentName) current.agentName = String(snapshot.agentName);
    if (snapshot?.title) current.title = String(snapshot.title);
    current.status = String(snapshot?.status ?? 'idle') === 'running' ? 'running' : 'idle';
  } catch (error) {
    if (token !== loadToken || active !== current) return;
    current.connection = 'rejected';
    current.connectionMessage = cleanError(error);
  }
  await loadHistoryPage(current, null);
  current.attachmentUpload = await attachmentUploadSupported(current.serverUrl);
  paintChat();
}

async function loadHistoryPage(current: RemoteChatState, beforeSeq: number | null): Promise<boolean> {
  const token = loadToken;
  try {
    const history = await window.coreai.remoteHistory(current.serverUrl, current.sessionId, beforeSeq, 50);
    if (token !== loadToken || active !== current) return false;
    const rows: RemoteChatMessage[] = normalizeRemoteMessages(history?.messages);
    if (beforeSeq == null) {
      current.messages = [...rows, ...notStoredYet(rows, current.messages)];
    } else {
      current.messages = mergeMessages(rows, current.messages);
    }
    current.historyHasMore = history?.hasMore === true;
    current.oldestSeq = typeof history?.oldestSeq === 'number' ? history.oldestSeq : null;
    current.loading = false;
    return true;
  } catch (error) {
    if (token !== loadToken || active !== current) return false;
    current.loading = false;
    current.sendError = cleanError(error);
    return false;
  }
}

/**
 * A message can be on its way while the history before it is being read, and the server stores it only
 * after it has copied the files. It stays on screen until then.
 */
function notStoredYet(rows: RemoteChatMessage[], previous: RemoteChatMessage[]): RemoteChatMessage[] {
  return keepOwnAttachments(rows, previous).filter((message) => !message.unconfirmed);
}

function mergeMessages(older: RemoteMessage[], current: RemoteMessage[]): RemoteMessage[] {
  const seen = new Set(current.map((message) => `${message.role}\u0000${message.seq ?? ''}\u0000${message.content}`));
  return [...older.filter((message) => !seen.has(`${message.role}\u0000${message.seq ?? ''}\u0000${message.content}`)), ...current];
}

function cleanError(error: unknown): string {
  const message = error instanceof Error ? error.message : String((error as { message?: string })?.message ?? error);
  return message.replace(/^Error invoking remote method '[^']*':\s*(Error:\s*)?/, '');
}

function loadEarlierButton(current: RemoteChatState): HTMLElement {
  const more = el('button', 'remote-more', 'Load earlier messages');
  more.onclick = async () => {
    if (current.turnActive) {
      toast('Wait for the current response to finish before loading earlier messages');
      return;
    }
    more.disabled = true;
    const ok = await loadHistoryPage(current, current.oldestSeq);
    if (active !== current) return;
    if (ok) {
      if (!current.turnActive) renderRemoteMessages(current, 'preserve');
    } else {
      more.disabled = false;
      paintBanner();
    }
  };
  return more;
}

/** Renders one conversation into the shared transcript, keeping the paging affordance on top. */
function renderRemoteMessages(current: RemoteChatState, behavior: 'bottom' | 'preserve' = 'bottom'): void {
  if (!current.transcript) return;
  const scroller = current.transcript.root.querySelector('.transcript') as HTMLElement | null;
  const previousHeight = scroller?.scrollHeight ?? 0;
  const previousTop = scroller?.scrollTop ?? 0;
  current.transcript.renderHistory(current.messages, current.historyHasMore ? loadEarlierButton(current) : null);
  if (behavior === 'preserve' && scroller) {
    scroller.scrollTop = previousTop + (scroller.scrollHeight - previousHeight);
    return;
  }
  current.transcript.scrollToBottom(true);
}

function paintChat(): void {
  if (!active) return;
  if (!mounted || mountedKey !== chatKey()) {
    host?.requestRenderContent();
    return;
  }
  // While a turn streams, the transcript owns its own DOM; re-rendering history here would erase
  // the live bubble. History is repainted once the turn settles.
  if (!active.turnActive) renderRemoteMessages(active, 'preserve');
  updateHeader();
  paintBanner();
  paintStatus();
}

function chatKey(): string {
  return active ? `${active.serverUrl}\u0000${active.sessionId}` : '';
}

export function mountRemoteHome(container: HTMLElement): void {
  container.replaceChildren();
  const root = el('div', 'chat remote-chat remote-home-chat');
  const main = el('div', 'chat-main');
  const header = el('div', 'chat-header remote-chat-header');
  const titleWrap = el('div', 'remote-chat-title');
  const server = preferredServer();
  titleWrap.append(el('span', 'chat-title', 'Cloud'));
  if (server) {
    titleWrap.append(el('span', 'remote-meta', serverHost(server.serverUrl)));
  }
  header.append(titleWrap);
  main.append(header);

  const empty = el('div', 'remote-empty remote-home');
  if (!cachedServers) {
    empty.append(el('div', 'remote-empty-title', 'Cloud'));
    empty.append(el('div', 'remote-empty-body', 'Checking sign-in…'));
    void loadServers()
      .then(() => loadSessions())
      .then(() => {
        host?.requestRenderSidebar();
        host?.requestRenderContent();
      });
  } else if (!server) {
    empty.append(el('div', 'remote-empty-title', 'Sign in to use Cloud'));
    empty.append(el('div', 'remote-empty-body',
      'Cloud agents run on your core-ai server and can’t access files on this computer.'));
    const signIn = el('button', 'remote-home-action', 'Sign in') as HTMLButtonElement;
    signIn.type = 'button';
    signIn.onclick = () => host?.openSignIn();
    empty.append(signIn);
    empty.append(el('div', 'remote-home-note', 'Local chats work without signing in.'));
  } else {
    empty.append(el('div', 'remote-empty-title', 'Start a cloud chat'));
    empty.append(el('div', 'remote-empty-body',
      `Conversations on ${serverHost(server.serverUrl)} stay synced with Web and stay isolated from this computer’s local workspace and files.`));
    const choose = el('button', 'remote-home-action', 'Choose an agent') as HTMLButtonElement;
    choose.type = 'button';
    choose.onclick = () => void startRemoteConversation();
    empty.append(choose);
  }
  main.append(empty);
  root.append(main);
  container.replaceChildren(root);
}

export function mountRemoteContent(container: HTMLElement): void {
  if (!active) {
    container.replaceChildren();
    return;
  }
  if (mounted && chatKey() === mountedKey) {
    container.replaceChildren(mounted);
    const scroller = active.transcript?.root.querySelector('.transcript') as HTMLElement | null;
    if (scroller) {
      if (active.savedScrollTop != null) scroller.scrollTop = active.savedScrollTop;
      else active.transcript?.scrollToBottom(true);
    }
    composerCollapse?.syncWithFocus();
    return;
  }
  const root = el('div', 'chat remote-chat');
  const main = el('div', 'chat-main');
  const header = el('div', 'chat-header remote-chat-header');
  const titleWrap = el('div', 'remote-chat-title');
  const title = el('span', 'chat-title');
  title.dataset.role = 'title';
  const badge = el('span', 'remote-badge', 'Cloud');
  titleWrap.append(title, badge);
  const meta = el('span', 'remote-meta');
  meta.dataset.role = 'meta';
  titleWrap.append(meta);
  const actions = el('div', 'remote-header-actions');
  const sessionLink = () =>
    `${active?.serverUrl ?? ''}/chat?sessionId=${encodeURIComponent(active?.sessionId ?? '')}`;
  const forkButton = el('button', 'remote-link', 'Fork');
  forkButton.title = 'Fork this cloud conversation into a new branch';
  forkButton.onclick = () => {
    if (!active) return;
    openRemoteForkDialog(active.serverUrl, active.sessionId, active.title || active.agentName);
  };
  const copyButton = el('button', 'remote-link', 'Copy link');
  copyButton.onclick = async () => {
    try {
      await copyText(sessionLink());
      toast('Link copied');
    } catch {
      toast('Could not copy the link', 'error');
    }
  };
  const web = el('button', 'remote-link', 'Open in Web');
  web.onclick = () => {
    void window.coreai.openExternal(sessionLink());
  };
  actions.append(el('span', 'remote-run-state'), forkButton, copyButton, web);
  header.append(titleWrap, actions);
  (actions.querySelector('.remote-run-state') as HTMLElement).dataset.role = 'run';

  bannerEl = el('div', 'remote-banner');
  bannerEl.hidden = true;
  // Same transcript component as a local session: streaming, reasoning sections, tool rows,
  // per-origin chips and history all come from the shared view.
  if (!active.transcript) active.transcript = host?.createTranscript(active.sessionId, active.agentName) ?? null;
  if (active.transcript) renderRemoteMessages(active, 'preserve');

  const composer = el('div', 'composer remote-composer');
  const card = el('div', 'composer-card');
  const inputRow = el('div', 'composer-input-row');
  composerEl = el('textarea');
  const collapsedPlaceholder = 'Message the cloud agent…';
  const expandedPlaceholder = 'Message the cloud agent…';
  composerEl.rows = 1;
  composerEl.placeholder = collapsedPlaceholder;
  composerEl.onkeydown = (event) => {
    const imeEnter = event.isComposing || event.keyCode === 229;
    if (event.key === 'Enter' && !event.shiftKey && !imeEnter) {
      event.preventDefault();
      void sendRemoteMessage();
    }
  };
  composerWrapEl = composer;
  composerEl.oninput = () => {
    if (composerEl) fitComposerInput(composer, composerEl);
    paintStatus();
  };
  composerEl.addEventListener('paste', (event) => void pasteRemoteAttachments(event));
  attachButton = el('button', 'composer-attach-btn') as HTMLButtonElement;
  attachButton.type = 'button';
  attachButton.append(remoteIcon('paperclip'));
  attachButton.title = 'Attach images or files — or paste them into the message. They upload to the cloud conversation';
  attachButton.onclick = () => void chooseRemoteAttachments();
  statusEl = el('div', 'composer-controls remote-composer-controls');
  const controlsLeft = el('div', 'composer-controls-left');
  controlsLeft.append(attachButton, el('span', 'remote-control-label', 'Cloud · isolated from local files'));
  const controlsRight = el('div', 'composer-controls-right');
  const statusSpan = el('span', 'remote-status');
  statusSpan.dataset.role = 'status';
  sendButton = el('button', 'composer-send-btn remote-send') as HTMLButtonElement;
  sendButton.type = 'button';
  sendButton.setAttribute('aria-label', 'Send message');
  sendButton.innerHTML = '<svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><line x1="12" y1="19" x2="12" y2="5"/><polyline points="5 12 12 5 19 12"/></svg>';
  sendButton.onclick = () => {
    if (active?.status === 'running') void stopRemoteTurn();
    else void sendRemoteMessage();
  };
  controlsRight.append(statusSpan, sendButton);
  statusEl.append(controlsLeft, controlsRight);
  attachTrayEl = el('div', 'composer-attachments');
  attachTrayEl.hidden = true;
  inputRow.append(composerEl);
  card.append(attachTrayEl, inputRow, statusEl);
  composer.append(card);
  composerCollapse = attachComposerCollapse(composer, composerEl, { expandedPlaceholder, collapsedPlaceholder });

  main.append(header, bannerEl);
  if (active.transcript) {
    const scroller = active.transcript.root.querySelector('.transcript') as HTMLElement | null;
    const tracked = active;
    scroller?.addEventListener('scroll', () => {
      if (active === tracked) tracked.savedScrollTop = scroller.scrollTop;
    });
    main.append(active.transcript.root);
  }
  main.append(composer);
  root.append(main);
  mounted = root;
  mountedKey = chatKey();
  container.replaceChildren(root);
  updateHeader();
  paintBanner();
  paintStatus();
}

function updateHeader(): void {
  if (!mounted || !active) return;
  const titleText = active.title || active.agentName || 'Cloud agent';
  const title = mounted.querySelector('[data-role="title"]') as HTMLElement | null;
  if (title) title.textContent = titleText;
  const server = findServer(active.serverUrl);
  const account = server?.userId ?? server?.name ?? '';
  const fullTooltip = `${active.agentName} · ${serverHost(active.serverUrl)}${account ? ` · ${account}` : ''}`;
  const titleWrap = mounted.querySelector('.remote-chat-title') as HTMLElement | null;
  if (titleWrap) titleWrap.title = fullTooltip;
  const meta = mounted.querySelector('[data-role="meta"]') as HTMLElement | null;
  if (meta) {
    const showAgent = Boolean(active.agentName && active.agentName !== titleText);
    meta.textContent = showAgent ? active.agentName : '';
    meta.hidden = !showAgent;
  }
  const run = mounted.querySelector('[data-role="run"]') as HTMLElement | null;
  if (run) {
    run.textContent = active.status === 'running' ? 'Running in cloud' : 'Idle';
    run.classList.toggle('running', active.status === 'running');
  }
}

function paintBanner(): void {
  if (!bannerEl || !active) return;
  if (active.connection === 'connected') {
    if (!active.sendError) {
      bannerEl.hidden = true;
      return;
    }
    bannerEl.hidden = false;
    bannerEl.replaceChildren();
    bannerEl.append(el('span', undefined, active.sendError));
    const dismiss = el('button', 'remote-banner-action', 'Dismiss');
    dismiss.onclick = () => {
      if (!active) return;
      active.sendError = null;
      paintBanner();
    };
    bannerEl.append(dismiss);
    return;
  }
  bannerEl.hidden = false;
  bannerEl.replaceChildren();
  const text = active.connection === 'connecting'
    ? 'Connecting to the server…'
    : active.connection === 'reconnecting'
      ? 'Connection interrupted — the task may still be running on the server. Reconnecting…'
      : `Cannot reach this conversation: ${active.connectionMessage || 'unknown error'}`;
  bannerEl.append(el('span', undefined, text));
  if (active.connection === 'rejected' || active.connection === 'closed') {
    const reconnect = el('button', 'remote-banner-action', 'Reconnect');
    reconnect.onclick = () => void reconnectRemoteSession();
    bannerEl.append(reconnect);
  }
}

const MAX_REMOTE_ATTACHMENTS = 10;

/**
 * Composer tray: files are uploaded by the main process to this conversation's storage prefix and
 * only become sendable once every descriptor is ready. Removal before send just drops the chip.
 */
function paintComposerAttachments(): void {
  if (attachButton) {
    const supported = active?.attachmentUpload === true;
    attachButton.hidden = !supported;
    attachButton.disabled = !active || active.connection !== 'connected' || active.sending;
  }
  if (!attachTrayEl) return;
  attachTrayEl.replaceChildren();
  const attachments = active?.attachments ?? [];
  attachTrayEl.hidden = attachments.length === 0;
  for (const attachment of attachments) attachTrayEl.append(pendingAttachmentEl(attachment, true));
}

function pendingAttachmentEl(attachment: PendingRemoteAttachment, removable: boolean): HTMLElement {
  if (attachment.kind === 'image' && attachment.preview) {
    const tile = el('div', 'attachment-image-tile');
    tile.title = `${attachment.name}${attachment.size ? ` · ${fmtBytes(attachment.size)}` : ''}`;
    tile.classList.toggle('uploading', attachment.status === 'uploading');
    const image = el('img', undefined) as HTMLImageElement;
    image.src = attachment.preview;
    image.alt = attachment.name;
    image.onclick = () => openRemotePreview(attachment.preview as string, attachment.name, attachment.size);
    tile.append(image);
    if (removable) tile.append(removeAttachmentButton(attachment));
    return tile;
  }
  const chip = el('div', 'attachment-chip');
  chip.title = `${attachment.name}${attachment.size ? ` · ${fmtBytes(attachment.size)}` : ''}`;
  chip.classList.toggle('uploading', attachment.status === 'uploading');
  chip.classList.toggle('failed', attachment.status === 'failed');
  chip.append(remoteIcon('file'));
  chip.append(el('span', 'attachment-name', attachment.name));
  chip.append(el('span', 'attachment-size',
    attachment.status === 'uploading' ? 'Uploading…' : attachment.status === 'failed' ? 'Failed' : fmtBytes(attachment.size)));
  if (removable) chip.append(removeAttachmentButton(attachment));
  return chip;
}

function removeAttachmentButton(attachment: PendingRemoteAttachment): HTMLButtonElement {
  const remove = el('button', 'attachment-remove') as HTMLButtonElement;
  remove.type = 'button';
  remove.append(remoteIcon('x'));
  remove.title = 'Remove attachment';
  remove.onclick = (event) => {
    event.stopPropagation();
    removeRemoteAttachment(attachment.id);
  };
  return remove;
}

function openRemotePreview(src: string, name: string, size: number): void {
  const overlay = el('div', 'attachment-lightbox');
  const inner = el('div', 'lightbox-inner');
  const figure = el('figure', 'lightbox-figure');
  const image = el('img', undefined) as HTMLImageElement;
  image.src = src;
  image.alt = name;
  figure.append(image, el('figcaption', 'lightbox-caption', `${name}${size ? ` · ${fmtBytes(size)}` : ''}`));
  inner.append(figure);
  overlay.append(inner);
  document.body.append(overlay);
  const close = () => {
    overlay.remove();
    document.removeEventListener('keydown', onKey);
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') close();
  };
  document.addEventListener('keydown', onKey);
  overlay.addEventListener('click', close);
}

async function chooseRemoteAttachments(): Promise<void> {
  const current = active;
  if (!current || !current.attachmentUpload) return;
  if (current.connection !== 'connected') {
    toast('The connection is not ready — reconnect before attaching files');
    return;
  }
  let picked: { paths?: string[] } | null = null;
  try {
    picked = await window.coreai.pickAttachments();
  } catch (error) {
    toast(`Attach failed: ${cleanError(error)}`, 'error');
    return;
  }
  const paths = (picked?.paths ?? []).filter((entry) => typeof entry === 'string' && entry.trim());
  if (!paths.length || active !== current) return;
  attachRemoteFiles(current, { paths, images: [] });
}

async function pasteRemoteAttachments(event: ClipboardEvent): Promise<void> {
  const current = active;
  const pasted = pastedFiles(event.clipboardData, (file) => window.coreai.pathForFile(file));
  if (!current || !pasted) return;
  event.preventDefault();
  if (current.connection !== 'connected') {
    toast('The connection is not ready — reconnect before attaching files');
    return;
  }
  // Asked again rather than read from the state: a conversation that just opened may not know yet.
  if (!await attachmentUploadSupported(current.serverUrl)) {
    toast('This server does not accept attachments', 'error');
    return;
  }
  if (active === current) attachRemoteFiles(current, pasted);
}

function attachRemoteFiles(current: RemoteChatState, { paths, images }: PastedFiles): void {
  const sources: Array<{ name: string; upload(attachment: PendingRemoteAttachment): Promise<void> }> = [
    ...paths.map((filePath) => ({
      name: baseNameOf(filePath),
      upload: (attachment: PendingRemoteAttachment) => uploadRemoteAttachment(current, attachment, filePath),
    })),
    ...images.map((image) => ({
      name: image.name,
      upload: (attachment: PendingRemoteAttachment) => uploadPastedImage(current, attachment, image),
    })),
  ];
  for (const { name, upload } of sources) {
    if (current.attachments.length >= MAX_REMOTE_ATTACHMENTS) {
      toast(`At most ${MAX_REMOTE_ATTACHMENTS} attachments per message`);
      break;
    }
    const attachment: PendingRemoteAttachment = {
      id: crypto.randomUUID(),
      name,
      size: 0,
      kind: attachmentKindOf('', name),
      preview: null,
      status: 'uploading',
    };
    current.attachments.push(attachment);
    paintStatus();
    void upload(attachment);
  }
  composerEl?.focus();
}

/** Uploads read a file, so a picture from the clipboard is written to the staging directory first. */
async function uploadPastedImage(current: RemoteChatState, attachment: PendingRemoteAttachment, image: PastedImage): Promise<void> {
  let copy = '';
  try {
    const entry = { name: image.name, data: await image.file.arrayBuffer() };
    // A folder of its own: the same picture pasted twice would share one copy, and it is deleted below.
    const folder = `${current.sessionId}/${attachment.id}`;
    const { attachments: [staged], skipped: [refused] } = await window.coreai.stageAttachmentBuffers(folder, [entry]);
    if (!staged) throw new Error(refused?.reason ?? 'the picture could not be read');
    copy = staged.path;
    attachment.kind = 'image';
    attachment.preview = staged.preview ?? null;
    paintStatus();
    await uploadRemoteAttachment(current, attachment, copy);
  } catch (error) {
    dropFailedUpload(current, attachment, error);
  } finally {
    if (copy) void window.coreai.removeAttachment(copy).catch(() => undefined);
  }
}

/** The sandbox keeps the files of a message in one folder, so two of the same name need one of their own. */
function separateNames(attachments: PendingRemoteAttachment[]): void {
  const taken = new Set<string>();
  for (const attachment of attachments) {
    const { name } = attachment;
    const dot = name.lastIndexOf('.') > 0 ? name.lastIndexOf('.') : name.length;
    for (let count = 2; taken.has(attachment.name); count += 1) attachment.name = `${name.slice(0, dot)}-${count}${name.slice(dot)}`;
    if (attachment.descriptor) attachment.descriptor.fileName = attachment.name;
    taken.add(attachment.name);
  }
}

function dropFailedUpload(current: RemoteChatState, attachment: PendingRemoteAttachment, error: unknown): void {
  if (active !== current || !current.attachments.includes(attachment)) return;
  current.attachments = current.attachments.filter((entry) => entry !== attachment);
  toast(`Upload failed for ${attachment.name}: ${cleanError(error)}`, 'error');
  paintChat();
}

async function uploadRemoteAttachment(current: RemoteChatState, attachment: PendingRemoteAttachment, filePath: string): Promise<void> {
  try {
    const upload = await window.coreai.remoteUploadAttachment(current.serverUrl, current.sessionId, filePath);
    if (active !== current || !current.attachments.includes(attachment)) return;
    attachment.status = 'ready';
    attachment.name = upload.fileName || attachment.name;
    attachment.size = upload.size;
    attachment.kind = attachmentKindOf(upload.contentType, attachment.name);
    attachment.preview = upload.preview ?? null;
    attachment.descriptor = {
      url: upload.url,
      type: upload.type,
      fileName: attachment.name,
      contentType: upload.contentType,
      category: upload.category,
      container: upload.container,
      blobName: upload.blobName,
    };
  } catch (error) {
    dropFailedUpload(current, attachment, error);
    return;
  }
  paintChat();
}

function removeRemoteAttachment(id: string): void {
  if (!active) return;
  active.attachments = active.attachments.filter((entry) => entry.id !== id);
  paintStatus();
}

function paintStatus(): void {
  if (!active) return;
  const status = statusEl?.querySelector('[data-role="status"]') as HTMLElement | null;
  if (status) {
    status.textContent = active.status === 'running'
      ? 'Running…'
      : active.connection === 'connecting' ? 'Connecting…' : active.connection === 'connected' ? '' : 'Disconnected';
    status.classList.toggle('running', active.status === 'running');
  }
  if (sendButton) {
    const uploading = active.attachments.some((attachment) => attachment.status === 'uploading');
    const running = active.status === 'running';
    const hasContent = Boolean((composerEl?.value ?? '').trim()) || active.attachments.some((a) => a.status === 'ready');
    const festive = !running && isChristmasEnabled() && hasChristmasKeyword(composerEl?.value ?? '');
    sendButton.classList.toggle('is-stop', running);
    sendButton.classList.toggle('christmas-send-glow', festive);
    sendButton.title = running ? 'Stop cloud run' : 'Send message';
    sendButton.setAttribute('aria-label', running ? 'Stop cloud run' : 'Send message');
    sendButton.innerHTML = running
      ? '<svg class="ic" viewBox="0 0 24 24" fill="currentColor" stroke="none"><rect x="6" y="6" width="12" height="12" rx="2.5"/></svg>'
      : '<svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><line x1="12" y1="19" x2="12" y2="5"/><polyline points="5 12 12 5 19 12"/></svg>';
    sendButton.disabled = running
      ? active.connection !== 'connected'
      : active.connection !== 'connected' || active.sending || uploading || !hasContent;
  }
  paintComposerAttachments();
}

async function sendRemoteMessage(): Promise<void> {
  const current = active;
  if (!current || !composerEl) return;
  if (current.attachments.some((attachment) => attachment.status === 'uploading')) {
    toast('Attachments are still uploading — wait for them to finish');
    return;
  }
  const text = composerEl.value.trim();
  const ready = current.attachments.filter((attachment) => attachment.status === 'ready' && attachment.descriptor);
  if (!text && ready.length === 0) return;
  if (isChristmasEnabled() && hasChristmasKeyword(text)) {
    triggerChristmasBurst('Merry Christmas! Wishing you a magical holiday!');
  }
  if (current.status === 'running') {
    toast('The server agent is still running; stop it before sending another message');
    return;
  }
  if (current.connection !== 'connected') {
    toast('The connection is not ready — reconnect before sending');
    return;
  }
  separateNames(ready);
  current.sending = true;
  current.sendError = null;
  current.preTurnMaxSeq = maxSeqOf(current.messages);
  composerEl.value = '';
  if (composerWrapEl) fitComposerInput(composerWrapEl, composerEl);
  current.attachments = [];
  current.messages.push({ role: 'user', content: text, timestamp: new Date().toISOString(), attachments: ready });
  current.turnActive = true;
  current.status = 'running';
  renderRemoteMessages(current);
  current.transcript?.beginTurn();
  paintChat();
  try {
    await window.coreai.remoteSend(current.serverUrl, current.sessionId, text,
      ready.map((attachment) => attachment.descriptor as RemoteAttachmentPayload));
    if (active === current) composerCollapse?.collapse();
  } catch (error) {
    const message = cleanError(error);
    if (/SESSION_BUSY/i.test(message)) {
      toast('Another turn is already running on this session');
      current.messages.pop();
      current.turnActive = false;
      current.status = 'running';
      renderRemoteMessages(current);
    } else if (/REQUEST_IN_PROGRESS/i.test(message)) {
      current.sendError = 'The previous request is still being confirmed. Check the conversation before sending again.';
      current.status = 'idle';
      current.turnActive = false;
      current.messages.pop();
      renderRemoteMessages(current);
    } else if (/timeout|ECONNRESET|socket hang up|network/i.test(message)) {
      // The command may or may not have reached the server; never auto-resend it.
      const last = current.messages.at(-1);
      if (last) last.unconfirmed = true;
      current.sendError = `Send status unknown: ${message}. The server may still be running this message; check the conversation before retrying.`;
    } else {
      current.sendError = `Send failed: ${message}`;
      current.status = 'idle';
      current.turnActive = false;
      current.messages.pop();
      if (active === current && composerEl) {
        if (!composerEl.value.trim()) composerEl.value = text;
        if (composerWrapEl) fitComposerInput(composerWrapEl, composerEl);
        // More may have been pasted meanwhile.
        current.attachments = [...ready, ...current.attachments];
        if (current.attachments.length > MAX_REMOTE_ATTACHMENTS) {
          current.attachments = current.attachments.slice(0, MAX_REMOTE_ATTACHMENTS);
          toast(`At most ${MAX_REMOTE_ATTACHMENTS} attachments per message`);
        }
      }
      renderRemoteMessages(current);
    }
  } finally {
    if (active === current) current.sending = false;
    paintChat();
  }
}

export async function cancelActiveRemoteTurn(): Promise<boolean> {
  if (!active || active.status !== 'running') return false;
  await stopRemoteTurn();
  return true;
}

async function stopRemoteTurn(): Promise<void> {
  const current = active;
  if (!current) return;
  try {
    const result = await window.coreai.remoteCancel(current.serverUrl, current.sessionId);
    if (!result?.cancelled && active === current) {
      toast('No running turn on the server');
      current.status = 'idle';
      current.turnActive = false;
      updateHeader();
      paintStatus();
      void refreshAfterTurn(12);
    }
  } catch (error) {
    toast(`Stop failed: ${cleanError(error)}`, 'error');
  }
}

function maxSeqOf(messages: RemoteMessage[]): number {
  let max = 0;
  for (const message of messages) {
    if (typeof message.seq === 'number' && message.seq > max) max = message.seq;
  }
  return max;
}

async function refreshAfterTurn(attempt = 0): Promise<void> {
  const current = active;
  if (!current) return;
  const token = loadToken;
  try {
    const history = await window.coreai.remoteHistory(current.serverUrl, current.sessionId, null, 50);
    if (token !== loadToken || active !== current) return;
    const rows: RemoteChatMessage[] = normalizeRemoteMessages(history?.messages);
    if (current.turnActive && !historyHasAnswer(rows, current.preTurnMaxSeq)) {
      if (attempt < 12) {
        setTimeout(() => void refreshAfterTurn(attempt + 1), 250);
        return;
      }
      current.turnActive = false;
    }
    const unstored = notStoredYet(rows, current.messages);
    // Sent right after the answer this history is about; its own turn has begun.
    const next = current.status === 'running' ? unstored : [];
    current.messages = [...rows, ...next];
    current.turnActive = next.length > 0;
    current.historyHasMore = history?.hasMore === true;
    current.oldestSeq = typeof history?.oldestSeq === 'number' ? history.oldestSeq : null;
    renderRemoteMessages(current);
    if (current.turnActive) current.transcript?.beginTurn();
    paintChat();
    sessionsLoaded = false;
    host?.requestRenderSidebar();
  } catch {
    if (attempt >= 12 && active === current) current.turnActive = false;
  }
}

function historyHasAnswer(messages: RemoteMessage[], minSeq: number): boolean {
  const fresh = minSeq > 0
    ? messages.filter((message) => typeof message.seq === 'number' && message.seq > minSeq)
    : messages;
  const lastUser = fresh.map((message) => message.role).lastIndexOf('user');
  if (lastUser < 0) return false;
  return fresh.some((message, index) => index > lastUser && message.role !== 'user');
}

export function handleRemotePush(payload: unknown): void {
  if (!payload || typeof payload !== 'object') return;
  const push = payload as { type?: string; serverUrl?: string; sessionId?: string; event?: Record<string, unknown>; phase?: string; message?: string };
  if (!active || push.serverUrl !== active.serverUrl || push.sessionId !== active.sessionId) return;
  if (push.type === 'state') {
    const phase = String(push.phase ?? '');
    if (phase === 'connected') {
      const prev = active.connection;
      active.connection = 'connected';
      active.connectionMessage = '';
      if (prev === 'reconnecting' || prev === 'rejected' || prev === 'closed') {
        // Re-attaching after a drop: refresh server snapshot and history.
        active.turnActive = false;
        renderRemoteMessages(active, 'preserve');
        void subscribeAndLoad();
      }
      paintBanner();
      paintStatus();
      return;
    }
    if (phase === 'reconnecting') {
      active.connection = 'reconnecting';
      active.connectionMessage = '';
    } else if (phase === 'rejected') {
      active.connection = 'rejected';
      active.subscribing = false;
      active.connectionMessage = String(push.message ?? 'connection rejected');
    } else if (phase === 'closed') {
      active.connection = 'closed';
      active.subscribing = false;
    }
    paintBanner();
    paintStatus();
    return;
  }
  if (push.type !== 'event' || !push.event) return;
  handleRemoteEvent(push.event);
}

function handleRemoteEvent(raw: Record<string, unknown>): void {
  if (!active || !active.transcript) return;
  const event = normalizeRemoteEvent(raw);
  if (!event) return;
  switch (event.type) {
    case 'status_change': {
      const status = String(event.status ?? '').toLowerCase();
      if (status === 'running') {
        active.status = 'running';
        active.turnActive = true;
        active.transcript.beginTurn();
      } else if (status === 'idle' || status === 'error') {
        active.status = status === 'error' ? 'error' : 'idle';
      }
      paintStatus();
      updateHeader();
      break;
    }
    case 'turn_complete':
      active.transcript.applyEvent(event);
      active.status = 'idle';
      paintStatus();
      updateHeader();
      void refreshAfterTurn();
      break;
    case 'error':
      active.transcript.applyEvent(event);
      active.status = 'error';
      active.turnActive = false;
      active.sendError = String(event.message ?? 'The server agent reported an error');
      updateHeader();
      paintBanner();
      paintStatus();
      break;
    default:
      if (!active.turnActive) {
        active.turnActive = true;
        active.status = 'running';
        active.transcript.beginTurn();
      }
      active.transcript.applyEvent(event);
      break;
  }
}

// ---------- sidebar ----------

const expandedRemoteAgents = new Set<string>();
const collapsedRemoteAgents = new Set<string>();

function cloudIconSvg(): SVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '1.75');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  svg.setAttribute('aria-hidden', 'true');
  svg.classList.add('ic');
  svg.innerHTML = '<path d="M18 10h-1.26A8 8 0 1 0 9 20h9a5 5 0 0 0 0-10z"/>';
  return svg;
}

function pinIconSvg(): SVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '1.75');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  svg.setAttribute('aria-hidden', 'true');
  svg.classList.add('ic');
  svg.innerHTML = '<line x1="12" y1="17" x2="12" y2="22"/><path d="M5 17h14v-1.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V6h1a2 2 0 0 0 0-4H8a2 2 0 0 0 0 4h1v4.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24Z"/>';
  return svg;
}

export function renderRemoteSidebar(nav: HTMLElement, isSessionsView = true, filterQuery = ''): void {
  const section = el('div', 'remote-sidebar');

  if (!cachedServers) {
    section.append(el('div', 'remote-sidebar-empty', 'Checking sign-in…'));
    void loadServers()
      .then(() => loadSessions())
      .then(() => {
        host?.requestRenderSidebar();
        host?.requestRenderContent();
      });
    nav.append(section);
    return;
  }
  if (!activeServers().length) {
    const signInBtn = el('button', 'remote-sidebar-signin', 'Sign in to view cloud agents…') as HTMLButtonElement;
    signInBtn.type = 'button';
    signInBtn.onclick = () => host?.openSignIn();
    section.append(signInBtn);
    nav.append(section);
    return;
  }
  if (sessionsLoading) {
    section.append(el('div', 'remote-sidebar-empty', 'Loading conversations…'));
    nav.append(section);
    return;
  }
  if (!sessionsLoaded) {
    section.append(el('div', 'remote-sidebar-empty', 'Loading conversations…'));
    void loadSessions().then(() => host?.requestRenderSidebar());
    nav.append(section);
    return;
  }
  if (sessionsError) {
    section.append(el('div', 'remote-sidebar-empty', `Could not load conversations: ${sessionsError}`));
    const retry = el('button', 'remote-banner-action', 'Retry');
    retry.onclick = () => void refreshRemoteSessions();
    section.append(retry);
    nav.append(section);
    return;
  }
  const query = filterQuery.trim().toLowerCase();
  const matching = query
    ? cachedSessions.filter((row) => `${row.title ?? ''} ${row.agentName ?? ''}`.toLowerCase().includes(query))
    : cachedSessions;
  if (!matching.length) {
    section.append(el('div', 'remote-sidebar-empty', query ? 'No matching cloud conversations.' : 'No cloud conversations yet.'));
    if (!query) {
      section.append(el('div', 'remote-sidebar-empty', 'Only agents enabled for direct chat on your server can be started here.'));
    }
  } else {
    const slice = query ? matching : matching.slice(0, visibleSessionCount);
    const byAgent = new Map<string, RemoteSessionRow[]>();
    for (const row of slice) {
      const groupKey = row.agentName || 'Cloud agent';
      let bucket = byAgent.get(groupKey);
      if (!bucket) {
        bucket = [];
        byAgent.set(groupKey, bucket);
      }
      bucket.push(row);
    }

    for (const [agentName, rows] of byAgent) {
      const collapsed = !query && collapsedRemoteAgents.has(agentName);
      const group = el('div', 'project-group');
      const header = el('button', 'project-folder-row') as HTMLButtonElement;
      header.type = 'button';
      header.append(cloudIconSvg(), el('span', 'project-folder-name', agentName));
      header.onclick = () => {
        if (collapsedRemoteAgents.has(agentName)) collapsedRemoteAgents.delete(agentName);
        else collapsedRemoteAgents.add(agentName);
        host?.requestRenderSidebar();
      };
      group.append(header);

      if (!collapsed) {
        const expanded = Boolean(query) || expandedRemoteAgents.has(agentName);
        const shown = expanded ? rows : rows.slice(0, 5);
        for (const row of shown) {
          const selected = isSessionsView && active?.sessionId === row.id;
          const wrap = el('div', `project-session-row remote-sidebar-row${selected ? ' active' : ''}`);
          const button = el('button', 'project-session-btn') as HTMLButtonElement;
          button.type = 'button';
          const label = row.title || row.agentName || 'Conversation';
          button.append(el('span', 'project-session-title', label));
          button.title = `${agentName} · ${formatTime(row.lastMessageAt)}`;
          button.onclick = () => openRemoteConversation(cachedServerUrl, row.id, row.agentName, row.title);
          wrap.append(button);

          if (host?.togglePinRemote) {
            const pinned = host.isPinnedRemote?.(row.id) === true;
            const pinBtn = el('button', `project-row-action${pinned ? ' pinned' : ''}`) as HTMLButtonElement;
            pinBtn.type = 'button';
            pinBtn.title = pinned ? 'Unpin conversation' : 'Pin conversation';
            pinBtn.append(pinIconSvg());
            pinBtn.onclick = (event) => {
              event.stopPropagation();
              host?.togglePinRemote?.({
                serverUrl: cachedServerUrl,
                sessionId: row.id,
                title: label,
                agentName,
              });
            };
            wrap.append(pinBtn);
          }
          group.append(wrap);
        }
        if (!expanded && rows.length > 5) {
          const showMore = el('button', 'project-show-more', 'Show more') as HTMLButtonElement;
          showMore.type = 'button';
          showMore.onclick = () => {
            expandedRemoteAgents.add(agentName);
            host?.requestRenderSidebar();
          };
          group.append(showMore);
        }
      }
      section.append(group);
    }

    const remaining = Math.max(0, Math.max(cachedTotal, cachedSessions.length) - slice.length);
    if (!query && remaining > 0) {
      const more = el('button', 'project-show-more remote-load-more', loadingMoreSessions ? 'Loading…' : `Load more (${remaining} more)`) as HTMLButtonElement;
      more.type = 'button';
      more.disabled = loadingMoreSessions;
      more.onclick = () => void loadMoreRemoteSessions();
      section.append(more);
    }
  }
  nav.append(section);
}

export async function refreshRemoteSessions(): Promise<void> {
  sessionsLoaded = false;
  sessionsError = null;
  await loadSessions(true);
  host?.requestRenderSidebar();
}

export async function startRemoteConversation(): Promise<void> {
  if (pickerEl || pickerOpening) return;
  pickerOpening = true;
  let server: RemoteServer | null = null;
  try {
    const servers = await loadServers(true);
    server = preferredServer();
    if (!servers.length || !server) {
      host?.selectSessionsTab('server');
      host?.requestRenderContent();
      host?.openSignIn(() => void startRemoteConversation());
      return;
    }
    try {
      const capabilities = await window.coreai.remoteCapabilities(server.serverUrl);
      if (capabilities?.direct_conversation !== true) {
        toast('Direct server conversations are not enabled on this server yet');
        return;
      }
    } catch (error) {
      toast(`Could not check server capabilities: ${cleanError(error)}`, 'error');
      return;
    }
    const overlay = el('div', 'remote-picker-overlay');
    const dismissOverlay = () => {
      overlay.remove();
      if (pickerEl === overlay) closePicker();
    };
    pickerEl = overlay;
    const modal = el('div', 'remote-picker');
    const head = el('div', 'remote-picker-head');
    head.append(el('h2', undefined, 'Chat with a cloud agent'));
    const close = el('button', 'remote-picker-close', '×');
    close.onclick = dismissOverlay;
    head.append(close);
    modal.append(head);
    modal.append(el('div', 'remote-picker-server', `${server.name ?? ''} · ${serverHost(server.serverUrl)} · ${server.userId ?? ''}`.trim()));
    const search = el('input', 'remote-picker-search') as HTMLInputElement;
    search.placeholder = 'Search cloud agents… (↑ ↓ Enter)';
    search.oninput = () => {
      pickerAgentFilter = search.value.toLowerCase();
      pickerSelectedIndex = 0;
      paintPickerList(list, server!.serverUrl);
    };
    modal.append(search);
    const list = el('div', 'remote-picker-list');
    modal.append(list);
    modal.append(el('div', 'remote-picker-note',
      'Runs in the cloud on this server. Cloud agents cannot access this computer’s local workspace, browser or credentials.'));
    overlay.append(modal);
    overlay.onclick = (event) => {
      if (event.target === overlay) dismissOverlay();
    };
    const onKey = (event: KeyboardEvent) => {
      if (pickerEl !== overlay) return;
      const visible = filteredPickerAgents();
      if (event.key === 'Escape') {
        event.preventDefault();
        dismissOverlay();
      } else if (event.key === 'ArrowDown' && visible.length) {
        event.preventDefault();
        pickerSelectedIndex = (pickerSelectedIndex + 1) % visible.length;
        paintPickerList(list, server!.serverUrl);
      } else if (event.key === 'ArrowUp' && visible.length) {
        event.preventDefault();
        pickerSelectedIndex = (pickerSelectedIndex - 1 + visible.length) % visible.length;
        paintPickerList(list, server!.serverUrl);
      } else if (event.key === 'Enter' && visible[pickerSelectedIndex]) {
        event.preventDefault();
        void openPickedAgent(server!.serverUrl, visible[pickerSelectedIndex]);
      }
    };
    document.addEventListener('keydown', onKey);
    disposePickerKeydown = () => document.removeEventListener('keydown', onKey);
    document.body.append(overlay);
    search.focus();
    list.append(el('div', 'remote-sidebar-empty', 'Loading agents…'));
    try {
      pickerAgents = (await window.coreai.remoteAgents(server.serverUrl, '', 100)) as RemoteAgent[];
      pickerSelectedIndex = 0;
    } catch (error) {
      pickerAgents = [];
      list.replaceChildren(el('div', 'remote-picker-error', `Could not load agents: ${cleanError(error)}`));
      return;
    }
    paintPickerList(list, server.serverUrl);
  } finally {
    pickerOpening = false;
  }
}

function filteredPickerAgents(): RemoteAgent[] {
  return pickerAgents.filter((agent) =>
    !pickerAgentFilter || `${agent.name} ${agent.description ?? ''}`.toLowerCase().includes(pickerAgentFilter));
}

function paintPickerList(list: HTMLElement, serverUrl: string): void {
  list.replaceChildren();
  const agents = filteredPickerAgents();
  if (!agents.length) {
    list.append(el('div', 'remote-picker-empty-title', 'No cloud agents match or are enabled on this server.'));
    list.append(el('div', 'remote-picker-empty-body', 'Ask a server administrator to add the agent id to SYS_CONVERSATION_AGENTS, then reopen this dialog.'));
    return;
  }
  if (pickerSelectedIndex >= agents.length) pickerSelectedIndex = 0;
  agents.forEach((agent, index) => {
    const row = el('button', `remote-picker-agent${index === pickerSelectedIndex ? ' selected' : ''}`);
    const main = el('div', 'remote-picker-agent-main');
    main.append(el('div', 'remote-picker-agent-name', agent.name));
    if (agent.description) main.append(el('div', 'remote-picker-agent-desc', agent.description));
    row.append(main);
    row.onmouseenter = () => {
      pickerSelectedIndex = index;
      list.querySelectorAll('.remote-picker-agent').forEach((n, i) => n.classList.toggle('selected', i === index));
    };
    row.onclick = () => void openPickedAgent(serverUrl, agent);
    list.append(row);
  });
  (list.querySelector('.remote-picker-agent.selected') as HTMLElement | null)?.scrollIntoView({ block: 'nearest' });
}

function closePicker(): void {
  disposePickerKeydown?.();
  disposePickerKeydown = null;
  pickerEl?.remove();
  pickerEl = null;
  pickerAgents = [];
  pickerAgentFilter = '';
  pickerSelectedIndex = 0;
}

function openRemoteForkDialog(serverUrl: string, sessionId: string, sourceTitle: string): void {
  const overlay = el('div', 'remote-picker-overlay');
  const modal = el('div', 'remote-picker remote-fork-modal');
  const head = el('div', 'remote-picker-head');
  head.append(el('h2', undefined, 'Fork cloud conversation'));
  const close = el('button', 'remote-picker-close', '×');
  const dismiss = () => {
    document.removeEventListener('keydown', onKey);
    overlay.remove();
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      dismiss();
    }
  };
  document.addEventListener('keydown', onKey);
  close.onclick = dismiss;
  head.append(close);
  modal.append(head);
  modal.append(el('div', 'remote-picker-server', `Branch from “${sourceTitle}” without altering the original conversation.`));

  const promptInput = el('textarea', 'remote-fork-input') as HTMLTextAreaElement;
  promptInput.rows = 3;
  promptInput.placeholder = 'Optional: enter a first prompt to run immediately in the forked branch…';
  modal.append(promptInput);

  const actions = el('div', 'remote-fork-actions');
  const cancelBtn = el('button', 'btn', 'Cancel') as HTMLButtonElement;
  cancelBtn.type = 'button';
  cancelBtn.onclick = dismiss;
  const confirmBtn = el('button', 'btn primary', 'Create fork') as HTMLButtonElement;
  confirmBtn.type = 'button';
  confirmBtn.onclick = async () => {
    confirmBtn.disabled = true;
    confirmBtn.textContent = 'Forking…';
    try {
      const prompt = promptInput.value.trim();
      const result = await window.coreai.remoteFork(serverUrl, sessionId, prompt ? { prompt } : {});
      if (!result?.sessionId) throw new Error('server did not return a forked session id');
      dismiss();
      sessionsLoaded = false;
      openRemoteConversation(serverUrl, result.sessionId, active?.agentName ?? null, `Fork of ${sourceTitle}`);
      void refreshRemoteSessions();
      toast('Forked cloud conversation created');
    } catch (error) {
      confirmBtn.disabled = false;
      confirmBtn.textContent = 'Create fork';
      toast(`Fork failed: ${cleanError(error)}`, 'error');
    }
  };
  actions.append(cancelBtn, confirmBtn);
  modal.append(actions);
  overlay.append(modal);
  overlay.onclick = (event) => {
    if (event.target === overlay) dismiss();
  };
  document.body.append(overlay);
  promptInput.focus();
}

async function openPickedAgent(serverUrl: string, agent: RemoteAgent): Promise<void> {
  closePicker();
  try {
    const created = await window.coreai.remoteCreate(serverUrl, agent.id);
    if (!created?.sessionId) throw new Error('server did not return a session id');
    sessionsLoaded = false;
    openRemoteConversation(serverUrl, created.sessionId, created.agentName ?? agent.name, '');
  } catch (error) {
    toast(`Could not start the conversation: ${cleanError(error)}`, 'error');
  }
}
