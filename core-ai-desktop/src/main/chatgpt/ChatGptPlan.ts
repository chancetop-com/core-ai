// The ChatGPT plan as a model connection: sign-in on one side, the connection the engines read
// (llm-providers.json) on the other. The connection exists exactly while an account is signed in.
import { CHATGPT_PLAN_PROTOCOL, type ChatGptPlanResult, type ChatGptPlanStatus } from '../../shared/chatGptPlan';
import { settleDefault, slugifyLabel, upsertProfile, deleteProfile, type LlmProviderProfile, type ProviderStoreFile } from '../providers/ProviderStore';
import { activeAccount, ChatGptAccounts, dropTokens, type ChatGptAccount, type Fetch } from './ChatGptAccounts';
import { PlanNotAllowedError, revokeSession, signInWithChatGpt } from './chatGptSignIn';

const LABEL = 'ChatGPT plan';
const MODELS_TIMEOUT_MS = 20_000;
/** From the least to the most thinking; the order in which the composer lists them. */
const EFFORTS = ['none', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'];
const COMMON_EFFORTS = ['low', 'medium', 'high'];

export interface ChatGptPlanOptions {
  accountsFile: string;
  issuer: string;
  apiUrl: string;
  openBrowser(url: string): void;
  request: Fetch;
  loadStore(): { store: ProviderStoreFile; error?: string };
  saveStore(store: ProviderStoreFile): void;
  /** Whether the user is signed in to core-ai-server, which is a connection too. */
  serverSignedIn(): boolean;
  /** The connection changed: running engines have to read it again. */
  onConnectionChanged(): Promise<void>;
  onStatus(): void;
}

interface Catalog {
  models: string[];
  /** Works for each of the models. */
  efforts: string[];
  modelEfforts: Record<string, string[]>;
}

export class ChatGptPlan {
  private readonly accounts: ChatGptAccounts;
  private attempt: AbortController | null = null;
  private modelsError: string | null = null;

  constructor(private readonly options: ChatGptPlanOptions) {
    this.accounts = new ChatGptAccounts(options.accountsFile, options.request);
  }

  async status(): Promise<ChatGptPlanStatus> {
    const content = await this.accounts.read();
    const connection = this.connection(this.options.loadStore().store);
    const signedIn = Boolean(activeAccount(content)?.refreshToken);
    return {
      state: this.attempt ? 'signing_in' : signedIn ? 'signed_in' : 'signed_out',
      accounts: content.accounts.map((account) => ({
        clientId: account.clientId, email: account.email, active: account.clientId === content.active, signedIn: Boolean(account.refreshToken),
      })),
      connectionId: connection?.id ?? null,
      models: signedIn ? connection?.models ?? [] : [],
      modelsError: signedIn ? this.modelsError : null,
    };
  }

  /** Signs in to a saved account, or registers another one when `clientId` is null. */
  async signIn(clientId: string | null): Promise<ChatGptPlanResult> {
    this.attempt?.abort();
    const attempt = new AbortController();
    this.attempt = attempt;
    this.options.onStatus();
    try {
      const saved = clientId === null ? null : (await this.accounts.read()).accounts.find((account) => account.clientId === clientId) ?? null;
      const account = await signInWithChatGpt({
        issuer: this.options.issuer, hostId: await this.accounts.hostId(), account: saved, openBrowser: this.options.openBrowser, request: this.options.request, signal: attempt.signal,
      });
      const before = await this.accounts.read();
      await this.save(account, true);
      this.finish(attempt);
      await this.refreshModels();
      return { ok: true, status: await this.status(), firstUse: before.accounts.every((entry) => !entry.savedAt) };
    } catch (error) {
      if (error instanceof PlanNotAllowedError) await this.save(error.account, false);
      this.finish(attempt);
      return this.failed(error);
    }
  }

  cancelSignIn(): void {
    this.attempt?.abort();
  }

  /** Switches to an account that is still signed in. */
  async use(clientId: string): Promise<ChatGptPlanResult> {
    return this.run(async () => {
      await this.accounts.change((content) => {
        const account = content.accounts.find((entry) => entry.clientId === clientId);
        if (!account?.refreshToken) throw new Error('Sign in to this account first.');
        content.active = clientId;
      });
      await this.refreshModels(true);
    });
  }

  /** Forgets the tokens first and tells OpenAI afterwards, which can take long when it is not reachable. */
  async signOut(clientId: string): Promise<ChatGptPlanResult> {
    let confirmed = true;
    const result = await this.run(async () => {
      let ended: ChatGptAccount | null = null;
      const content = await this.accounts.change((latest) => {
        const account = latest.accounts.find((entry) => entry.clientId === clientId);
        if (account) {
          ended = structuredClone(account);
          dropTokens(account);
          delete account.idToken;
        }
        if (latest.active === clientId) latest.active = null;
      });
      const removed = activeAccount(content) ? Promise.resolve() : this.removeConnection();
      this.options.onStatus();
      [confirmed] = await Promise.all([ended ? revokeSession(this.options.request, ended) : true, removed]);
    });
    const notice = 'Signed out on this computer, but OpenAI could not be reached to end the session. You can disconnect core-ai in ChatGPT under Settings.';
    return result.ok && !confirmed ? { ...result, notice } : result;
  }

  /** Reads the account's models into the connection. Never throws: a failure is part of the status. */
  async refreshModels(reload = false): Promise<void> {
    const account = activeAccount(await this.accounts.read());
    if (!account?.refreshToken) return;
    try {
      const catalog = await this.fetchCatalog();
      if (!catalog.models.length) throw new Error('OpenAI lists no models for this account.');
      let changed = false;
      await this.accounts.change((content) => {
        const latest = activeAccount(content);
        // Signed out or switched to another account while OpenAI was answering.
        if (latest?.clientId !== account.clientId || !latest.refreshToken) return;
        this.modelsError = null;
        // Another account has another token, even when it offers the same models.
        changed = this.saveConnection(catalog) || reload;
      });
      if (changed) await this.options.onConnectionChanged();
    } catch (error) {
      this.modelsError = error instanceof Error ? error.message : String(error);
    }
    this.options.onStatus();
  }

  private async run(action: () => Promise<void>): Promise<ChatGptPlanResult> {
    try {
      await action();
      this.options.onStatus();
      return { ok: true, status: await this.status() };
    } catch (error) {
      return this.failed(error);
    }
  }

  private async failed(error: unknown): Promise<ChatGptPlanResult> {
    return { ok: false, status: await this.status(), error: error instanceof Error ? error.message : String(error) };
  }

  private finish(attempt: AbortController): void {
    if (this.attempt === attempt) this.attempt = null;
    this.options.onStatus();
  }

  private async save(account: ChatGptAccount, activate: boolean): Promise<void> {
    await this.accounts.change((content) => {
      const index = content.accounts.findIndex((entry) => entry.clientId === account.clientId);
      if (index < 0) content.accounts.push(account);
      else content.accounts[index] = account;
      if (activate) content.active = account.clientId;
    });
  }

  private async fetchCatalog(): Promise<Catalog> {
    let token = await this.accounts.accessToken();
    let response = await this.requestModels(token);
    if (response.status === 401) {
      token = await this.accounts.accessToken(token);
      response = await this.requestModels(token);
    }
    const body = await response.text();
    if (!response.ok) throw new Error(refusal(response.status, body));
    return parseCatalog(JSON.parse(body));
  }

  private requestModels(token: string): Promise<Response> {
    return this.options.request(`${this.options.apiUrl}/models`, { headers: { Authorization: `Bearer ${token}` }, redirect: 'error', signal: AbortSignal.timeout(MODELS_TIMEOUT_MS) });
  }

  private connection(store: ProviderStoreFile): LlmProviderProfile | null {
    return store.profiles.find((profile) => profile.protocol === CHATGPT_PLAN_PROTOCOL) ?? null;
  }

  /** True when it differs from the saved one. */
  private saveConnection(catalog: Catalog): boolean {
    const store = this.loadStore();
    const existing = this.connection(store);
    const before = JSON.stringify(store);
    // Without a chosen default, the first direct connection becomes it. Signing in must not move new
    // chats away from the connection they use today.
    if (!existing) settleDefault(store, this.options.serverSignedIn());
    const profile = upsertProfile(store, {
      ...(existing ? { id: existing.id } : { id: slugifyLabel('chatgpt', store.profiles.map((entry) => entry.id)) }),
      protocol: CHATGPT_PLAN_PROTOCOL,
      label: LABEL,
      baseUrl: this.options.apiUrl,
      models: catalog.models,
      defaultModel: existing?.defaultModel && catalog.models.includes(existing.defaultModel) ? existing.defaultModel : catalog.models[0],
      reasoningLevels: catalog.efforts,
      modelReasoningLevels: catalog.modelEfforts,
      reasoningEffort: existing?.reasoningEffort && catalog.efforts.includes(existing.reasoningEffort) ? existing.reasoningEffort : null,
    });
    store.default ??= profile.id;
    const changed = JSON.stringify(store) !== before;
    if (changed) this.options.saveStore(store);
    return changed;
  }

  private async removeConnection(): Promise<void> {
    const store = this.loadStore();
    const existing = this.connection(store);
    if (!existing) return;
    deleteProfile(store, existing.id);
    this.options.saveStore(store);
    await this.options.onConnectionChanged();
  }

  private loadStore(): ProviderStoreFile {
    const { store, error } = this.options.loadStore();
    if (error) throw new Error(error);
    return store;
  }
}

/** `models[]` with `slug` and `visibility`; the thinking levels are not documented, so they are optional. */
export function parseCatalog(answer: unknown): Catalog {
  const listed = (answer as { models?: unknown } | null)?.models;
  const entries = (Array.isArray(listed) ? listed : []).filter((entry): entry is Record<string, unknown> =>
    Boolean(entry) && typeof entry === 'object' && typeof (entry as { slug?: unknown }).slug === 'string' && (entry as { visibility?: unknown }).visibility === 'list');
  const known = entries.map((entry) => [String(entry.slug), levelsOf(entry.supported_reasoning_levels)] as const)
    .map(([slug, levels]) => [slug, EFFORTS.filter((level) => levels.includes(level))] as const)
    .filter(([, levels]) => levels.length > 0);
  const shared = EFFORTS.filter((level) => known.length > 0 && known.every(([, levels]) => levels.includes(level)));
  return {
    models: [...new Set(entries.map((entry) => String(entry.slug)))],
    efforts: shared.length ? shared : COMMON_EFFORTS,
    modelEfforts: Object.fromEntries(known),
  };
}

function levelsOf(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return value.map((entry) => (typeof entry === 'string' ? entry : (entry as { effort?: unknown } | null)?.effort)).filter((level): level is string => typeof level === 'string');
}

function refusal(status: number, body: string): string {
  let reason = '';
  try {
    const parsed = JSON.parse(body) as { detail?: unknown; error?: { message?: unknown; code?: unknown } };
    reason = String(parsed.error?.message ?? parsed.error?.code ?? parsed.detail ?? '');
  } catch {
    // not JSON
  }
  return `OpenAI refused to list the models (HTTP ${status}${reason ? `: ${reason.slice(0, 300)}` : ''})`;
}
