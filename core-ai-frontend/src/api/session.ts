import type { PendingApprovalView } from './approvals';
import type { ToolRef } from './client';
export type { ToolRef } from './client';

const BASE = '';
const STATUS_TIMEOUT_MS = 30_000;
const HISTORY_TIMEOUT_MS = 120_000;

export type SessionStatus = 'idle' | 'running' | 'waiting_approval' | 'error';

export class SessionHttpError extends Error {
  readonly status: number;
  readonly errorCode?: string;

  constructor(status: number, message: string, errorCode?: string) {
    super(message);
    this.name = 'SessionHttpError';
    this.status = status;
    this.errorCode = errorCode;
  }
}

function getAuthHeaders(): Record<string, string> {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' };
  const apiKey = localStorage.getItem('apiKey');
  if (apiKey) headers['Authorization'] = `Bearer ${apiKey}`;
  return headers;
}

async function request<T>(url: string, options?: RequestInit): Promise<T> {
  const res = await fetch(`${BASE}${url}`, { headers: getAuthHeaders(), ...options });
  const text = await res.text();
  if (!res.ok) {
    let errorCode: string | undefined;
    if (text) {
      try {
        const parsed = JSON.parse(text);
        const code = parsed?.errorCode ?? parsed?.error_code;
        if (typeof code === 'string') errorCode = code;
      } catch {
        // non-JSON error body
      }
    }
    const detail = text ? `: ${text}` : '';
    throw new SessionHttpError(res.status, `${res.status} ${res.statusText}${detail}`, errorCode);
  }
  return text ? JSON.parse(text) : (undefined as T);
}

export interface SseBaseEvent {
  type: string;
  sessionId: string;
  timestamp: string;
}

export interface SseTextChunkEvent extends SseBaseEvent {
  content: string;
  is_final_chunk: boolean;
}

export interface SseReasoningChunkEvent extends SseBaseEvent {
  content: string;
  is_final_chunk: boolean;
}

export interface SseToolStartEvent extends SseBaseEvent {
  call_id: string;
  tool_name: string;
  tool_args?: Record<string, unknown>;
  tool_notes?: string;
  task_id?: string;
  run_in_background?: boolean;
  model?: string;
}

export interface SseToolResultEvent extends SseBaseEvent {
  call_id: string;
  tool_name: string;
  status: string;
  result?: string;
  tool_type?: string;
}

export interface SseToolApprovalRequestEvent extends SseBaseEvent {
  call_id: string;
  tool_name: string;
  arguments?: string;
  suggested_pattern?: string;
  approval_id?: string;
  approval_page_url?: string;
  args_sha256?: string;
  wait_expires_at?: string;
}

export interface SseTurnCompleteEvent extends SseBaseEvent {
  output?: string;
  cancelled?: boolean;
  max_turns_reached?: boolean;
  input_tokens?: number;
  output_tokens?: number;
}

export interface SseErrorEvent extends SseBaseEvent {
  message: string;
  detail?: string;
}

export interface SseStatusChangeEvent extends SseBaseEvent {
  status: string;
}

export interface SsePlanUpdateEvent extends SseBaseEvent {
  todos: Array<{ content: string; status: string }>;
}

export interface SseBatchToolStartEvent extends SseBaseEvent {
  group: string;
  tools: Array<{ call_id: string; tool_name: string; arguments: string }>;
  task_id?: string;
}

export interface SseEnvironmentOutputChunkEvent extends SseBaseEvent {
  source: string;
  call_id: string;
  chunk: string;
}

interface CompressionMetrics {
  context_tokens?: number | null;
  after_context_tokens?: number | null;
  max_context_tokens?: number | null;
  trigger_threshold?: number | null;
}

export interface SseCompressionEvent extends SseBaseEvent, CompressionMetrics {
  before_count: number;
  after_count: number;
  completed: boolean;
}

export interface SseTaskStatusEvent extends SseBaseEvent {
  task_id: string;
  tool_name?: string;
  status: string;
}

export interface SseSandboxEvent extends SseBaseEvent {
  sandbox_id?: string;
  sandbox_type?: string;
  message?: string;
  duration_ms?: number;
  hostname?: string;
  ip?: string;
  image?: string;
}

export interface SseCustomEvent extends SseBaseEvent {
  name: string;
  data: string;
  card?: string;
  call_id?: string;
}

