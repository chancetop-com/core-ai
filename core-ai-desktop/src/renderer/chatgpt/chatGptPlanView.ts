// "Use your ChatGPT plan" in Settings, and what the chat shows while a plan pays for it. Wording and
// buttons follow https://developers.openai.com/siwc/ui-ux-guidelines
import { CHATGPT_USAGE_URL, type ChatGptAccountView, type ChatGptPlanResult, type ChatGptPlanStatus } from '../../shared/chatGptPlan';
import { createEl } from '../chat/transcriptView';

export interface ChatGptPlanBridge {
  chatGptStatus(): Promise<ChatGptPlanStatus | null>;
  /** Null registers another account. Resolves when the user has finished in the browser. */
  chatGptSignIn(clientId: string | null): Promise<ChatGptPlanResult>;
  chatGptCancelSignIn(): Promise<void>;
  chatGptUse(clientId: string): Promise<ChatGptPlanResult>;
  chatGptSignOut(clientId: string): Promise<ChatGptPlanResult>;
  chatGptRefreshModels(): Promise<ChatGptPlanStatus | null>;
  onChatGptChanged(callback: () => void): () => void;
}

export interface ChatGptPlanHost {
  bridge: ChatGptPlanBridge;
  openExternal(url: string): void;
  toast(text: string, kind?: string): void;
}

/** Keeps itself up to date while it is on the page. */
export function chatGptPlanCard(host: ChatGptPlanHost): HTMLElement {
  const root = createEl('div', 'provider-card chatgpt-plan');
  const draw = async (): Promise<void> => {
    const status = await host.bridge.chatGptStatus().catch(() => null);
    root.hidden = status === null;
    if (status) root.replaceChildren(...content(host, status));
  };
  const stop = host.bridge.onChatGptChanged(() => {
    if (root.isConnected) void draw();
    else stop();
  });
  root.hidden = true;
  void draw();
  return root;
}

function content(host: ChatGptPlanHost, status: ChatGptPlanStatus): HTMLElement[] {
  if (status.state === 'signing_in') {
    return [header('Finish signing in', 'Continue in the browser window that just opened.'), actions(button('Cancel', () => void host.bridge.chatGptCancelSignIn()))];
  }
  const active = status.accounts.find((account) => account.active && account.signedIn);
  if (status.state === 'signed_out' || !active) {
    // An account that is still signed in is not offered here but listed below, where it can be used again.
    const signedOut = status.accounts.filter((account) => !account.signedIn);
    const again = signedOut.find((account) => account.active) ?? signedOut[signedOut.length - 1] ?? null;
    const ended = status.connectionId !== null;
    const buttons = [continueButton(host, again?.clientId ?? null)];
    if (ended) buttons.push(button('Remove', () => finish(host, host.bridge.chatGptSignOut(again?.clientId ?? ''))));
    const nodes = [
      ended
        ? header('Your ChatGPT sign-in has ended', 'Sign in again to keep using its models in this app.')
        : header('Use your ChatGPT plan', 'Complete AI requests in this app with usage included in your ChatGPT plan or credits balance.'),
      actions(...buttons),
    ];
    if (status.accounts.length) nodes.push(accountList(host, status.accounts, again?.clientId ?? null));
    return nodes;
  }
  const count = `${status.models.length} model${status.models.length === 1 ? '' : 's'}`;
  const nodes = [header('ChatGPT plan', [active.email ?? 'Signed in', count].join(' · '))];
  if (status.modelsError) nodes.push(createEl('div', 'chatgpt-plan-error', status.modelsError));
  nodes.push(
    actions(
      button('Manage usage', () => host.openExternal(CHATGPT_USAGE_URL)),
      button('Refresh models', async (self) => {
        self.disabled = true;
        const next = await host.bridge.chatGptRefreshModels();
        if (next && !next.modelsError) host.toast(`ChatGPT plan: ${next.models.length} models`);
      }),
      button('Sign out', () => signOut(host, active)),
    ),
    accountList(host, status.accounts, active.clientId),
  );
  return nodes;
}

