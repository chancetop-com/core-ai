// Using a ChatGPT plan as a model connection: what the app window needs to know about the sign-in.
// The rules come from https://developers.openai.com/siwc/token-sharing-open-source

/** Marks the connection in llm-providers.json; the engine picks its transport by this value. */
export const CHATGPT_PLAN_PROTOCOL = 'chatgpt-plan';
export const CHATGPT_USAGE_URL = 'https://chatgpt.com/settings/usage';

export interface ChatGptAccountView {
  /** The registration OpenAI issued for this account; two of them can share one e-mail address. */
  clientId: string;
  email: string | null;
  active: boolean;
  /** False after signing out: the registration is kept so signing in again does not create another one. */
  signedIn: boolean;
}

export interface ChatGptPlanStatus {
  /** `signing_in` lasts from opening the browser until the user finishes, cancels or gives up. */
  state: 'signed_out' | 'signing_in' | 'signed_in';
  accounts: ChatGptAccountView[];
  /** Also set while signed out when the sign-in ended by itself: chats may still be bound to it. */
  connectionId: string | null;
  models: string[];
  /** Why the models could not be loaded, although the account is signed in. */
  modelsError: string | null;
}

export type ChatGptPlanResult = { ok: true; status: ChatGptPlanStatus; firstUse?: boolean; notice?: string } | { ok: false; status: ChatGptPlanStatus; error: string };
