// ~/.core-ai/chatgpt-plan.json: the ChatGPT accounts this computer is signed in to. Engines renew the
// tokens in the same file (ChatGptPlanSignIn.java). Every renewal invalidates the previous refresh
// token, so whoever changes the file holds chatgpt-plan.json.lock: creating it takes the lock,
// deleting it releases it, and one that outlived every possible renewal belongs to a dead process.
// The lock names its holder, so that a process that was suspended for too long does not release the
// lock of the one that took over. Only the holder of chatgpt-plan.json.lock.takeover may remove an
// abandoned lock, so that two waiting processes cannot both take over.
import { randomUUID } from 'node:crypto';
import { mkdir, open, readFile, rename, rm, stat, writeFile } from 'node:fs/promises';
import path from 'node:path';

const LOCK_ABANDONED_MS = 75_000;
const LOCK_WAIT_MS = 90_000;
const LOCK_POLL_MS = 100;
const RENEW_EARLY_MS = 5 * 60_000;
const REQUEST_TIMEOUT_MS = 30_000;
export const PLAN_RESOURCE = 'https://api.openai.com/v1';
const SIGNED_OUT_CODES = new Set(['invalid_grant', 'invalid_refresh_token', 'token_expired', 'refresh_token_expired', 'refresh_token_invalidated', 'refresh_token_reused']);

export interface ChatGptAccount {
  clientId: string;
  issuer: string;
  /** Verified identity of the account, compared when the user signs in to it again. */
  subject: string;
  email: string | null;
  tokenEndpoint: string;
  scopes: string[];
  idToken?: string;
  accessToken?: string;
  refreshToken?: string;
  expiresAt?: number;
  savedAt?: number;
}

export interface ChatGptAccountsFile {
  version: 1;
  /** Stands for this computer towards OpenAI, for as long as the file exists. */
  hostId: string;
  active: string | null;
  accounts: ChatGptAccount[];
}

/** Electron's own `net.fetch` in the app, because Node's does not use the system proxy. */
export type Fetch = (url: string, init?: RequestInit) => Promise<Response>;

export interface TokenAnswer {
  access_token?: unknown;
  refresh_token?: unknown;
  id_token?: unknown;
  expires_in?: unknown;
  scope?: unknown;
  error?: unknown;
}

export class ChatGptAccounts {
  constructor(private readonly file: string, private readonly request: Fetch = fetch, private readonly now: () => number = Date.now) {}

  async read(): Promise<ChatGptAccountsFile> {
    try {
      const parsed = JSON.parse(await readFile(this.file, 'utf8')) as Partial<ChatGptAccountsFile>;
      if (typeof parsed.hostId === 'string' && Array.isArray(parsed.accounts)) {
        return { version: 1, hostId: parsed.hostId, active: parsed.active ?? null, accounts: parsed.accounts };
      }
    } catch {
      // Not signed in yet, or unreadable: signing in again repairs both.
    }
    return { version: 1, hostId: `urn:uuid:${randomUUID()}`, active: null, accounts: [] };
  }

  /** `edit` cannot wait for anything: a lock held for too long counts as abandoned. */
  async change(edit: (content: ChatGptAccountsFile) => void): Promise<ChatGptAccountsFile> {
    return this.locked(() => this.edit(edit));
  }

  /** The identifier has to be on disk before the first sign-in that mentions it. */
  async hostId(): Promise<string> {
    return (await this.change(() => undefined)).hostId;
  }

  /** A token for the active account that is valid now. `refused` is one the endpoint did not accept. */
  async accessToken(refused?: string): Promise<string> {
    const current = activeAccount(await this.read());
    if (current?.accessToken && current.accessToken !== refused && !this.renewalDue(current)) return current.accessToken;
    return this.locked(async () => {
      const account = activeAccount(await this.read());
      if (!account?.refreshToken) throw new Error('You are not signed in to ChatGPT.');
      if (account.accessToken && account.accessToken !== current?.accessToken && !this.renewalDue(account)) return account.accessToken;
      const { clientId, refreshToken } = account;
      const { answer, status } = await postForm(this.request, account.tokenEndpoint, {
        grant_type: 'refresh_token', client_id: clientId, refresh_token: refreshToken, resource: PLAN_RESOURCE,
      });
      const code = errorCode(answer);
      const renewed = status === 200 && typeof answer.access_token === 'string';
      if (!renewed && !(code && SIGNED_OUT_CODES.has(code))) throw new Error(`Could not renew the ChatGPT sign-in: ${code ?? `HTTP ${status}`}`);
      let token: string | undefined;
      await this.edit((content) => {
        const latest = content.accounts.find((entry) => entry.clientId === clientId);
        // This process may have been suspended until another one took over the lock, and must not
        // bring back an older state.
        if (latest?.refreshToken === refreshToken) {
          if (renewed) applyTokens(latest, answer, this.now());
          else dropTokens(latest);
        }
        token = latest?.accessToken;
      });
      if (!token) throw new Error('Your ChatGPT sign-in has ended. Sign in again.');
      return token;
    });
  }

