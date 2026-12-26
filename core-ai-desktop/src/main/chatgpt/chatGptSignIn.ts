// "Continue with ChatGPT": authorization code flow with PKCE in the system browser, answered on a
// loopback address. The first sign-in to an account registers this app for it and returns the client
// ID that every later sign-in to the same account has to reuse.
// https://developers.openai.com/siwc/token-sharing-open-source/sign-in
import { createHash, randomBytes } from 'node:crypto';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { applyTokens, dropTokens, errorCode, PLAN_RESOURCE, postForm, type ChatGptAccount, type Fetch } from './ChatGptAccounts';
import { verifyIdToken, type SigningKey } from './idToken';

const APP_NAME = 'core-ai';
const REGISTRATION_CLIENT_ID = 'dynamic_agent_client';
const PLAN_SCOPE = 'chatgpt.tokens.use.direct';
const SCOPES = `openid profile email offline_access resource.invoke ${PLAN_SCOPE}`;
const CALLBACK_PATH = '/auth/callback';
const GIVE_UP_MS = 10 * 60_000;
const DISCOVERY_TIMEOUT_MS = 15_000;

export interface OAuthEndpoints {
  issuer: string;
  authorization: string;
  token: string;
  revocation: string;
  keys: string;
}

export interface SignInRequest {
  issuer: string;
  hostId: string;
  /** The saved registration to sign in to again; null registers a new account. */
  account: ChatGptAccount | null;
  openBrowser(url: string): void;
  request: Fetch;
  signal: AbortSignal;
}

/** The account is known, but its owner did not allow this app to use the plan. */
export class PlanNotAllowedError extends Error {
  constructor(readonly account: ChatGptAccount) {
    super('You signed in, but did not allow core-ai to use your ChatGPT plan. Sign in again and allow it.');
  }
}

export async function discoverEndpoints(request: Fetch, issuer: string): Promise<OAuthEndpoints> {
  const document = await getJson(request, `${issuer}/.well-known/openid-configuration`);
  const endpoint = (name: string): string => {
    const value = document[name];
    // Tokens go to these addresses, so they have to be on the issuer itself.
    if (typeof value !== 'string' || new URL(value).origin !== new URL(issuer).origin) throw new Error(`OpenAI's sign-in service returned an unexpected ${name}`);
    return value;
  };
  if (document.issuer !== issuer) throw new Error("OpenAI's sign-in service returned an unexpected issuer");
  return { issuer, authorization: endpoint('authorization_endpoint'), token: endpoint('token_endpoint'), revocation: endpoint('revocation_endpoint'), keys: endpoint('jwks_uri') };
}

export async function signInWithChatGpt(request: SignInRequest): Promise<ChatGptAccount> {
  const endpoints = await discoverEndpoints(request.request, request.issuer);
  const state = randomBytes(32).toString('base64url');
  const nonce = randomBytes(32).toString('base64url');
  const verifier = randomBytes(48).toString('base64url');
  const callback = await listen(state, endpoints.issuer, request.signal);
  try {
    // When it was cancelled in the meantime, the callback has already failed.
    if (!request.signal.aborted) request.openBrowser(authorizationUrl(endpoints, request, { state, nonce, verifier, redirectUri: callback.redirectUri }));
    const { code, clientId: issued } = await callback.result;
    const clientId = request.account?.clientId ?? issued;
    if (!clientId) throw new Error('OpenAI did not finish registering core-ai. Try again.');
    if (request.account && issued && issued !== request.account.clientId) throw new Error('The browser signed in to a different account. Use “Add account” for it.');
    const { status, answer } = await postForm(request.request, endpoints.token, {
      grant_type: 'authorization_code', client_id: clientId, code, code_verifier: verifier, redirect_uri: callback.redirectUri, resource: PLAN_RESOURCE,
    });
    if (status !== 200 || typeof answer.access_token !== 'string' || typeof answer.id_token !== 'string') {
      throw new Error(`OpenAI did not complete the sign-in: ${errorCode(answer) ?? `HTTP ${status}`}`);
    }
    const keys = (await getJson(request.request, endpoints.keys)).keys;
    const identity = verifyIdToken(answer.id_token, Array.isArray(keys) ? keys as SigningKey[] : [], { issuer: endpoints.issuer, clientId, nonce }, Date.now());
    if (request.account && identity.subject !== request.account.subject) throw new Error('The browser signed in to a different account. Use “Add account” for it.');
    const account: ChatGptAccount = { clientId, issuer: endpoints.issuer, subject: identity.subject, email: identity.email, tokenEndpoint: endpoints.token, scopes: [] };
    applyTokens(account, answer, Date.now());
    if (account.scopes.includes(PLAN_SCOPE)) return account;
    dropTokens(account);
    throw new PlanNotAllowedError(account);
  } finally {
    callback.close();
  }
}

