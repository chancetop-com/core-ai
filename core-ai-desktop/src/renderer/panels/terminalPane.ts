// The Terminal panel. Each tab is one shell; it keeps running, and keeps its screen, while another
// tab, chat or page is in front.
import { FitAddon } from '@xterm/addon-fit';
import { Terminal, type ITheme } from '@xterm/xterm';
import { createEl } from '../chat/transcriptView';
import type { PanelHost } from './panelHost';
import { isAppChord } from './panelTools';

interface Shell {
  id: string;
  workspace: string;
  terminal: Terminal;
  fit: FitAddon;
  element: HTMLElement;
  /** A shell is started by its first layout, when the size it should have is known. */
  state: 'new' | 'running' | 'exited';
}

const ANSI: Record<'light' | 'dark', ITheme> = {
  dark: {
    black: '#3B3F45', red: '#EE8A84', green: '#6CC495', yellow: '#E0AE62', blue: '#8FB3E8', magenta: '#C3A0E8', cyan: '#6CC3CB', white: '#D5D8DB',
    brightBlack: '#858A91', brightRed: '#F5A8A3', brightGreen: '#8FD8B0', brightYellow: '#EDC685', brightBlue: '#B0CAF1', brightMagenta: '#D6BDF1', brightCyan: '#93D6DC', brightWhite: '#FFFFFF',
  },
  light: {
    black: '#24292F', red: '#B3261E', green: '#1F7A45', yellow: '#8A5A00', blue: '#2F62B5', magenta: '#7C3FA8', cyan: '#0F6E78', white: '#6A6F76',
    brightBlack: '#5E646B', brightRed: '#C4413A', brightGreen: '#2B8F55', brightYellow: '#9C6A0C', brightBlue: '#4377C9', brightMagenta: '#9155BD', brightCyan: '#23838D', brightWhite: '#3A3F45',
  },
};

export class TerminalPane {
  readonly root = createEl('div', 'dock-panel terminal-pane');
  private readonly shells = new Map<string, Shell>();
  private active: string | null = null;

  constructor(private readonly host: PanelHost, private readonly isMac: boolean) {
    this.root.hidden = true;
    host.bridge.onTerminalData(({ id, data }) => {
      const shell = this.shells.get(id);
      if (shell) shell.terminal.write(data, () => host.bridge.terminalAck(id, data.length));
    });
    host.bridge.onTerminalExit(({ id, exitCode }) => {
      const shell = this.shells.get(id);
      if (!shell) return;
      shell.state = 'exited';
      shell.terminal.write(`\r\n\x1b[2m[The shell ended${exitCode ? ` with code ${exitCode}` : ''}. Press Enter to start a new one.]\x1b[0m`);
    });
    new ResizeObserver(() => this.layout()).observe(this.root);
    new MutationObserver(() => {
      for (const shell of this.shells.values()) shell.terminal.options.theme = terminalTheme();
    }).observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'data-mode'] });
  }

  show(id: string, workspace: string): void {
    this.root.hidden = false;
    this.active = id;
    if (!this.shells.has(id)) this.create(id, workspace);
    for (const shell of this.shells.values()) shell.element.hidden = shell.id !== id;
    this.layout();
  }

  hide(): void {
    this.root.hidden = true;
    this.active = null;
  }

  focus(): void {
    if (this.active) this.shells.get(this.active)?.terminal.focus();
  }

  close(id: string): void {
    const shell = this.shells.get(id);
    if (!shell) return;
    this.shells.delete(id);
    this.host.bridge.terminalKill(id);
    shell.terminal.dispose();
    shell.element.remove();
  }

  private create(id: string, workspace: string): void {
    const element = createEl('div', 'terminal-host');
    this.root.append(element);
    const terminal = new Terminal({
      fontFamily: getComputedStyle(document.documentElement).getPropertyValue('--mono').trim() || 'monospace',
      fontSize: 12,
      lineHeight: 1.25,
      scrollback: 5_000,
      cursorBlink: true,
      theme: terminalTheme(),
    });
    const fit = new FitAddon();
    terminal.loadAddon(fit);
    const shell: Shell = { id, workspace, terminal, fit, element, state: 'new' };
    this.shells.set(id, shell);
    terminal.open(element);
    terminal.onData((data) => {
      if (shell.state === 'running') this.host.bridge.terminalWrite(id, data);
      else if (shell.state === 'exited' && data === '\r') {
        terminal.reset();
        void this.start(shell);
      }
    });
    terminal.onResize(({ cols, rows }) => this.host.bridge.terminalResize(id, cols, rows));
    terminal.attachCustomKeyEventHandler((event) => this.keepForShell(event, terminal));
  }

  private async start(shell: Shell): Promise<void> {
    shell.state = 'running';
    const { cols, rows } = shell.terminal;
    const result = await this.host.bridge.terminalStart({ id: shell.id, workspace: shell.workspace, cols, rows })
      .catch((error) => ({ ok: false as const, error: error instanceof Error ? error.message : String(error) }));
    if (result.ok || !this.shells.has(shell.id)) return;
    shell.state = 'exited';
    shell.terminal.write(`\x1b[31m${result.error}\x1b[0m\r\n\x1b[2m[Press Enter to try again.]\x1b[0m`);
  }

  private layout(): void {
    const shell = this.active ? this.shells.get(this.active) : undefined;
    if (!shell || !this.root.clientWidth || !this.root.clientHeight) return;
    shell.fit.fit();
    if (shell.state === 'new') void this.start(shell);
  }

  /** Returning false leaves the key to the app and to the browser's own copy and paste. */
  private keepForShell(event: KeyboardEvent, terminal: Terminal): boolean {
    if (this.isMac) return !isAppChord(event, true, true);
    const key = event.key.toLowerCase();
    if (event.ctrlKey && !event.altKey && key === 'v') return false;
    if (event.ctrlKey && !event.altKey && key === 'c' && terminal.hasSelection()) {
      if (event.type === 'keydown') {
        void navigator.clipboard.writeText(terminal.getSelection());
        terminal.clearSelection();
        event.preventDefault();
      }
      return false;
    }
    return !isAppChord(event, false, true);
  }
}

function terminalTheme(): ITheme {
  const style = getComputedStyle(document.documentElement);
  const token = (name: string): string => style.getPropertyValue(name).trim();
  return {
    ...ANSI[document.documentElement.dataset.mode === 'light' ? 'light' : 'dark'],
    background: token('--bg'),
    foreground: token('--text'),
    cursor: token('--accent'),
    cursorAccent: token('--bg'),
    selectionBackground: `${token('--accent')}40`,
  };
}
