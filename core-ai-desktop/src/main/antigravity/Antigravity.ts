// The Antigravity connection: whether agy is installed and signed in, which models it offers, and the entry
// in llm-providers.json that lets a chat be bound to it. agy keeps its sign-in to itself.
import { ANTIGRAVITY_PROTOCOL, type AntigravityResult, type AntigravityStatus } from '../../shared/antigravity';
import type { CliRunner } from '../plans/cliSession';
import { deleteProfile, effectiveDefaultConnection, slugifyLabel, upsertProfile, type LlmProviderProfile, type ProviderStoreFile } from '../providers/ProviderStore';
import type { SignInAttempt } from './agySignIn';

const LABEL = 'Antigravity';
/** Only names the service in the settings file; nothing is sent there by this app. */
const HOME_PAGE = 'https://antigravity.google';
const TIMEOUT_MS = 60_000;
const NOT_INSTALLED = 'The Antigravity CLI (agy) is not installed on this computer.';

export interface AntigravityOptions {
  /** The executable, or null when it is not installed. */
  resolve(): string | null;
  run: CliRunner;
  startSignIn(file: string, onPage: (url: string) => void): SignInAttempt;
  openBrowser(url: string): void;
  loadStore(): { store: ProviderStoreFile; error?: string };
  saveStore(store: ProviderStoreFile): void;
  serverSignedIn(): boolean;
  /** The connection changed: running engines have to read it again. */
  onConnectionChanged(): Promise<void>;
  onStatus(): void;
}

export class Antigravity {
  private step: AntigravityStatus['step'] = 'idle';
  private signedIn: boolean | null = null;
  private account: string | null = null;
  private error: string | null = null;
  private attempt: SignInAttempt | null = null;
  private running: Promise<AntigravityResult> | null = null;

  constructor(private readonly options: AntigravityOptions) {}

  status(): AntigravityStatus {
    const connection = this.connection(this.options.loadStore().store);
    return {
      installed: this.options.resolve() !== null,
      connected: connection !== null,
      signedIn: this.signedIn,
      account: this.account,
      step: this.step,
      models: connection?.models ?? [],
      error: this.error,
    };
  }

  /** Signs in where that is needed, then offers the models. */
  connect(): Promise<AntigravityResult> {
    return this.once(async (file) => {
      if (!await this.checkSignIn(file)) await this.signIn(file);
      await this.saveModels(file);
    });
  }

  submitCode(code: string): void {
    if (this.step !== 'code' || !code.trim()) return;
    this.attempt?.submit(code);
    this.show('working');
  }

  cancel(): void {
    this.attempt?.cancel();
  }

  /** Reads sign-in and models again. Does nothing while Antigravity is not in use here. */
  refresh(): Promise<AntigravityResult> {
    if (!this.connection(this.options.loadStore().store)) return Promise.resolve({ ok: true });
    return this.once(async (file) => {
      if (await this.checkSignIn(file)) await this.saveModels(file);
    });
  }

  /** Takes the models away again. agy stays signed in, because the user's terminal uses the same sign-in. */
  async disconnect(): Promise<AntigravityResult> {
    this.cancel();
    await this.running;
    try {
      const store = this.loadStore();
      const connection = this.connection(store);
      this.error = null;
      if (connection) {
        deleteProfile(store, connection.id);
        this.options.saveStore(store);
        await this.options.onConnectionChanged();
      }
      return { ok: true };
    } catch (error) {
      return this.failed(error);
    } finally {
      this.options.onStatus();
    }
  }

  private once(action: (file: string) => Promise<void>): Promise<AntigravityResult> {
    this.running ??= this.run(action).finally(() => {
      this.running = null;
      this.show('idle');
    });
    return this.running;
  }

