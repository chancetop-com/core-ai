// The Antigravity card in Settings, and the line under the message box of a chat that runs in it.
import { ANTIGRAVITY_INSTALL_URL, type AntigravityResult, type AntigravityStatus } from '../../shared/antigravity';
import { createEl } from '../chat/transcriptView';

export interface AntigravityBridge {
  antigravityStatus(): Promise<AntigravityStatus | null>;
  /** Resolves when the models are offered, which can take a sign-in in the browser. */
  antigravityConnect(): Promise<AntigravityResult>;
  antigravitySubmitCode(code: string): Promise<void>;
  antigravityCancel(): Promise<void>;
  antigravityRefresh(): Promise<AntigravityResult>;
  antigravityDisconnect(): Promise<AntigravityResult>;
  onAntigravityChanged(callback: () => void): () => void;
}

export interface AntigravityHost {
  bridge: AntigravityBridge;
  openExternal(url: string): void;
  toast(text: string, kind?: string): void;
}

/** Keeps itself up to date while it is on the page. */
export function antigravityCard(host: AntigravityHost): HTMLElement {
  const root = createEl('div', 'provider-card plan-card antigravity');
  let shown = '';
  const draw = async (): Promise<void> => {
    const status = await host.bridge.antigravityStatus().catch(() => null);
    root.hidden = status === null;
    const next = JSON.stringify(status);
    // Redrawing would throw away a half-typed code.
    if (!status || next === shown) return;
    shown = next;
    root.replaceChildren(...content(host, status));
  };
  const stop = host.bridge.onAntigravityChanged(() => {
    if (root.isConnected) void draw();
    else stop();
  });
  root.hidden = true;
  void draw();
  return root;
}

function content(host: AntigravityHost, status: AntigravityStatus): HTMLElement[] {
  if (status.step === 'code') return codeForm(host);
  const busy = status.step === 'working';
  const nodes: HTMLElement[] = [];
  const buttons: HTMLElement[] = [];
  const connect = (label: string): HTMLButtonElement => button(busy ? 'Working…' : label, () => finish(host, host.bridge.antigravityConnect(), 'Antigravity is ready. Pick one of its models in a new chat, or start every new chat with it below.'), busy);
  if (!status.installed) {
    nodes.push(header('Use Antigravity', 'Install the Antigravity CLI (agy) to run chats on your Google plan.'));
    buttons.push(button('How to install', () => host.openExternal(ANTIGRAVITY_INSTALL_URL)), button('Check again', () => finish(host, host.bridge.antigravityConnect())));
  } else if (!status.connected) {
    nodes.push(header('Use Antigravity', 'Run chats in the Antigravity CLI on this computer. They count towards your Google plan.'));
    buttons.push(connect('Connect'));
  } else if (status.signedIn === false) {
    nodes.push(header('Antigravity is signed out', 'Sign in again to go on with its chats.'));
    buttons.push(connect('Sign in'), disconnectButton(host, busy));
  } else {
    const count = `${status.models.length} model${status.models.length === 1 ? '' : 's'}`;
    nodes.push(header('Antigravity', [status.account, count].filter(Boolean).join(' · ')));
    buttons.push(button(busy ? 'Working…' : 'Refresh models', () => finish(host, host.bridge.antigravityRefresh()), busy), disconnectButton(host, busy));
  }
  if (status.error && !busy) nodes.push(createEl('div', 'plan-card-error', status.error));
  nodes.push(actions(...buttons));
  if (status.connected) nodes.push(createEl('div', 'hint', 'Disconnect only removes it from this app. To sign out of Antigravity itself, run agy logout in a terminal.'));
  return nodes;
}

function codeForm(host: AntigravityHost): HTMLElement[] {
  const form = createEl('form', 'plan-card-code') as HTMLFormElement;
  const input = createEl('input', 'settings-input') as HTMLInputElement;
  input.type = 'text';
  input.autocomplete = 'off';
  input.spellcheck = false;
  input.placeholder = 'Code from the browser';
  input.setAttribute('aria-label', 'Code from the browser');
  const submit = createEl('button', 'btn small primary', 'Continue') as HTMLButtonElement;
  submit.type = 'submit';
  form.append(input, submit, button('Cancel', () => void host.bridge.antigravityCancel()));
  form.onsubmit = (event) => {
    event.preventDefault();
    if (input.value.trim()) void host.bridge.antigravitySubmitCode(input.value);
  };
  return [header('Finish signing in to Antigravity', 'Sign in to Google in the browser window that just opened, then paste the code it shows. It goes straight to the Antigravity CLI.'), form];
}

function disconnectButton(host: AntigravityHost, busy: boolean): HTMLButtonElement {
  return button('Disconnect', () => finish(host, host.bridge.antigravityDisconnect(), 'Antigravity is disconnected'), busy);
}

async function finish(host: AntigravityHost, action: Promise<AntigravityResult>, done?: string): Promise<void> {
  const result = await action;
  // The card shows the reason of a failure.
  if (result.ok && done) host.toast(done);
}

export function antigravityLine(): HTMLElement {
  const line = createEl('div', 'composer-plan-line');
  line.append(createEl('span', undefined, 'Runs in Antigravity, with its own tools and memory'));
  return line;
}

function header(title: string, detail: string): HTMLElement {
  const node = createEl('div', 'provider-identity');
  node.append(createEl('div', 'provider-name', title), createEl('div', 'provider-meta', detail));
  return node;
}

function actions(...buttons: HTMLElement[]): HTMLElement {
  const row = createEl('div', 'provider-actions');
  row.append(...buttons);
  return row;
}

function button(label: string, run: () => void | Promise<void>, disabled = false): HTMLButtonElement {
  const node = createEl('button', 'btn small', label) as HTMLButtonElement;
  node.type = 'button';
  node.disabled = disabled;
  node.onclick = () => void run();
  return node;
}
