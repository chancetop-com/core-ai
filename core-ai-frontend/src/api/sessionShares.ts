import { getAuthHeaders } from './client';
import type { Span, Trace } from './client';
import type { HistoryMessage, SessionArtifact } from './session';

export interface SharedSessionArtifact extends SessionArtifact {
  download_url?: string;
}

export interface SessionShareView {
  id: string;
  session_id: string;
  title?: string;
  url?: string | null;
  max_message_seq: number;
  message_count: number;
  created_at: string;
  expires_at: string;
  revoked_at?: string;
  allow_fork?: boolean;
}

export interface SessionShareStatus {
  share?: SessionShareView;
  artifacts: SharedSessionArtifact[];
}

export interface SharedSessionView {
  title?: string;
  max_message_seq: number;
  message_count: number;
  created_at: string;
  expires_at: string;
  artifacts: SharedSessionArtifact[];
  allow_fork?: boolean;
}

export interface ShareForkPreview {
  forkable: boolean;
  source_agent_accessible: boolean;
  source_agent_id?: string | null;
  source_agent_name?: string | null;
  estimated_tokens?: number;
  max_message_seq?: number;
  message_count?: number;
}

export interface ForkSharedSessionRequest {
  up_to_message_seq?: number;
  target_agent_id?: string;
  detach_agent?: boolean;
  title?: string;
}

export interface ForkSharedSessionResponse {
  session_id: string;
  title?: string;
  forked_from_message_seq?: number;
  agent_id?: string | null;
  detached_no_tools?: boolean;
  imported_file_count?: number;
}

export interface SharedSessionMessages {
  messages: HistoryMessage[];
  next_offset?: number;
}

export class ShareRequestError extends Error {
  readonly status: number;
  readonly errorCode?: string;

  constructor(message: string, status: number, errorCode?: string) {
    super(message);
    this.name = 'ShareRequestError';
    this.status = status;
    this.errorCode = errorCode;
  }
}

async function shareRequest<T>(
  path: string,
  anonymous: boolean,
  options?: RequestInit,
  cookieOnly = false,
): Promise<T> {
  const baseHeaders: Record<string, string> = anonymous
    ? { Accept: 'application/json' }
    : cookieOnly
      ? { Accept: 'application/json', 'Content-Type': 'application/json' }
      : getAuthHeaders();
  const extraHeaders = options?.headers ? (options.headers as Record<string, string>) : {};
  const response = await fetch(path, {
    ...options,
    credentials: anonymous ? 'omit' : 'same-origin',
    headers: { ...baseHeaders, ...extraHeaders },
    cache: 'no-store',
    referrerPolicy: 'no-referrer',
  });
  if (!response.ok) {
    const fallback = anonymous && [401, 403, 404, 410].includes(response.status)
      ? 'This shared content is unavailable. The link may have expired or been revoked.'
      : `Request failed (${response.status}). Please try again.`;
    let message = fallback;
    let errorCode: string | undefined;
    if (!anonymous) {
      const body = await response.json().catch(() => null);
      if (typeof body?.message === 'string') message = body.message;
      if (typeof body?.errorCode === 'string') errorCode = body.errorCode;
    }
    throw new ShareRequestError(message, response.status, errorCode);
  }
  if (response.status === 204) return undefined as T;
  const text = await response.text();
  return text ? JSON.parse(text) as T : undefined as T;
}

const ownerPath = (id: string) => `/api/sessions/${encodeURIComponent(id)}/shares`;
const publicPath = (token: string) => `/api/public/session-shares/${encodeURIComponent(token)}`;
const shareForkPath = (token: string) => `/api/session-shares/${encodeURIComponent(token)}`;