export type SseEvent =
  | SseTextChunkEvent
  | SseReasoningChunkEvent
  | SseToolStartEvent
  | SseToolResultEvent
  | SseToolApprovalRequestEvent
  | SseTurnCompleteEvent
  | SseErrorEvent
  | SseStatusChangeEvent
  | SsePlanUpdateEvent
  | SseBatchToolStartEvent
  | SseEnvironmentOutputChunkEvent
  | SseCompressionEvent
  | SseSandboxEvent
  | SseTaskStatusEvent
  | SseCustomEvent;

export interface HistoryToolCall {
  call_id: string;
  name: string;
  arguments?: string;
  result?: string;
  status?: string;
}

export interface HistorySandbox {
  sandbox_id?: string;
  sandbox_type?: string;
  message?: string;
  duration_ms?: number;
  hostname?: string;
  ip?: string;
  image?: string;
}

export interface HistoryCompression extends CompressionMetrics {
  before_count?: number | null;
  after_count?: number | null;
}

export interface HistoryCustomEvent {
  name: string;
  data?: string;
  card?: string;
  call_id?: string;
}

export interface ChatSessionSummary {
  id: string;
  user_id?: string;
  agent_id?: string;
  source?: string;          // chat | test | api | a2a | scheduled
  schedule_id?: string;
  api_key_id?: string;
  title?: string;
  message_count?: number;
  created_at?: string;
  last_message_at?: string;
  notify_on_complete?: boolean;   // per-chat switch: notify on the owner's channel when a long turn ends
  forked_from_session_id?: string;
  forked_from_message_seq?: number;
  detached_no_tools?: boolean;
}

export interface SessionArtifact {
  file_id: string;
  file_name: string;
  content_type?: string;
  size?: number;
  title?: string;
  description?: string;
}

export interface HistoryMessage {
  role: string;
  content: string;
  thinking?: string;
  tools?: HistoryToolCall[];
  sandbox?: HistorySandbox;
  compression?: HistoryCompression;
  events?: HistoryCustomEvent[];
  seq?: number;
  trace_id?: string;
  timestamp?: string;
  metadata?: Record<string, string>;
}

export interface IdName {
  id: string;
  name: string;
}

export interface CreateSessionResponse {
  sessionId: string;
  loaded_tools?: IdName[];
  loaded_skills?: IdName[];
  loaded_sub_agents?: IdName[];
}

export interface LoadToolsResponse {
  loaded_tools: IdName[];
}

export interface LoadSkillsResponse {
  loaded_skills: IdName[];
}

export interface LoadSubAgentsResponse {
  loaded_sub_agents: IdName[];
}

export interface SessionInfo {
  id: string;
  agent_id: string;
  workspace_id?: string;
  forked_from_session_id?: string;
  forked_from_message_seq?: number;
  detached_no_tools?: boolean;
  loaded_tools?: ToolRef[];
  pending_approval?: PendingApprovalView | null;
  loaded_skill_ids?: string[];
  loaded_sub_agent_ids?: string[];
  dataset_config?: { dataset_id: string; permission: string; is_output?: boolean }[];
  knowledge_config?: { knowledge_base_id: string; allow_propose?: boolean }[];
}

export interface ForkSessionRequest {
  up_to_message_seq?: number;
  target_agent_id?: string;
  detach_agent?: boolean;
  source?: string;
  title?: string;
  prompt?: string;
}

export interface ForkSessionResponse {
  session_id: string;
  title?: string;
  forked_from_session_id: string;
  forked_from_message_seq?: number;
  truncated_active_turn: boolean;
  prompt_dispatched: boolean;
  initial_command_id?: string;
}

export interface SessionStatusResponse {
  sessionId: string;
  status: SessionStatus;
  createdAt?: string;
  lastActiveAt?: string;
  messageCount?: number;
  estimatedTokens?: number;
}

export interface CreateSessionOptions {
  config?: Record<string, unknown>;
  tools?: ToolRef[];
  skill_ids?: string[];
  sub_agent_ids?: string[];
  dataset_configs?: { dataset_id: string; permission: string; is_output?: boolean }[];
}

