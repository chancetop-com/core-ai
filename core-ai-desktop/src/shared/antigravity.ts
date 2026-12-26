// Chats that run in the user's own Antigravity CLI (agy). Google allows other apps to be its window, but
// not to use its sign-in or its models for an agent of their own: https://antigravity.google/terms

/** Marks the connection in llm-providers.json; the engine starts agy for chats bound to it. */
export const ANTIGRAVITY_PROTOCOL = 'antigravity';
export const ANTIGRAVITY_INSTALL_URL = 'https://antigravity.google/docs/getting-started?tab=cli';

export interface AntigravityStatus {
  installed: boolean;
  /** Its models are offered in the model menu. */
  connected: boolean;
  /** Null until agy has been asked. */
  signedIn: boolean | null;
  /** What agy says about the sign-in; shown, never saved. */
  account: string | null;
  /** `code`: the browser is open and agy waits for the code Google shows at the end. */
  step: 'idle' | 'working' | 'code';
  models: string[];
  error: string | null;
}

export type AntigravityResult = { ok: true } | { ok: false; error: string };
