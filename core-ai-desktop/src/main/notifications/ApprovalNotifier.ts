import type { WaitingApproval } from '../sessions/WaitingApprovals';

export interface ApprovalAlert {
  title: string;
  body: string;
  approvalId: number;
  workspace: string;
  sessionId: string;
}

export interface ApprovalNotifierOptions {
  isWindowFocused: () => boolean;
  notify: (alert: ApprovalAlert) => void;
  flashFrame: (flag: boolean) => void;
  bounceDock?: () => void;
  blurDelayMs?: number;
}

const DEFAULT_BLUR_DELAY_MS = 3_000;

/**
 * Alerts the user at the OS level (notification + taskbar flash / Dock bounce) when a tool
 * approval is waiting and the app window is not focused. Avoids putting raw user message text in
 * the notification body so lock screens and screen shares never leak conversation content.
 */
export class ApprovalNotifier {
  private waiting: WaitingApproval[] = [];
  private readonly notified = new Set<number>();
  private blurTimer: ReturnType<typeof setTimeout> | null = null;
  private flashing = false;

  constructor(private readonly options: ApprovalNotifierOptions) {}

  update(waiting: readonly WaitingApproval[]): void {
    this.waiting = [...waiting];
    const activeIds = new Set(this.waiting.map((item) => item.id));
    for (const id of [...this.notified]) {
      if (!activeIds.has(id)) this.notified.delete(id);
    }
    if (this.waiting.length === 0) {
      this.clearBlurTimer();
      this.setFlashing(false);
      return;
    }
    if (!this.options.isWindowFocused()) {
      this.clearBlurTimer();
      this.alertUnnotified();
    }
  }

  onWindowFocus(): void {
    this.clearBlurTimer();
    this.setFlashing(false);
  }

  onWindowBlur(): void {
    this.clearBlurTimer();
    if (this.waiting.length === 0) return;
    const delay = this.options.blurDelayMs ?? DEFAULT_BLUR_DELAY_MS;
    this.blurTimer = setTimeout(() => {
      this.blurTimer = null;
      if (this.waiting.length === 0 || this.options.isWindowFocused()) return;
      this.alertUnnotified();
    }, delay);
  }

  dispose(): void {
    this.clearBlurTimer();
    this.setFlashing(false);
    this.waiting = [];
    this.notified.clear();
  }

  private alertUnnotified(): void {
    const fresh = this.waiting.filter((item) => !this.notified.has(item.id));
    if (fresh.length === 0) return;
    for (const item of fresh) this.notified.add(item.id);
    const primary = fresh[0];
    const more = this.waiting.length - 1;
    const asker = primary.taskId ? 'Subagent · ' : '';
    const toolLabel = safeToolLabel(primary.toolName);
    const suffix = more > 0 ? ` (+${more} more)` : '';
    this.options.notify({
      title: 'Approval needed',
      body: `${asker}${toolLabel} needs your approval${suffix}`,
      approvalId: primary.id,
      workspace: primary.workspace,
      sessionId: primary.sessionId,
    });
    this.setFlashing(true);
    this.options.bounceDock?.();
  }

  private setFlashing(next: boolean): void {
    if (this.flashing === next) return;
    this.flashing = next;
    this.options.flashFrame(next);
  }

  private clearBlurTimer(): void {
    if (this.blurTimer == null) return;
    clearTimeout(this.blurTimer);
    this.blurTimer = null;
  }
}

const SAFE_TOOL_NAME = /^[a-zA-Z0-9_.:/-]{1,64}$/;

/** Keeps OS notifications free of model-generated or free-text titles that could leak conversation details. */
function safeToolLabel(toolName: string): string {
  const trimmed = toolName.trim();
  return SAFE_TOOL_NAME.test(trimmed) ? trimmed : 'A tool';
}