export interface SessionFeedback {
  // Layer 1: Outcome
  outcome: 'COMPLETED' | 'PARTIAL' | 'FAILED';
  // Layer 2: Failure Reasons
  failure_reasons?: string[];
  failure_detail?: string;
  // Layer 3: Ratings (1-5)
  understanding_rating?: number;
  problem_solving_rating?: number;
  tool_usage_rating?: number;
  communication_rating?: number;
  outcome_rating?: number;
  // Layer 4: Work-style Fit
  proactivity_fit?: 'TOO_ACTIVE' | 'JUST_RIGHT' | 'TOO_CONSERVATIVE';
  decision_fit?: 'SHOULD_DECIDE' | 'SHOULD_ASK' | 'JUST_RIGHT';
  // Layer 5: Trust
  trust_level?: 'FULLY_TRUST' | 'MOSTLY_TRUST' | 'NEED_CONFIRM' | 'WOULD_NOT_USE';
  // Free text
  comment?: string;
  // Auto-collected
  model_id?: string;
  token_count?: number;
  session_duration_ms?: number;
  tool_call_count?: number;
  tool_error_count?: number;
  message_count?: number;
  source?: string;
}

function openSessionStream(
  method: 'POST' | 'PUT', url: string,
  onEvent: (event: SseEvent) => void,
  onError?: (err: unknown) => void,
  onClose?: () => void,
  body?: string,
): AbortController {
  const controller = new AbortController();
  const xhr = new XMLHttpRequest();
  xhr.open(method, url, true);
  for (const [key, value] of Object.entries(getAuthHeaders())) {
    xhr.setRequestHeader(key, value);
  }
  xhr.setRequestHeader('Accept', 'text/event-stream');

  let offset = 0;
  let closed = false;
  let reportedRejection = false;
  xhr.onreadystatechange = () => {
    const done = xhr.readyState === xhr.DONE;
    if (closed || (!done && xhr.readyState !== xhr.LOADING)) return;
    closed = done;
    const text = xhr.responseText;
    let newline = text.indexOf('\n', offset);
    while (newline >= 0 && !controller.signal.aborted) {
      const line = text.slice(offset, newline);
      offset = newline + 1;
      newline = text.indexOf('\n', offset);
      if (!line.startsWith('data:')) continue;
      try {
        const event = JSON.parse(line.slice(5)) as SseEvent & { errorCode?: string; message?: string };
        if (event.errorCode) {
          reportedRejection = true;
          const message = `SSE request rejected: ${event.errorCode}: ${event.message || 'SSE error'}`;
          onError?.(xhr.status >= 400 ? new SessionHttpError(xhr.status, message) : new Error(message));
        } else {
          onEvent(event);
        }
      } catch {
        // Ignore malformed event lines.
      }
    }
    if (done) {
      if (xhr.status >= 400 && !reportedRejection) {
        onError?.(new SessionHttpError(xhr.status, `SSE request rejected: HTTP ${xhr.status}`));
      }
      onClose?.();
    }
  };
  xhr.onerror = () => onError?.(new Error('SSE connection error'));
  controller.signal.addEventListener('abort', () => xhr.abort());
  xhr.send(body);
  return controller;
}