export const sessionShareApi = {
  get: (sessionId: string) => shareRequest<SessionShareStatus>(ownerPath(sessionId), false),
  create: (sessionId: string, expiresInDays: 1 | 7 | 30, allowFork?: boolean) => {
    const payload: { expires_in_days: number; allow_fork?: boolean } = { expires_in_days: expiresInDays };
    if (allowFork !== undefined) payload.allow_fork = allowFork;
    return shareRequest<SessionShareView>(ownerPath(sessionId), false, {
      method: 'POST', body: JSON.stringify(payload),
    });
  },
  setAllowFork: (sessionId: string, shareId: string, allowFork: boolean) => shareRequest<SessionShareView>(
    `${ownerPath(sessionId)}/${encodeURIComponent(shareId)}/allow-fork`,
    false,
    { method: 'PUT', body: JSON.stringify({ allow_fork: allowFork }) },
  ),
  revoke: (sessionId: string, shareId: string) => shareRequest<void>(`${ownerPath(sessionId)}/${encodeURIComponent(shareId)}`, false, { method: 'DELETE' }),
};

export const sessionShareForkApi = {
  preview: (token: string) => shareRequest<ShareForkPreview>(`${shareForkPath(token)}/fork-preview`, false, { method: 'GET' }, true),
  fork: (token: string, request: ForkSharedSessionRequest, idempotencyKey?: string) => shareRequest<ForkSharedSessionResponse>(
    `${shareForkPath(token)}/fork`,
    false,
    {
      method: 'POST',
      body: JSON.stringify(request),
      headers: idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : undefined,
    },
    true,
  ),
  listAgents: async (): Promise<{ id: string; name: string }[]> => {
    try {
      const data = await shareRequest<{ agents?: { id: string; name: string; type?: string; status?: string }[] }>(
        '/api/agents?view=picker', false, { method: 'GET' }, true,
      );
      if (!Array.isArray(data?.agents)) return [];
      return data.agents
        .filter(a => a.type !== 'LLM_CALL' && (a.status === 'PUBLISHED' || a.type === 'local' || a.status == null))
        .map(a => ({ id: a.id, name: a.name }));
    } catch {
      return [];
    }
  },
};

export const publicSessionShareApi = {
  get: (token: string) => shareRequest<SharedSessionView>(publicPath(token), true),
  messages: (token: string, offset = 0, limit = 50) => shareRequest<SharedSessionMessages>(`${publicPath(token)}/messages?${new URLSearchParams({ offset: String(offset), limit: String(limit) })}`, true),
  trace: (token: string, traceId: string) => shareRequest<Trace>(`${publicPath(token)}/traces/${encodeURIComponent(traceId)}`, true),
  spans: async (token: string, traceId: string) => (await shareRequest<{ spans: Span[] }>(`${publicPath(token)}/traces/${encodeURIComponent(traceId)}/spans`, true)).spans ?? [],
  span: (token: string, traceId: string, spanId: string) => shareRequest<Span>(`${publicPath(token)}/traces/${encodeURIComponent(traceId)}/spans/${encodeURIComponent(spanId)}`, true),
};

export function sharedFileUrl(value: string | undefined, token?: string): string | null {
  if (!value) return null;
  try {
    const url = new URL(value, window.location.origin);
    if (url.origin !== window.location.origin || url.search || url.hash) return null;
    const match = /^\/api\/public\/session-shares\/([^/]+)\/files\/([^/]+)\/content$/.exec(url.pathname);
    if (!match || (token !== undefined && match[1] !== encodeURIComponent(token))) return null;
    return url.pathname;
  } catch {
    return null;
  }
}

export async function downloadSharedFile(artifact: SharedSessionArtifact, token: string): Promise<void> {
  const url = sharedFileUrl(artifact.download_url, token);
  if (!url) throw new Error('This file is not available in this share.');
  const response = await fetch(url, { credentials: 'omit', cache: 'no-store', referrerPolicy: 'no-referrer' });
  if (!response.ok) throw new Error('This file is unavailable. The share or original file may no longer be available.');
  const objectUrl = URL.createObjectURL(await response.blob());
  const link = document.createElement('a');
  link.href = objectUrl;
  link.download = artifact.file_name || 'download';
  link.click();
  setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
}
