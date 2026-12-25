import { ApiRequestError, getAuthHeaders } from './client';

export type ToolApprovalMode = 'AUTO' | 'REQUIRE_APPROVAL';
export type ApprovalWaitTimeoutAction = 'TERMINATE_TIMEOUT' | 'REJECT_AND_CONTINUE';
export type ApprovalHostType = 'AGENT_RUN' | 'SESSION';
export type ToolApprovalStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED' | 'CANCELLED';
export type ToolExecutionState = 'NOT_STARTED' | 'EXECUTING' | 'EXECUTED' | 'SKIPPED' | 'EXECUTION_UNKNOWN';
export type ApprovalDecisionAction = 'APPROVE' | 'REJECT';

export interface PendingApprovalView {
  approval_id: string;
  host_type: ApprovalHostType;
  host_id: string;
  call_id: string;
  tool_name: string;
  tool_source_type: string;
  tool_display_source?: string | null;
  canonical_args_json: string;
  args_sha256: string;
  approval_page_url: string;
  auth_url?: string | null;
  business_guide_url?: string | null;
  wait_expires_at?: string | null;
  created_at: string;
}

export interface ToolApprovalView {
  approval_id: string;
  host_type: ApprovalHostType;
  host_id: string;
  run_id?: string | null;
  session_id?: string | null;
  a2a_task_id?: string | null;
  agent_id?: string | null;
  initiator_user_id: string;
  expected_approver_id: string;
  call_id: string;
  tool_name: string;
  tool_source_type: string;
  tool_namespace?: string | null;
  tool_display_source?: string | null;
  canonical_args_json: string;
  args_sha256: string;
  status: ToolApprovalStatus;
  execution_state: ToolExecutionState;
  decided_by?: string | null;
  decided_channel?: string | null;
  decided_key_id?: string | null;
  decision_reason?: string | null;
  decision_external_ref?: string | null;
  business_guide_url?: string | null;
  approval_page_url: string;
  wait_expires_at?: string | null;
  waiting_seconds?: number | null;
  can_decide?: boolean | null;
  sandbox_ephemeral_notice?: string | null;
  decided_at?: string | null;
  created_at: string;
  updated_at: string;
}

export interface ListApprovalsParams {
  status?: ToolApprovalStatus;
  host_type?: ApprovalHostType;
  agent_id?: string;
  limit?: number;
  offset?: number;
}

export interface ListApprovalsResponse {
  approvals: ToolApprovalView[];
}

export interface PreviewApprovalRequest {
  token?: string;
}

export interface ApprovalDecisionRequest {
  decision: ApprovalDecisionAction;
  reason?: string;
  external_ref?: string;
  token?: string;
  expected_args_sha256?: string;
}

export interface ApprovalDecisionResponse {
  approval_id: string;
  status: ToolApprovalStatus;
  execution_state: ToolExecutionState;
  decided_at?: string | null;
  decision_external_ref?: string | null;
}

export interface IssueAuthUrlRequest {
  rotate?: boolean;
  token_ttl_seconds?: number;
}

export interface IssueAuthUrlResponse {
  auth_url: string;
  approval_page_url: string;
  token_id: string;
  token_expires_at: string;
  wait_expires_at?: string | null;
}

async function parseApprovalError(res: Response): Promise<ApiRequestError> {
  try {
    const body = await res.json();
    const message = body && typeof body.message === 'string' && body.message
      ? body.message
      : `${res.status} ${res.statusText}`;
    const errorCode = body?.errorCode ?? body?.error_code;
    return new ApiRequestError(message, res.status, typeof errorCode === 'string' ? errorCode : undefined);
  } catch {
    return new ApiRequestError(`${res.status} ${res.statusText}`, res.status);
  }
}

async function approvalRequest<T>(url: string, options?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    headers: getAuthHeaders(),
    ...options,
  });
  if (!res.ok) throw await parseApprovalError(res);
  const text = await res.text();
  return text ? JSON.parse(text) : (undefined as T);
}

export const approvalsApi = {
  list: (params?: ListApprovalsParams) => {
    const query = new URLSearchParams();
    if (params?.status) query.set('status', params.status);
    if (params?.host_type) query.set('host_type', params.host_type);
    if (params?.agent_id) query.set('agent_id', params.agent_id);
    if (params?.limit != null) query.set('limit', String(params.limit));
    if (params?.offset != null) query.set('offset', String(params.offset));
    const qs = query.toString();
    return approvalRequest<ListApprovalsResponse>(`/api/approvals${qs ? `?${qs}` : ''}`);
  },

  get: (approvalId: string) =>
    approvalRequest<ToolApprovalView>(`/api/approvals/${encodeURIComponent(approvalId)}`),

  preview: (approvalId: string, body?: PreviewApprovalRequest) =>
    approvalRequest<ToolApprovalView>(`/api/approvals/${encodeURIComponent(approvalId)}/preview`, {
      method: 'POST',
      body: JSON.stringify(body?.token ? { token: body.token } : {}),
    }),

  decide: (approvalId: string, body: ApprovalDecisionRequest) =>
    approvalRequest<ApprovalDecisionResponse>(`/api/approvals/${encodeURIComponent(approvalId)}/decision`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  issueAuthUrl: (approvalId: string, body?: IssueAuthUrlRequest) =>
    approvalRequest<IssueAuthUrlResponse>(`/api/approvals/${encodeURIComponent(approvalId)}/auth-url`, {
      method: 'POST',
      body: JSON.stringify(body ?? {}),
    }),

  listByRun: (runId: string) =>
    approvalRequest<ListApprovalsResponse>(`/api/runs/${encodeURIComponent(runId)}/approvals`),

  listBySession: (sessionId: string) =>
    approvalRequest<ListApprovalsResponse>(`/api/sessions/${encodeURIComponent(sessionId)}/approvals`),
};
