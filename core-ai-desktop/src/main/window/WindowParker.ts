/** The part of BrowserWindow that parking needs. */
export interface ParkableWindow {
  hide(): void;
  isDestroyed(): boolean;
  isFullScreen(): boolean;
  setFullScreen(flag: boolean): void;
  once(event: 'leave-full-screen', listener: () => void): unknown;
  removeListener(event: 'leave-full-screen', listener: () => void): unknown;
}

/**
 * Hides the window for the tray. A fullscreen window on macOS owns its Space, and hiding it leaves
 * the user on that Space with nothing in it — a black screen — so it leaves fullscreen first.
 */
export class WindowParker {
  private cancelPending: (() => void) | null = null;

  constructor(private readonly platform: NodeJS.Platform = process.platform) {}

  park(win: ParkableWindow): void {
    if (this.cancelPending) return;
    if (this.platform !== 'darwin' || !win.isFullScreen()) {
      win.hide();
      return;
    }
    const onLeft = (): void => {
      this.cancelPending = null;
      if (!win.isDestroyed()) win.hide();
    };
    this.cancelPending = () => win.removeListener('leave-full-screen', onLeft);
    win.once('leave-full-screen', onLeft);
    win.setFullScreen(false);
  }

  /** The window was asked for again while it was still leaving fullscreen; keep it on screen. */
  cancel(): void {
    this.cancelPending?.();
    this.cancelPending = null;
  }
}