  private renewalDue(account: ChatGptAccount): boolean {
    return (account.expiresAt ?? 0) - RENEW_EARLY_MS <= this.now();
  }

  private async edit(edit: (content: ChatGptAccountsFile) => void): Promise<ChatGptAccountsFile> {
    const content = await this.read();
    edit(content);
    await this.write(content);
    return content;
  }

  private async write(content: ChatGptAccountsFile): Promise<void> {
    const temporary = `${this.file}.${process.pid}.${randomUUID()}.tmp`;
    // Private from its first byte, not only after the rename.
    const handle = await open(temporary, 'wx', 0o600);
    try {
      await handle.writeFile(`${JSON.stringify(content, null, 2)}\n`);
      await handle.sync();
    } finally {
      await handle.close();
    }
    for (let attempt = 1; ; attempt += 1) {
      try {
        await rename(temporary, this.file);
        return;
      } catch (error) {
        // Windows refuses while another process is reading the old file.
        if (attempt === 5) {
          await rm(temporary, { force: true });
          throw error;
        }
        await pause(LOCK_POLL_MS);
      }
    }
  }

  private async locked<T>(action: () => Promise<T>): Promise<T> {
    const lock = `${this.file}.lock`;
    const holder = randomUUID();
    await mkdir(path.dirname(this.file), { recursive: true });
    const deadline = Date.now() + LOCK_WAIT_MS;
    while (!await createLock(lock, holder)) {
      if (await isAbandoned(lock)) await removeAbandoned(lock);
      if (Date.now() > deadline) throw new Error('The ChatGPT sign-in is in use by another process. Try again.');
      await pause(LOCK_POLL_MS);
    }
    try {
      return await action();
    } finally {
      if (await readFile(lock, 'utf8').catch(() => null) === holder) await rm(lock, { force: true });
    }
  }
}

/** False when somebody else has it. */
async function createLock(file: string, holder: string): Promise<boolean> {
  try {
    await writeFile(file, holder, { flag: 'wx' });
    return true;
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code ?? '';
    // Windows gives the other answers about a file that is just being deleted.
    if (code === 'EEXIST' || (process.platform === 'win32' && ['EPERM', 'EACCES', 'EBUSY'].includes(code))) return false;
    throw error;
  }
}

async function isAbandoned(lock: string): Promise<boolean> {
  return stat(lock).then((info) => Date.now() - info.mtimeMs > LOCK_ABANDONED_MS, () => false);
}

async function removeAbandoned(lock: string): Promise<void> {
  const takeover = `${lock}.takeover`;
  if (!await createLock(takeover, '')) {
    if (await isAbandoned(takeover)) await rm(takeover, { force: true });
    return;
  }
  try {
    // Another process may have removed it and taken the lock since this one looked.
    if (await isAbandoned(lock)) await rm(lock, { force: true });
  } finally {
    await rm(takeover, { force: true });
  }
}

export function activeAccount(content: ChatGptAccountsFile): ChatGptAccount | null {
  return content.accounts.find((account) => account.clientId === content.active) ?? null;
}

export function dropTokens(account: ChatGptAccount): void {
  delete account.accessToken;
  delete account.refreshToken;
}

export function applyTokens(account: ChatGptAccount, answer: TokenAnswer, now: number): void {
  account.accessToken = String(answer.access_token);
  account.expiresAt = now + (typeof answer.expires_in === 'number' ? answer.expires_in : 3600) * 1000;
  account.savedAt = now;
  if (typeof answer.refresh_token === 'string') account.refreshToken = answer.refresh_token;
  if (typeof answer.id_token === 'string') account.idToken = answer.id_token;
  if (typeof answer.scope === 'string') account.scopes = answer.scope.split(/\s+/).filter(Boolean);
}

export async function postForm(request: Fetch, url: string, fields: Record<string, string>): Promise<{ status: number; answer: TokenAnswer }> {
  const response = await request(url, {
    method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' }, body: new URLSearchParams(fields).toString(), redirect: 'error', signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
  });
  const text = await response.text();
  try {
    return { status: response.status, answer: (JSON.parse(text) ?? {}) as TokenAnswer };
  } catch {
    return { status: response.status, answer: {} };
  }
}

export function errorCode(answer: TokenAnswer): string | null {
  const { error } = answer;
  if (typeof error === 'string') return error;
  const code = (error as { code?: unknown } | null | undefined)?.code;
  return typeof code === 'string' ? code : null;
}

function pause(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