function accountList(host: ChatGptPlanHost, accounts: ChatGptAccountView[], shown: string | null): HTMLElement {
  const list = createEl('div', 'chatgpt-plan-accounts');
  for (const account of accounts) {
    if (account.clientId === shown) continue;
    const row = createEl('div', 'chatgpt-plan-account');
    row.append(createEl('span', undefined, account.email ?? 'ChatGPT account'));
    if (account.signedIn) row.append(button('Use', () => finish(host, host.bridge.chatGptUse(account.clientId))), button('Sign out', () => signOut(host, account)));
    else row.append(button('Sign in', () => signIn(host, account.clientId)));
    list.append(row);
  }
  const add = button('Add account', () => signIn(host, null));
  list.append(add);
  return list;
}

async function signIn(host: ChatGptPlanHost, clientId: string | null): Promise<void> {
  const result = await host.bridge.chatGptSignIn(clientId);
  if (!result.ok) host.toast(result.error, 'error');
  else if (result.firstUse) openWelcome(host);
  else host.toast('Signed in to ChatGPT');
}

async function signOut(host: ChatGptPlanHost, account: ChatGptAccountView): Promise<void> {
  await finish(host, host.bridge.chatGptSignOut(account.clientId));
}

async function finish(host: ChatGptPlanHost, action: Promise<ChatGptPlanResult>): Promise<void> {
  const result = await action;
  if (!result.ok) host.toast(result.error, 'error');
  else if (result.notice) host.toast(result.notice, 'error');
}

/** Shown once, after the first sign-in. */
function openWelcome(host: ChatGptPlanHost): void {
  const overlay = createEl('div', 'overlay');
  const dialog = createEl('div', 'login-dialog chatgpt-welcome');
  dialog.setAttribute('role', 'dialog');
  dialog.setAttribute('aria-modal', 'true');
  const close = (): void => overlay.remove();
  const done = createEl('button', 'btn primary', 'Got it') as HTMLButtonElement;
  done.type = 'button';
  done.onclick = close;
  const manage = button('Manage usage', () => host.openExternal(CHATGPT_USAGE_URL));
  manage.classList.remove('small');
  const row = createEl('div', 'login-actions');
  row.append(manage, done);
  dialog.append(
    logo(),
    createEl('div', 'login-title', "You're using your ChatGPT plan"),
    createEl('div', 'login-hint', 'Chats that use one of its models count towards your ChatGPT plan. Pick them in the model menu below the message box. You can set a limit for core-ai in your ChatGPT settings.'),
    row,
  );
  overlay.append(dialog);
  overlay.onkeydown = (event) => {
    if (event.key === 'Escape') close();
  };
  document.body.append(overlay);
  done.focus();
}

/** Under the message box while the selected model runs on the plan. */
export function planUsageLine(host: Pick<ChatGptPlanHost, 'openExternal'>): HTMLElement {
  const line = createEl('div', 'composer-plan-line');
  const manage = createEl('button', 'linkish', 'Manage usage') as HTMLButtonElement;
  manage.type = 'button';
  manage.onclick = () => host.openExternal(CHATGPT_USAGE_URL);
  line.append(createEl('span', undefined, 'Using ChatGPT plan'), manage);
  return line;
}

function continueButton(host: ChatGptPlanHost, clientId: string | null): HTMLButtonElement {
  const node = createEl('button', 'chatgpt-continue') as HTMLButtonElement;
  node.type = 'button';
  node.append(logo(), createEl('span', undefined, 'Continue with ChatGPT'));
  node.onclick = () => void signIn(host, clientId);
  return node;
}

function logo(): HTMLElement {
  const mark = createEl('span', 'chatgpt-logo');
  mark.setAttribute('aria-hidden', 'true');
  return mark;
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

function button(label: string, run: (self: HTMLButtonElement) => void | Promise<void>): HTMLButtonElement {
  const node = createEl('button', 'btn small', label) as HTMLButtonElement;
  node.type = 'button';
  node.onclick = () => void run(node);
  return node;
}