  private async run(action: (file: string) => Promise<void>): Promise<AntigravityResult> {
    this.error = null;
    this.show('working');
    try {
      const file = this.options.resolve();
      if (!file) throw new Error(NOT_INSTALLED);
      await action(file);
      return { ok: true };
    } catch (error) {
      return this.failed(error);
    }
  }

  private failed(error: unknown): AntigravityResult {
    this.error = error instanceof Error ? error.message : String(error);
    return { ok: false, error: this.error };
  }

  private show(step: AntigravityStatus['step']): void {
    this.step = step;
    this.options.onStatus();
  }

  private async checkSignIn(file: string): Promise<boolean> {
    const result = await this.options.run(file, ['login', '--status'], TIMEOUT_MS);
    if (result.timedOut || result.code === null) throw new Error(result.timedOut ? 'Antigravity took too long to answer.' : result.stderr || NOT_INSTALLED);
    this.signedIn = result.code === 0;
    this.account = this.signedIn ? accountOf(result.stdout) : null;
    if (!this.signedIn && !/not signed in/i.test(result.stderr + result.stdout)) throw new Error(outdated(result.stderr));
    return this.signedIn;
  }

  private async signIn(file: string): Promise<void> {
    this.attempt = this.options.startSignIn(file, (url) => {
      this.options.openBrowser(url);
      this.show('code');
    });
    const problem = await this.attempt.done;
    this.attempt = null;
    if (problem !== null) throw new Error(problem);
    this.show('working');
    if (!await this.checkSignIn(file)) throw new Error('Antigravity is still signed out. Try again.');
  }

  private async saveModels(file: string): Promise<void> {
    const result = await this.options.run(file, ['models'], TIMEOUT_MS);
    const models = parseModels(result.stdout);
    if (!models.length) throw new Error(result.timedOut ? 'Antigravity took too long to list its models.' : lastLine(result.stderr) ?? 'Antigravity lists no models for this account.');
    const store = this.loadStore();
    const existing = this.connection(store);
    const before = JSON.stringify(store);
    // Connecting must not move new chats away from the connection they use today.
    if (!existing && !store.default) store.default = effectiveDefaultConnection(store, this.options.serverSignedIn()).connectionId;
    upsertProfile(store, {
      id: existing?.id ?? slugifyLabel(ANTIGRAVITY_PROTOCOL, store.profiles.map((entry) => entry.id)),
      protocol: ANTIGRAVITY_PROTOCOL,
      label: LABEL,
      baseUrl: HOME_PAGE,
      models,
      defaultModel: existing?.defaultModel && models.includes(existing.defaultModel) ? existing.defaultModel : models[0],
    });
    if (JSON.stringify(store) === before) return;
    this.options.saveStore(store);
    await this.options.onConnectionChanged();
  }

  private connection(store: ProviderStoreFile): LlmProviderProfile | null {
    return store.profiles.find((profile) => profile.protocol === ANTIGRAVITY_PROTOCOL) ?? null;
  }

  private loadStore(): ProviderStoreFile {
    const { store, error } = this.options.loadStore();
    if (error) throw new Error(error);
    return store;
  }
}

/** `agy models` prints one model per line: its id, a tab and its name. */
export function parseModels(output: string): string[] {
  const ids = output.split('\n').map((line) => /^([a-z0-9][\w.:-]*)\t\S/i.exec(line)?.[1]).filter((id): id is string => id !== undefined);
  return [...new Set(ids)];
}

/** "Signed in as someone@example.com (Google OAuth)." */
function accountOf(output: string): string | null {
  return /signed in as (\S+@\S+)/i.exec(output)?.[1] ?? null;
}

function outdated(stderr: string): string {
  return `${lastLine(stderr) ?? 'Antigravity did not say whether it is signed in.'} Update it with "agy update" and try again.`;
}

function lastLine(output: string): string | null {
  const line = output.split('\n').map((entry) => entry.trim()).filter(Boolean).pop();
  return line ? line.replace(/^Error:\s*/, '').slice(0, 300) : null;
}