export const sessionApi = {
  create: (agentId: string, options?: CreateSessionOptions | Record<string, unknown>) => {
    // Support legacy call signature: create(agentId, config)
    let body: Record<string, unknown>;
    if (options && ('config' in options || 'tools' in options || 'skill_ids' in options || 'sub_agent_ids' in options || 'dataset_configs' in options)) {
      const opts = options as CreateSessionOptions;
      body = agentId ? { agent_id: agentId, ...opts } : { ...opts };
    } else {
      body = agentId ? { agent_id: agentId, config: options } : { config: options };
    }
    return request<CreateSessionResponse>('/api/sessions', {
      method: 'POST',
      body: JSON.stringify(body),
    });
  },

  fork: (sessionId: string, body: ForkSessionRequest = {}, idempotencyKey?: string) => {
    const headers = getAuthHeaders();
    if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
    return request<ForkSessionResponse>(`/api/sessions/${sessionId}/fork`, {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
    });
  },

  sendMessage: (sessionId: string, message: string, variables?: Record<string, string>, attachments?: { url: string; type: string; file_name?: string; content_type?: string; category?: string; container?: string; blob_name?: string }[]) =>
    request<void>(`/api/sessions/${sessionId}/messages`, {
      method: 'POST',
      body: JSON.stringify({ message, variables, attachments }),
    }),

  sendMessageStream: (
    sessionId: string,
    message: string,
    variables: Record<string, string> | undefined,
    attachments: { url: string; type: string; file_name?: string; content_type?: string; category?: string; container?: string; blob_name?: string }[] | undefined,
    onEvent: (event: SseEvent) => void,
    onError?: (err: unknown) => void,
    onClose?: () => void,
  ): AbortController => {
    const url = `${BASE}/api/sessions/messages/stream?agent-session-id=${encodeURIComponent(sessionId)}`;
    return openSessionStream('POST', url, onEvent, onError, onClose, JSON.stringify({ message, variables, attachments }));
  },

  approve: (sessionId: string, callId: string, decision: 'APPROVE' | 'DENY') =>
    request<void>(`/api/sessions/${sessionId}/approve`, { method: 'POST', body: JSON.stringify({ call_id: callId, decision }) }),

  cancel: (sessionId: string) =>
    request<void>(`/api/sessions/${sessionId}/cancel`, { method: 'POST' }),

  close: (sessionId: string) =>
    request<void>(`/api/sessions/${sessionId}`, { method: 'DELETE' }),

  history: (sessionId: string) =>
    request<{ messages: HistoryMessage[]; artifacts?: SessionArtifact[] }>(`/api/sessions/${sessionId}/history`, {
      signal: AbortSignal.timeout(HISTORY_TIMEOUT_MS),
    }),

  listChatSessions: (offset = 0, limit = 50, sources?: string[], agentIds?: string[]) => {
    const qs = [`offset=${offset}`, `limit=${limit}`];
    if (sources && sources.length > 0) qs.push(`sources=${sources.join(',')}`);
    if (agentIds && agentIds.length > 0) qs.push(`agent_ids=${agentIds.join(',')}`);
    return request<{ sessions: ChatSessionSummary[]; total: number }>(`/api/chat/sessions?${qs.join('&')}`);
  },

  getSession: (sessionId: string) =>
    request<ChatSessionSummary>(`/api/chat/sessions/${sessionId}`),

  deleteChatSession: (sessionId: string) =>
    request<{ deleted: boolean }>(`/api/chat/sessions/${sessionId}`, { method: 'DELETE' }),

  batchDeleteChatSessions: (sessionIds: string[]) =>
    request<{ deleted: number }>('/api/chat/sessions/batch-delete', {
      method: 'POST',
      body: JSON.stringify({ session_ids: sessionIds }),
    }),

  renameChatSession: (sessionId: string, title: string) =>
    request<{ updated: boolean }>(`/api/chat/sessions/${sessionId}`, {
      method: 'PUT',
      body: JSON.stringify({ title }),
    }),

  updateSessionNotify: (sessionId: string, enabled: boolean) =>
    request<{ updated: boolean; notify_target_configured?: boolean }>(`/api/chat/sessions/${sessionId}`, {
      method: 'PUT',
      body: JSON.stringify({ notify_on_complete: enabled }),
    }),

  submitFeedback: (sessionId: string, feedback: SessionFeedback) =>
    request<{ id: string; created: boolean }>(`/api/chat/sessions/${sessionId}/feedback`, {
      method: 'POST',
      body: JSON.stringify(feedback),
    }),

  loadTools: (sessionId: string, tools: ToolRef[]) =>
    request<LoadToolsResponse>(`/api/sessions/${sessionId}/tools`, {
      method: 'POST',
      body: JSON.stringify({ tools }),
    }),

  loadSkills: (sessionId: string, skillIds: string[], sdkPlanDigest?: string) =>
    request<LoadSkillsResponse>(`/api/sessions/${sessionId}/skills`, {
      method: 'POST',
      body: JSON.stringify({ skill_ids: skillIds, sdk_plan_digest: sdkPlanDigest }),
    }),

  loadSubAgents: (sessionId: string, agentIds: string[]) =>
    request<LoadSubAgentsResponse>(`/api/sessions/${sessionId}/subagents`, {
      method: 'POST',
      body: JSON.stringify({ agent_ids: agentIds }),
    }),

  getInfo: (sessionId: string) =>
    request<SessionInfo>(`/api/sessions/${sessionId}`),

  status: (sessionId: string) =>
    request<SessionStatusResponse>(`/api/sessions/${sessionId}/status`, {
      signal: AbortSignal.timeout(STATUS_TIMEOUT_MS),
    }),

  connectSSE: (
    sessionId: string,
    onEvent: (event: SseEvent) => void,
    onError?: (err: unknown) => void,
    onClose?: () => void,
  ): AbortController => {
    const url = `${BASE}/api/sessions/events?agent-session-id=${encodeURIComponent(sessionId)}`;
    return openSessionStream('PUT', url, onEvent, onError, onClose);
  },
};
