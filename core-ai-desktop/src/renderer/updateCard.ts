/**
 * Non-blocking desktop update UX inspired by Orca (UpdateCard), Claude Desktop, and Codex:
 *  - A sleek 320px floating UpdateCard anchored inside the main pane above the composer (never
 *    steals focus, never blocks typing, never covered by the native Browser WebContentsView).
 *  - A persistent single-row pill in #sidebar-footer updated in place (so 120ms download progress
 *    ticks never rebuild the footer) with one-click Download / Restart / Retry.
 *  - Active-session awareness: warns before restarting when local conversations are running.
 *  - The same card tells what changed after an update, until it is dismissed. A pending update goes first.
 */
import type { UpdateState } from '../main/update/UpdateService';
import type { ReleaseNotes } from '../shared/releaseNotes';
import { renderReleaseNotes, type MarkdownRenderer } from './releaseNotesView';

/** Distances in pixels; CARD_BOTTOM is also the resting place in styles.css. */
const CARD_BOTTOM = 122;
const CARD_EDGE = 20;
const CARD_GAP = 16;
const CARD_HEADER_ROOM = 60;
const NOTES_MIN_HEIGHT = 56;
const NOTES_MAX_HEIGHT = 260;

export interface UpdateUiCallbacks {
  onDownload(): Promise<UpdateState | null>;
  onInstall(): Promise<UpdateState | null>;
  onRetryCheck(): Promise<UpdateState | null>;
  onOpenRelease(url: string): void;
  getRunningSessions(): Promise<number>;
  /** Whether running sessions carry on by themselves after the restart. */
  sessionsContinue(): boolean;
  onToast(text: string, kind?: string): void;
  onRevealSurface?: () => void;
  renderMarkdown: MarkdownRenderer;
  /** The user has dismissed the notes of the running version. */
  onNotesSeen(): void;
  onOpenHistory(): void;
}

export interface UpdateUiController {
  applyState(next: UpdateState): void;
  mountPill(footer: HTMLElement): void;
  setSuppressed(suppressed: boolean): void;
  isCardOpen(): boolean;
  /** Minimizes a pending update to the sidebar, or dismisses the notes of the last one. */
  closeCard(): void;
  expandCard(): void;
  /** Shows what changed since the last version the user knows about; newest release first. */
  announce(releases: ReleaseNotes[]): void;
  hasPendingUpdate(): boolean;
}

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function progressPercent(state: UpdateState): number {
  if (!state.total || state.total <= 0) return 0;
  return Math.max(0, Math.min(100, Math.round((state.transferred / state.total) * 100)));
}