/** Ends the session at OpenAI. False when that could not be confirmed. */
export async function revokeSession(request: Fetch, account: ChatGptAccount): Promise<boolean> {
  if (!account.refreshToken) return true;
  for (let attempt = 1; attempt <= 3; attempt += 1) {
    try {
      const { revocation } = await discoverEndpoints(request, account.issuer);
      const { status } = await postForm(request, revocation, { token: account.refreshToken, token_type_hint: 'refresh_token', client_id: account.clientId });
      if (status < 500) return status === 200;
    } catch {
      // offline or unreachable: try again
    }
    await new Promise((resolve) => setTimeout(resolve, attempt * 400));
  }
  return false;
}

function authorizationUrl(endpoints: OAuthEndpoints, request: SignInRequest, attempt: { state: string; nonce: string; verifier: string; redirectUri: string }): string {
  const { account } = request;
  const url = new URL(endpoints.authorization);
  const parameters: Record<string, string | null | undefined> = {
    client_id: account?.clientId ?? REGISTRATION_CLIENT_ID,
    agent_name_hint: account ? null : APP_NAME,
    ext_agent_host_id: request.hostId,
    id_token_hint: account?.idToken,
    login_hint: account?.email,
    response_type: 'code',
    redirect_uri: attempt.redirectUri,
    scope: SCOPES,
    resource: PLAN_RESOURCE,
    state: attempt.state,
    nonce: attempt.nonce,
    code_challenge_method: 'S256',
    code_challenge: createHash('sha256').update(attempt.verifier).digest('base64url'),
  };
  for (const [name, value] of Object.entries(parameters)) if (value) url.searchParams.set(name, value);
  return url.toString();
}

interface Callback {
  redirectUri: string;
  result: Promise<{ code: string; clientId: string | null }>;
  close(): void;
}

async function listen(state: string, issuer: string, signal: AbortSignal): Promise<Callback> {
  let settle: { resolve(value: { code: string; clientId: string | null }): void; reject(error: Error): void };
  const result = new Promise<{ code: string; clientId: string | null }>((resolve, reject) => { settle = { resolve, reject }; });
  // The flow may fail before anyone waits for the browser.
  result.catch(() => undefined);
  const server = http.createServer((request, response) => {
    const url = new URL(request.url ?? '/', 'http://127.0.0.1');
    if (request.method !== 'GET' || url.pathname !== CALLBACK_PATH || url.searchParams.get('state') !== state) {
      response.writeHead(404).end();
      return;
    }
    const denied = url.searchParams.get('error');
    const code = url.searchParams.get('code');
    const answeredBy = url.searchParams.get('iss');
    const failure = denied === 'access_denied' ? 'Signing in was declined in the browser.'
      : denied ? `OpenAI could not sign you in: ${denied}`
        : answeredBy && answeredBy !== issuer ? 'The answer did not come from OpenAI.'
          : code ? null : 'The browser returned without a sign-in code.';
    response.writeHead(200, { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', 'referrer-policy': 'no-referrer' });
    response.end(resultPage(failure === null));
    if (failure) settle.reject(new Error(failure));
    else settle.resolve({ code: code as string, clientId: url.searchParams.get('client_id') });
  });
  await new Promise<void>((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  const timer = setTimeout(() => settle.reject(new Error('The sign-in was not finished in time.')), GIVE_UP_MS);
  const onAbort = (): void => settle.reject(new Error('The sign-in was cancelled.'));
  if (signal.aborted) onAbort();
  signal.addEventListener('abort', onAbort, { once: true });
  return {
    redirectUri: `http://127.0.0.1:${(server.address() as AddressInfo).port}${CALLBACK_PATH}`,
    result,
    close: () => {
      clearTimeout(timer);
      signal.removeEventListener('abort', onAbort);
      server.close();
      server.closeIdleConnections();
    },
  };
}

function resultPage(ok: boolean): string {
  const text = ok ? 'You can close this tab and go back to core-ai.' : 'Go back to core-ai to try again.';
  return `<!doctype html><meta charset="utf-8"><title>core-ai</title><body style="font:16px/1.5 system-ui;margin:20vh auto;max-width:26em;text-align:center"><h1 style="font-size:20px">${ok ? 'Signed in to ChatGPT' : 'Not signed in'}</h1><p>${text}</p>`;
}

async function getJson(request: Fetch, url: string): Promise<Record<string, unknown>> {
  const response = await request(url, { redirect: 'error', signal: AbortSignal.timeout(DISCOVERY_TIMEOUT_MS) });
  if (!response.ok) throw new Error(`OpenAI's sign-in service answered with HTTP ${response.status}`);
  return await response.json() as Record<string, unknown>;
}
