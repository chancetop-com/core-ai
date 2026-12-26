/**
 * Non-blocking desktop update UX inspired by Orca (UpdateCard), Claude Desktop, and Codex:
 *  - A sleek 320px floating UpdateCard anchored inside the main pane above the composer (never
 *    steals focus, never blocks typing, never covered by the native Browser WebContentsView).
 *  - A persistent single-row pill in #sidebar-footer updated in place (so 120ms download progress
 *    ticks never rebuild the footer) with one-click Download / Restart / Retry.
 *  - Active-session awareness: warns before restarting when local conversations are running.
 */
import type { UpdateState } from '../main/update/UpdateService';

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
}

export interface UpdateUiController {
  applyState(next: UpdateState): void;
  mountPill(footer: HTMLElement): void;
  setSuppressed(suppressed: boolean): void;
  isCardOpen(): boolean;
  minimizeCard(): void;
  expandCard(): void;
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
  let suppressed = false;
  let runningCount = 0;
  let installing = false;
  let minimizeTimer: number | null = null;
  let composerObserver: ResizeObserver | null = null;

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

  const syncCardBottomOffset = (): void => {
    if (!cardEl) return;
    const main = document.getElementById('main');
    const composer = main?.querySelector<HTMLElement>('.composer');
    if (!main || !composer) {
      cardEl.style.bottom = '';
      return;
    }
    const mainRect = main.getBoundingClientRect();
    const compRect = composer.getBoundingClientRect();
    // Only lift above a bottom-docked composer (active chat); leave centered hero composers alone.
    const bottomDocked = compRect.height > 0 && compRect.bottom >= mainRect.bottom - 48;
    if (bottomDocked) {
      const needed = Math.max(122, Math.round(mainRect.bottom - compRect.top) + 16);
      cardEl.style.bottom = `${needed}px`;
    } else {
      cardEl.style.bottom = '';
    }
  };

  const watchComposerHeight = (): void => {
    composerObserver?.disconnect();
    composerObserver = null;
    if (!cardEl || typeof ResizeObserver === 'undefined') return;
    const composer = document.querySelector<HTMLElement>('#main .composer');
    if (!composer) {
      syncCardBottomOffset();
      return;
    }
    composerObserver = new ResizeObserver(() => syncCardBottomOffset());
    composerObserver.observe(composer);
    syncCardBottomOffset();
  };

  const removeCardImmediately = (): void => {
    if (minimizeTimer !== null) {
      window.clearTimeout(minimizeTimer);
      minimizeTimer = null;
    }
    composerObserver?.disconnect();
    composerObserver = null;
    cardEl?.remove();
    cardEl = null;
  };

  const minimizeCard = (): void => {
    cardMinimized = true;
    if (!cardEl) return;
    const node = cardEl;
    node.classList.add('exiting');
    if (minimizeTimer !== null) window.clearTimeout(minimizeTimer);
    minimizeTimer = window.setTimeout(() => {
      minimizeTimer = null;
      if (cardEl === node) {
        composerObserver?.disconnect();
        composerObserver = null;
        node.remove();
        cardEl = null;
      }
    }, 150);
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

  const paintCard = (): void => {
    const show = Boolean(
      current
      && (current.phase === 'downloaded' || current.phase === 'installing')
      && current.latestVersion
      && !cardMinimized
      && !suppressed,
    );
    if (!show) {
      removeCardImmediately();
      return;
    }
    const version = current!.latestVersion!;
    if (!cardEl || cardEl.dataset.version !== version) {
      removeCardImmediately();
      const card = el('aside', 'update-card');
      card.dataset.version = version;
      card.setAttribute('role', 'complementary');
      card.setAttribute('aria-label', `Update v${version} ready`);

      const head = el('div', 'update-card-head');
      head.append(el('div', 'update-card-title', `Update v${version} ready`));
      const minBtn = el('button', 'update-card-min') as HTMLButtonElement;
      minBtn.type = 'button';
      minBtn.title = 'Minimize to sidebar (Esc)';
      minBtn.setAttribute('aria-label', 'Minimize update card');
      minBtn.innerHTML = '<svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><line x1="5" y1="12" x2="19" y2="12"/></svg>';
      minBtn.onclick = () => minimizeCard();
      head.append(minBtn);

      const desc = el('p', 'update-card-body', current!.installMode === 'install'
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

      if (current!.releaseUrl) {
        const notes = el('button', 'update-card-notes', 'Release notes') as HTMLButtonElement;
        notes.type = 'button';
        const url = current!.releaseUrl;
        notes.onclick = () => callbacks.onOpenRelease(url);
        actions.append(notes);
      }

      card.append(head, desc, warn, actions);
      const host = document.getElementById('main') ?? document.body;
      host.append(card);
      cardEl = card;
      watchComposerHeight();
      void refreshRunningCount();
    } else {
      syncCardBottomOffset();
    }

    const primary = cardEl.querySelector<HTMLButtonElement>('[data-role="primary"]');
    if (primary) {
      primary.disabled = installing || current!.phase === 'installing';
      primary.textContent = installing || current!.phase === 'installing'
        ? 'Restarting…'
        : (current!.installMode === 'install' ? 'Restart to update' : 'Open installer');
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
    minimizeCard,
    expandCard,
    hasPendingUpdate(): boolean {
      return hasPending(current);
    },
  };
}