export function createUpdateUi(callbacks: UpdateUiCallbacks): UpdateUiController {
  let current: UpdateState | null = null;
  let cardEl: HTMLElement | null = null;
  let cardVersionSeen: string | null = null;
  let cardMinimized = false;
  let announced: ReleaseNotes[] = [];
  let suppressed = false;
  let runningCount = 0;
  let installing = false;
  let minimizeTimer: number | null = null;
  let layoutObserver: ResizeObserver | null = null;
  let contentObserver: MutationObserver | null = null;

  // Persistent sidebar footer pill (single node updated in place on progress ticks).
  const pillEl = el('div', 'sidebar-update-pill');
  pillEl.hidden = true;
  const pillMainBtn = el('button', 'sidebar-update-main') as HTMLButtonElement;
  pillMainBtn.type = 'button';
  const pillDot = el('span', 'sidebar-update-dot');
  const pillTextWrap = el('span', 'sidebar-update-text');
  const pillTitle = el('span', 'sidebar-update-title');
  const pillBar = el('span', 'sidebar-update-bar');
  const pillBarFill = el('span', 'sidebar-update-bar-fill');
  pillBar.append(pillBarFill);
  pillTextWrap.append(pillTitle, pillBar);
  pillMainBtn.append(pillDot, pillTextWrap);

  const pillActionBtn = el('button', 'sidebar-update-action') as HTMLButtonElement;
  pillActionBtn.type = 'button';
  pillEl.append(pillMainBtn, pillActionBtn);

  const hasPending = (state: UpdateState | null): boolean => Boolean(
    state && (
      (state.latestVersion && (state.phase === 'available' || state.phase === 'downloading' || state.phase === 'downloaded' || state.phase === 'installing' || state.phase === 'ready'))
      || state.phase === 'error'
    ),
  );

  const syncCollapsedDot = (): void => {
    const expandBtn = document.querySelector<HTMLElement>('[data-role="expand-sidebar"]');
    if (!expandBtn) return;
    const ready = Boolean(current && current.latestVersion
      && (current.phase === 'available' || current.phase === 'downloading' || current.phase === 'downloaded' || current.phase === 'installing'));
    expandBtn.classList.toggle('has-update-dot', ready);
  };

  const refreshRunningCount = async (): Promise<number> => {
    try {
      runningCount = Math.max(0, await callbacks.getRunningSessions());
    } catch {
      runningCount = 0;
    }
    paintCardWarning();
    return runningCount;
  };

  const paintCardWarning = (): void => {
    if (!cardEl) return;
    const warn = cardEl.querySelector<HTMLElement>('[data-role="running-warn"]');
    if (!warn) return;
    if (runningCount > 0) {
      warn.hidden = false;
      const one = runningCount === 1;
      const running = one ? '1 local conversation is running.' : `${runningCount} local conversations are running.`;
      warn.textContent = callbacks.sessionsContinue()
        ? `${running} ${one ? 'It continues' : 'They continue'} after the restart.`
        : `${running} Restarting will stop ${one ? 'it' : 'them'}.`;
    } else {
      warn.hidden = true;
      warn.textContent = '';
    }
    placeCard();
  };

  const triggerInstall = async (): Promise<void> => {
    if (installing) return;
    installing = true;
    paintCard();
    paintPill();
    try {
      const next = await callbacks.onInstall();
      if (next) applyState(next);
      if (next && next.phase !== 'installing' && next.error) {
        callbacks.onToast(next.error, 'error');
      }
    } catch (error) {
      callbacks.onToast(`Update install failed: ${error instanceof Error ? error.message : String(error)}`, 'error');
    } finally {
      installing = false;
      paintCard();
      paintPill();
    }
  };

  const triggerDownload = async (): Promise<void> => {
    try {
      const next = await callbacks.onDownload();
      if (next) applyState(next);
    } catch (error) {
      callbacks.onToast(`Update download failed: ${error instanceof Error ? error.message : String(error)}`, 'error');
    }
  };

  /**
   * Keeps the card off the composer: below it while it is centered on an empty chat, above it once it
   * is docked at the bottom. The notes scroll in whatever room is left.
   */
  const placeCard = (): void => {
    const main = document.getElementById('main');
    if (!cardEl || !main) return;
    const mainRect = main.getBoundingClientRect();
    const composer = main.querySelector<HTMLElement>('.composer')?.getBoundingClientRect();
    let bottom = CARD_BOTTOM;
    let ceiling = mainRect.top + CARD_HEADER_ROOM;
    if (composer?.height && composer.bottom >= mainRect.bottom - 48) {
      bottom = Math.max(CARD_BOTTOM, Math.round(mainRect.bottom - composer.top) + CARD_GAP);
    } else if (composer?.height) {
      // The row of starters is taller than its buttons, which are what must stay visible.
      const starters = [...main.querySelectorAll('.empty-starters > *')].map((node) => node.getBoundingClientRect().bottom);
      bottom = CARD_EDGE;
      ceiling = Math.max(composer.bottom, ...starters) + CARD_GAP;
    }
    cardEl.style.bottom = `${bottom}px`;
    const notes = cardEl.querySelector<HTMLElement>('.release-notes');
    if (!notes) return;
    const room = mainRect.bottom - bottom - ceiling - (cardEl.offsetHeight - notes.offsetHeight);
    notes.style.maxHeight = `${Math.round(Math.max(NOTES_MIN_HEIGHT, Math.min(NOTES_MAX_HEIGHT, room)))}px`;
  };

  const stopWatchingLayout = (): void => {
    layoutObserver?.disconnect();
    layoutObserver = null;
    contentObserver?.disconnect();
    contentObserver = null;
  };

  /** The composer moves when the first message is sent, and navigation replaces it. */
  const watchLayout = (): void => {
    stopWatchingLayout();
    const main = document.getElementById('main');
    if (!cardEl || !main) return;
    layoutObserver = new ResizeObserver(() => placeCard());
    for (const node of [main, ...main.querySelectorAll('.session-stack, .composer')]) layoutObserver.observe(node);
    const content = document.getElementById('content');
    contentObserver = new MutationObserver(() => watchLayout());
    if (content) contentObserver.observe(content, { childList: true });
    placeCard();
  };

  const removeCardImmediately = (): void => {
    if (minimizeTimer !== null) {
      window.clearTimeout(minimizeTimer);
      minimizeTimer = null;
    }
    stopWatchingLayout();
    cardEl?.remove();
    cardEl = null;
  };

  const slideCardOut = (): void => {
    if (!cardEl) return;
    const node = cardEl;
    node.classList.add('exiting');
    if (minimizeTimer !== null) window.clearTimeout(minimizeTimer);
    minimizeTimer = window.setTimeout(() => {
      minimizeTimer = null;
      if (cardEl !== node) return;
      removeCardImmediately();
      paintCard();
    }, 150);
  };

  const minimizeCard = (): void => {
    cardMinimized = true;
    slideCardOut();
  };

  const dismissNotes = (): void => {
    announced = [];
    callbacks.onNotesSeen();
    slideCardOut();
  };

  const closeCard = (): void => {
    if (cardEl?.dataset.kind === 'whats-new') dismissNotes();
    else minimizeCard();
  };

  const expandCard = (): void => {
    if (minimizeTimer !== null) {
      window.clearTimeout(minimizeTimer);
      minimizeTimer = null;
    }
    cardMinimized = false;
    cardEl?.classList.remove('exiting');
    if (suppressed) callbacks.onRevealSurface?.();
    paintCard();
    void refreshRunningCount();
  };

  const mountCard = (kind: 'update' | 'whats-new', version: string, title: string, closeLabel: string): HTMLElement => {
    removeCardImmediately();
    const card = el('aside', 'update-card');
    card.dataset.kind = kind;
    card.dataset.version = version;
    card.setAttribute('role', 'complementary');
    card.setAttribute('aria-label', title);

    const head = el('div', 'update-card-head');
    head.append(el('div', 'update-card-title', title));
    const closeBtn = el('button', 'update-card-min') as HTMLButtonElement;
    closeBtn.type = 'button';
    closeBtn.title = `${closeLabel} (Esc)`;
    closeBtn.setAttribute('aria-label', closeLabel);
    const icon = kind === 'update'
      ? '<line x1="5" y1="12" x2="19" y2="12"/>'
      : '<line x1="6" y1="6" x2="18" y2="18"/><line x1="18" y1="6" x2="6" y2="18"/>';
    closeBtn.innerHTML = `<svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">${icon}</svg>`;
    closeBtn.onclick = () => closeCard();
    head.append(closeBtn);
    card.append(head);

    const host = document.getElementById('main') ?? document.body;
    host.append(card);
    cardEl = card;
    return card;
  };

  const linkButton = (label: string, onClick: () => void): HTMLButtonElement => {
    const button = el('button', 'update-card-notes', label) as HTMLButtonElement;
    button.type = 'button';
    button.onclick = onClick;
    return button;
  };

  const paintCard = (): void => {
    const updateReady = Boolean(
      current
      && (current.phase === 'downloaded' || current.phase === 'installing')
      && current.latestVersion
      && !cardMinimized,
    );
    if (suppressed) removeCardImmediately();
    else if (updateReady) paintUpdateCard(current!);
    else if (announced.length) paintNotesCard(announced);
    else removeCardImmediately();
  };

  const paintNotesCard = (releases: ReleaseNotes[]): void => {
    const version = releases[0].version;
    if (cardEl?.dataset.kind === 'whats-new' && cardEl.dataset.version === version) {
      placeCard();
      return;
    }
    const card = mountCard('whats-new', version, `What’s new in v${version}`, 'Dismiss');
    const actions = el('div', 'update-card-actions');
    const done = el('button', 'btn small primary update-card-cta', 'Got it') as HTMLButtonElement;
    done.type = 'button';
    done.onclick = () => dismissNotes();
    actions.append(done, linkButton('All changes', () => {
      dismissNotes();
      callbacks.onOpenHistory();
    }));
    card.append(renderReleaseNotes(releases, callbacks.renderMarkdown), actions);
    watchLayout();
  };

  const paintUpdateCard = (state: UpdateState): void => {
    const version = state.latestVersion!;
    if (cardEl?.dataset.kind !== 'update' || cardEl.dataset.version !== version) {
      const card = mountCard('update', version, `Update v${version} ready`, 'Minimize to sidebar');
      const desc = el('p', 'update-card-body', state.installMode === 'install'
        ? 'Downloaded and verified. Restart whenever you’re ready.'
        : 'Downloaded and verified. Open the installer to finish updating.');

      const warn = el('p', 'update-card-warn');
      warn.dataset.role = 'running-warn';
      warn.hidden = true;

      const actions = el('div', 'update-card-actions');
      const primary = el('button', 'btn small primary update-card-cta') as HTMLButtonElement;
      primary.type = 'button';
      primary.dataset.role = 'primary';
      primary.onclick = async () => {
        if (installing || current?.phase === 'installing') return;
        const warnVisibleBefore = !warn.hidden;
        const active = await refreshRunningCount();
        if (active > 0 && !warnVisibleBefore) return;
        void triggerInstall();
      };
      actions.append(primary);

      const url = state.releaseUrl;
      if (url) actions.append(linkButton('Release notes', () => callbacks.onOpenRelease(url)));

      card.append(desc);
      if (state.releaseNotes.length) card.append(renderReleaseNotes(state.releaseNotes, callbacks.renderMarkdown));
      card.append(warn, actions);
      watchLayout();
      void refreshRunningCount();
    } else {
      placeCard();
    }

    const primary = cardEl?.querySelector<HTMLButtonElement>('[data-role="primary"]');
    if (primary) {
      primary.disabled = installing || state.phase === 'installing';
      primary.textContent = installing || state.phase === 'installing'
        ? 'Restarting…'
        : (state.installMode === 'install' ? 'Restart to update' : 'Open installer');
    }
    paintCardWarning();
  };

  const paintPill = (): void => {
    const show = hasPending(current);
    pillEl.hidden = !show;
    syncCollapsedDot();
    if (!show || !current) return;

    const version = current.latestVersion ?? '';
    pillEl.dataset.phase = current.phase;
    pillBar.hidden = current.phase !== 'downloading';
    pillActionBtn.hidden = false;
    pillActionBtn.disabled = false;

    if (current.phase === 'available') {
      pillTitle.textContent = `Update v${version}`;
      const manual = current.installMode === 'manual';
      pillActionBtn.textContent = manual ? 'Release' : 'Download';
      pillMainBtn.title = `Update v${version} available`;
      const action = () => {
        if (manual && current?.releaseUrl) callbacks.onOpenRelease(current.releaseUrl);
        else void triggerDownload();
      };
      pillMainBtn.onclick = action;
      pillActionBtn.onclick = (event) => { event.stopPropagation(); action(); };
    } else if (current.phase === 'downloading') {
      const pct = progressPercent(current);
      pillTitle.textContent = pct > 0 ? `Downloading v${version} · ${pct}%` : `Downloading v${version}…`;
      pillBarFill.style.width = `${pct}%`;
      pillActionBtn.hidden = true;
      pillMainBtn.title = `Downloading update v${version}`;
      pillMainBtn.onclick = null;
    } else if (current.phase === 'downloaded' || current.phase === 'installing') {
      const busy = installing || current.phase === 'installing';
      pillTitle.textContent = busy ? `Restarting for v${version}…` : `Update v${version} ready`;
      pillActionBtn.textContent = busy ? '…' : (current.installMode === 'install' ? 'Restart' : 'Open');
      pillActionBtn.disabled = busy;
      pillMainBtn.title = busy ? `Installing update v${version}…` : `Update v${version} ready — click for details`;
      pillMainBtn.onclick = busy ? null : () => expandCard();
      pillActionBtn.onclick = async (event) => {
        event.stopPropagation();
        if (installing || current?.phase === 'installing') return;
        pillActionBtn.disabled = true;
        const active = await refreshRunningCount();
        if (active > 0) {
          pillActionBtn.disabled = false;
          expandCard();
          return;
        }
        void triggerInstall();
      };
    } else if (current.phase === 'ready') {
      pillTitle.textContent = `v${version} · Drag to Applications`;
      pillActionBtn.hidden = true;
      pillMainBtn.title = 'Drag core-ai-desktop into Applications to finish updating';
      pillMainBtn.onclick = null;
    } else if (current.phase === 'error') {
      pillTitle.textContent = 'Update failed';
      pillActionBtn.textContent = 'Retry';
      pillMainBtn.title = current.error || 'Update check failed — click to retry';
      const retry = () => { void callbacks.onRetryCheck().then((next) => { if (next) applyState(next); }); };
      pillMainBtn.onclick = retry;
      pillActionBtn.onclick = (event) => { event.stopPropagation(); retry(); };
    }
  };

  const applyState = (next: UpdateState): void => {
    current = next;
    if (next.phase === 'downloaded' && next.latestVersion) {
      if (cardVersionSeen !== next.latestVersion) {
        cardVersionSeen = next.latestVersion;
        cardMinimized = false;
      }
    } else if (next.phase !== 'checking' && next.phase !== 'installing') {
      cardVersionSeen = null;
      cardMinimized = false;
    }
    paintPill();
    paintCard();
  };

  return {
    applyState,
    mountPill(footer: HTMLElement): void {
      if (pillEl.parentElement !== footer) footer.prepend(pillEl);
      paintPill();
    },
    setSuppressed(next: boolean): void {
      if (suppressed === next) return;
      suppressed = next;
      paintCard();
    },
    isCardOpen(): boolean {
      return Boolean(cardEl && !cardEl.classList.contains('exiting'));
    },
    closeCard,
    expandCard,
    announce(releases: ReleaseNotes[]): void {
      announced = releases;
      paintCard();
    },
    hasPendingUpdate(): boolean {
      return hasPending(current);
    },
  };
}
