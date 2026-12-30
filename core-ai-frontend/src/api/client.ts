import type { QualityReport } from './quality';
import type { ApprovalWaitTimeoutAction, PendingApprovalView, ToolApprovalMode } from './approvals';

const BASE = '';

export function getAuthHeaders(): Record<string, string> {
  // Accept: application/json makes the server return a structured {message} error body
  // instead of an HTML error page, so failures below can surface the real reason.
  const headers: Record<string, string> = { 'Content-Type': 'application/json', 'Accept': 'application/json' };
  const apiKey = localStorage.getItem('apiKey');
  if (apiKey) headers['Authorization'] = `Bearer ${apiKey}`;
  return headers;
}

export class ApiRequestError extends Error {
  readonly status: number;
  readonly errorCode?: string;
  readonly qualityReport?: QualityReport;

  constructor(message: string, status: number, errorCode?: string, qualityReport?: QualityReport) {
    super(message);
    this.name = 'ApiRequestError';
    this.status = status;
    this.errorCode = errorCode;
    this.qualityReport = qualityReport;
  }
}

async function apiError(res: Response): Promise<ApiRequestError> {
  try {
    const body = await res.json();
    const message = body && typeof body.message === 'string' && body.message
      ? body.message
      : `${res.status} ${res.statusText}`;
    const errorCode = body?.errorCode ?? body?.error_code;
    return new ApiRequestError(message, res.status, typeof errorCode === 'string' ? errorCode : undefined, body?.quality_report);
  } catch {
    // response wasn't JSON (e.g. proxy/gateway error page) — fall through to the generic message
  }
  return new ApiRequestError(`${res.status} ${res.statusText}`, res.status);
}

export async function request<T>(url: string, options?: RequestInit): Promise<T> {
  const res = await fetch(`${BASE}${url}`, {
    headers: getAuthHeaders(),
    ...options,
  });
  if (res.status === 401) {
    // Don't redirect to login in CLI mode (apiKey = 'local')
    const apiKey = localStorage.getItem('apiKey');
    if (apiKey !== 'local') {
      localStorage.removeItem('apiKey');
      localStorage.removeItem('user');
      window.location.href = '/login';
    }
    throw new Error('Unauthorized');
  }
  if (!res.ok) throw await apiError(res);
  const text = await res.text();
  return text ? JSON.parse(text) : (undefined as T);
}

export interface LoginResponse {
  api_key: string;
  user_id: string;
  name: string;
  role?: string;
  permissions?: string[];
}

export interface UserProfile {
  user_id: string;
  name: string;
  role?: string;
  permissions?: string[];
  trace_scope?: string;
}

export interface RoleConfig {
  roles: Record<string, string[]>;
  catalog?: string[];
  trace_scopes?: Record<string, string>;
}

export const authApi = {
  login: (email: string, password: string) =>
    request<LoginResponse>('/api/auth/login', { method: 'POST', body: JSON.stringify({ email, password }) }),
  register: (email: string, password: string, name?: string) =>
    request<{ api_key: string; user_id: string }>('/api/auth/register', { method: 'POST', body: JSON.stringify({ email, password, name }) }),
  logout: () =>
    requestWithAuth<void>('/api/auth/logout', { method: 'POST' }),
  me: () =>
    requestWithAuth<UserProfile>('/api/auth/me'),
};

export interface ApiKeyInfo {
  api_key: string;
  created_at: string;
}

export interface GenerateApiKeyResponse {
  api_key: string;
}

export const userApi = {
  getApiKey: () =>
    requestWithAuth<ApiKeyInfo>('/api/user/api-key'),
  generateApiKey: () =>
    requestWithAuth<GenerateApiKeyResponse>('/api/user/api-key', { method: 'POST' }),
  changePassword: (currentPassword: string, newPassword: string) =>
    requestWithAuth<void>('/api/user/change-password',
      { method: 'POST', body: JSON.stringify({ current_password: currentPassword, new_password: newPassword }) }),
};

export const rbacApi = {
  listRoles: () =>
    requestWithAuth<RoleConfig>('/api/admin/rbac/roles'),
  updateRoles: (roles: Record<string, string[]>, traceScopes?: Record<string, string>) =>
    requestWithAuth<void>('/api/admin/rbac/roles', {
      method: 'PUT',
      body: JSON.stringify(traceScopes ? { roles, trace_scopes: traceScopes } : { roles }),
    }),
};

export interface UserStatus {
  email?: string;
  user_id?: string;
  user_type?: string;
  external_id?: string;
  name: string;
  role: string;
  status: string;
  created_at: string;
  has_api_key: boolean;
  api_key_created_at: string;
  api_key: string;
  owner_id?: string;
  owner_name?: string;
  created_by?: string;
  permissions?: { resource_type: string; resource_id: string }[];
  cost_quota_usd?: number;
  cost_usd_at_reset?: number;
  input_token_quota?: number;
  output_token_quota?: number;
  quota_consumed_input_tokens?: number;
  quota_consumed_output_tokens?: number;
  outbound_caller_headers?: { header_name: string; value_source: string }[];
}

export interface TraceAccount {
  userId: string;
  name?: string;
  email?: string;
  role?: string;
  userType?: string;
  status?: string;
}

export interface ListUsersResponse {
  users: UserStatus[];
}

export interface NotificationChannel {
  channel_id: string;
  channel_type: string;
  shared?: boolean;
}

export interface NotificationTarget {
  channel_id: string;
  channel_type: string;
  recipient: string;
  shared?: boolean;
}

export interface NotificationSettings {
  channel_id?: string;
  recipient?: string;
  min_minutes?: number;
  channels: NotificationChannel[];
  // addresses the platform has seen this user write from (picking one beats typing an openid)
  targets?: NotificationTarget[];
}

export interface GenerateApiKeyForUserResponse {
  api_key: string;
}

async function requestWithAuth<T>(url: string, options?: RequestInit): Promise<T> {
  const res = await fetch(`${BASE}${url}`, { headers: getAuthHeaders(), ...options });
  if (res.status === 401) {
    const apiKeyStored = localStorage.getItem('apiKey');
    if (apiKeyStored !== 'local') {
      localStorage.removeItem('apiKey');
      localStorage.removeItem('user');
      window.location.href = '/login';
    }
    throw new Error('Unauthorized');
  }
  if (!res.ok) throw await apiError(res);
  const text = await res.text();
  return text ? JSON.parse(text) : (undefined as T);
}

export interface BackgroundTask {
  id: string;
  type: string;
  status: 'PENDING' | 'RUNNING' | 'SUCCESS' | 'FAILED' | null;
  status_text?: string;
  claimed_by?: string;
  started_at?: string;
  completed_at?: string;
  retry_count?: number;
  logs?: string[];
}

export const adminApi = {
  listUsers: () =>
    requestWithAuth<ListUsersResponse>('/api/auth/users'),
  updateUserConfig: (userId: string, config: {
    permissions?: { resource_type: string; resource_id: string }[];
    cost_quota_usd?: number;
    input_token_quota?: number;
    output_token_quota?: number;
    metadata?: Record<string, string>;
    outbound_caller_headers?: { header_name: string; value_source: string }[];
  }) =>
    requestWithAuth<void>(`/api/auth/users/${encodeURIComponent(userId)}/config`,
      { method: 'PUT', body: JSON.stringify(config) }),
  resetUserQuota: (userId: string) =>
    requestWithAuth<void>(`/api/auth/users/${encodeURIComponent(userId)}/quota/reset`,
      { method: 'POST' }),
  updateUserStatus: (email: string, status: string) =>
    requestWithAuth<void>('/api/auth/users/update-status', { method: 'POST', body: JSON.stringify({ email, status }) }),
  deleteUser: (email: string) =>
    requestWithAuth<void>('/api/auth/users/delete', { method: 'POST', body: JSON.stringify({ email }) }),
  generateApiKeyForUser: (email: string) =>
    requestWithAuth<GenerateApiKeyForUserResponse>('/api/auth/users/generate-api-key',
      { method: 'POST', body: JSON.stringify({ email }) }),
  revokeApiKey: (email: string) =>
    requestWithAuth<void>('/api/auth/users/revoke-api-key',
      { method: 'POST', body: JSON.stringify({ email }) }),
  updateUserRole: (email: string, role: string) =>
    requestWithAuth<void>('/api/auth/users/update-role',
      { method: 'POST', body: JSON.stringify({ email, role }) }),
  resetUserPassword: (email: string, password: string) =>
    requestWithAuth<void>('/api/auth/users/reset-password',
      { method: 'POST', body: JSON.stringify({ email, password }) }),
  listTasks: (type?: string, limit?: number) =>
    requestWithAuth<{ tasks: BackgroundTask[] }>(`/api/admin/tasks?${new URLSearchParams({ ...(type ? { type } : {}), limit: String(limit ?? 20) })}`),
  retryTask: (taskId: string) =>
    requestWithAuth<{ retry_accepted: boolean; task_id: string }>(`/api/admin/tasks/${encodeURIComponent(taskId)}/retry`, { method: 'PUT' }),
  triggerTask: (type: string, date: string) =>
    requestWithAuth<{ task_accepted: boolean; task_id: string }>('/api/admin/tasks',
      { method: 'POST', body: JSON.stringify({ type, date }) }),
};

export interface AdminApiUser {
  user_id: string;
  name: string;
  status: string;
  key_prefix?: string;
  created_at?: string;
  last_used_at?: string;
  owner_id?: string;
  owner_name?: string;
  created_by?: string;
}

export interface ListApiUsersResponse {
  users: AdminApiUser[];
}

export interface CreateApiUserResponse {
  user_id: string;
  api_key?: string;
  status: string;
}

export const apiUsersAdminApi = {
  create: (name: string) =>
    requestWithAuth<CreateApiUserResponse>('/api/admin/api-users',
      { method: 'POST', body: JSON.stringify({ name }) }),
  list: () =>
    requestWithAuth<ListApiUsersResponse>('/api/admin/api-users'),
  rotateKey: (id: string) =>
    requestWithAuth<CreateApiUserResponse>(`/api/admin/api-users/${encodeURIComponent(id)}/rotate-key`,
      { method: 'POST' }),
  updateStatus: (id: string, status: string) =>
    requestWithAuth<void>(`/api/admin/api-users/${encodeURIComponent(id)}/update-status`,
      { method: 'POST', body: JSON.stringify({ status }) }),
};

export interface Trace {
  id: string;
  traceId: string;
  name: string;
  type?: string;     // agent | llm_call | external
  source?: string;   // chat | test | api | a2a | scheduled | workflow | llm_test | llm_api | gateway | external
  agentName?: string;
  model?: string;
  // model name the serving side reported, e.g. the upstream model an alias maps to, or the gateway model that answered after a failover
  resolvedModel?: string;
  // gateway provider that served the call; providerName is only set when the server could resolve it
  providerId?: string;
  providerName?: string;
  sessionId: string;
  // true when the server derived the session id itself (the client sent none)
  sessionIdDerived?: boolean;
  // server-side agent run behind this trace (api / scheduled / webhook / workflow / manual trigger)
  agentRunId?: string;
  agentRunStatus?: string;
  userId: string;
  account?: TraceAccount;
  status: 'RUNNING' | 'COMPLETED' | 'CANCELLED' | 'ERROR';
  errorMessage?: string;
  // input/output are omitted in list responses; the server sends a short preview instead
  input?: string;
  output?: string;
  preview?: string;
  metadata: Record<string, string>;
  inputTokens: number;
  outputTokens: number;
  totalTokens: number;
  cachedTokens?: number;
  costUsd?: number;
  durationMs: number;
  startedAt: string;
  completedAt: string;
  createdAt: string;
}

export interface Span {
  id: string;
  traceId: string;
  userId?: string;
  spanId: string;
  parentSpanId: string | null;
  name: string;
  type: 'LLM' | 'AGENT' | 'TOOL' | 'FLOW' | 'GROUP';
  model: string;
  // model name the serving side reported, e.g. the upstream model an alias maps to, or the gateway model that answered after a failover
  resolvedModel?: string;
  // gateway provider that served the call; providerName is only set when the server could resolve it
  providerId?: string;
  providerName?: string;
  // The list endpoint returns metadata only; full payloads come from the per-span detail endpoint.
  input?: string | null;
  output?: string | null;
  inputTokens: number;
  outputTokens: number;
  cachedTokens?: number;
  costUsd?: number;
  durationMs: number;
  status: 'OK' | 'WARNING' | 'CANCELLED' | 'ERROR';
  errorMessage?: string;
  attributes?: Record<string, string>;
  startedAt: string;
  completedAt: string;
}

// One input asset a generation ran with: a reference image/video, the inpaint mask, or the video an edit
// continued from. `kind` says how it is reached — media (an earlier generation here), url, or inline.
export interface MediaJobInput {
  kind?: string;
  name?: string;
  role?: string;
  modality?: string;
  jobId?: string;
  fileId?: string;
  contentType?: string;
  url?: string;
}

export interface MediaJob {
  id: string;
  userId?: string;
  userName?: string;
  providerId?: string;
  requestedModel?: string;
  resolvedModel?: string;
  prompt?: string;
  inputs?: MediaJobInput[];
  requestedSize?: string;
  requestedQuality?: string;
  requestedCount?: number;
  outputFormat?: string;
  outputCompression?: number;
  background?: string;
  mediaType?: string;
  state?: string;
  requestedSeconds?: number;
  mediaUnits?: number;
  mediaUnitType?: string;
  creditsConsumed?: number;
  costUsd?: number;
  costSource?: string;
  pricingModelId?: string;
  progress?: number;
  error?: string;
  fileId?: string;
  fileName?: string;
  contentType?: string;
  artifactState?: 'pending' | 'storing' | 'stored' | 'expired' | 'failed';
  artifactError?: string;
  artifactSize?: number;
  posterFileId?: string;
  posterUrl?: string;
  durationSeconds?: number;
  playable?: boolean;
  contentUrl?: string;
  createdAt?: string;
  completedAt?: string;
}

export interface ImageCompareModel {
  modelId: string;
  upstreamModel?: string;
  providerName?: string;
  imagePricePerImage?: number;
  hint?: string;
}

export interface ImageCompareRun {
  jobId: string;
  fileId?: string;
  fileName?: string;
  contentType?: string;
  model?: string;
  resolvedModel?: string;
  costUsd?: number;
  costSource?: string;
  mediaUnits?: number;
  mediaUnitType?: string;
  durationMs?: number;
}

export interface ImageEditModel {
  modelId: string;
  displayName?: string;
  providerName?: string;
  maskSupported: boolean;
  maskFallback?: string | null;
}

export interface ImageEditModelListResponse {
  defaultModelId?: string | null;
  models: ImageEditModel[];
}

export interface ImageEditRequest {
  sourceFileId?: string;
  sourceShareToken?: string;
  sourceUrl?: string;
  prompt: string;
  mask: string;
  model?: string;
  size?: string;
  sessionId?: string;
  maskFallback?: string;
}

export interface ImageEditResponse {
  mediaJobId?: string;
  fileId?: string;
  url?: string;
  mediaId?: string;
  model?: string;
  maskMode?: string;
  container?: string | null;
  blobName?: string | null;
  fileName?: string | null;
  notes?: string[];
  costUsd?: number | null;
  costSource?: string | null;
  elapsedMs?: number;
}

export interface TraceFilter {
  q?: string;           // smart search: IDs, user account, trace name, or agent name
  name?: string;        // advanced raw regex on name
  type?: string;        // agent | llm_call | external
  source?: string;      // chat | a2a | api | scheduled | workflow | gateway
  agentName?: string;
  model?: string;
  status?: string;
  sessionId?: string;
  userId?: string;
  range?: string;       // 15m | 1h | 24h | 7d | 30d (overrides startFrom/startTo when present)
  startFrom?: string;
  startTo?: string;
}

export interface TraceFacet {
  value: string;
  count: number;
}export interface TraceListResponse {
  traces: Trace[];
  // -1 when the server could not count this filter combination; UI falls back to prev/next paging
  total: number;
}

// Audit record of one hub tool execution (kind: mcp_tool | api_tool | agent) — executions made by
// remote clients directly, which never show up in Traces. Args/results are not stored: argsPreview
// is truncated to 512 chars, argsHash is the sha256 of the full arguments.
export interface HubCall {
  id: string;
  kind?: string;
  source?: string;      // cli | mcp | hub | unknown
  target?: string;      // server/tool or app/service/operation
  group?: string;       // owning mcp server / api app
  name?: string;
  refId?: string;       // caller credential or tool ref
  userId?: string;
  userType?: string;
  userName?: string;
  userEmail?: string;
  success?: boolean;    // undefined when the call never completed (interrupted run)
  isError?: boolean;
  statusCode?: number;
  durationMs?: number;
  outputBytes?: number;
  errorMessage?: string;
  argsHash?: string;
  argsPreview?: string;
  taskId?: string;
  contextId?: string;
  inputTokens?: number;
  outputTokens?: number;
  createdAt?: string;
}

export interface HubCallFilter {
  kind?: string;        // mcp_tool | api_tool | agent
  source?: string;      // cli | mcp | hub
  userId?: string;      // admin only; a non-admin caller is always scoped to its own calls
  state?: string;       // completed | failed | unknown
  range?: string;       // 1h | 24h | 7d | 30d | 90d (defaults to 7d on the server)
  startFrom?: string;
  startTo?: string;
}

export interface HubCallListResponse {
  calls: HubCall[];
  total: number;
}

export interface SessionSummary {
  session_id: string;
  // true when the server derived the session id itself (the client sent none)
  session_id_derived?: boolean;
  trace_count: number;
  total_tokens: number;
  total_cached_tokens?: number;
  total_cost_usd?: number;
  total_duration_ms: number;
  error_count: number;
  user_id: string;
  account?: TraceAccount;
  last_trace_at: string;
  first_trace_at: string;
  first_request?: string;
}

export interface PromptTemplate {
  id?: string;
  name: string;
  description: string;
  template: string;
  variables: string[];
  model: string;
  model_parameters: Record<string, string>;
  version: number;
  published_version: number | null;
  status: 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';
  tags: string[];
  created_by: string;
  created_at?: string;
  updated_at?: string;
}

export interface SystemPrompt {
  id: string;
  promptId: string;
  name: string;
  description: string;
  content: string;
  variables: string[];
  version: number;
  changelog: string;
  tags: string[];
  userId: string;
  createdAt: string;
}

export interface SystemPromptVersion {
  version: number;
  changelog: string;
  content: string;
  createdAt: string;
}

export interface SystemPromptTestResult {
  output: string;
  inputTokens: number;
  outputTokens: number;
  resolvedPrompt: string;
}

export interface ToolRef {
  id: string;
  type?: string;
  source?: string;
  approval_mode?: ToolApprovalMode | null;
  approval_wait_timeout_seconds?: number | null;
  approval_token_ttl_seconds?: number | null;
  on_wait_timeout?: ApprovalWaitTimeoutAction | null;
  require_approval_tool_names?: string[] | null;
  approval_guide_url?: string | null;
}

export interface SandboxConfig {
  enabled?: boolean;
  image?: string;
  memory_limit_mb?: number;
  cpu_limit_millicores?: number;
  timeout_seconds?: number;
  network_enabled?: boolean;
  git_repo_url?: string;
  git_branch?: string;
  tmp_size_limit?: string;
  max_async_tasks?: number;
  env_vars?: Record<string, string>;
  workspace_enabled?: boolean;
  workspace_size_gb?: number;
  workspace_profile?: string;
  workspace_bootstrap_script?: string;
  workspace_start_script?: string;
  workspace_idle_sleep_minutes?: number;
}

export interface AgentQualityReceipt {
  run_id?: string;
  policy_revision?: number;
  definition_revision?: number;
  execution_candidate_hash?: string;
  metadata_hash?: string;
  gate_result?: string;
  exempted?: boolean;
  exemption_reason?: string;
  rule_result_digest?: string;
  route_fingerprint?: string;
  warn_count?: number;
  published_at?: string;
}

export interface AgentReferenceIssue {
  ref_type: string;
  ref_id: string;
  ref_name?: string | null;
  state: 'BROKEN' | 'UNVERIFIED' | string;
  reason?: string | null;
  sources?: string[];
  in_draft?: boolean;
  in_published?: boolean;
  message?: string | null;
}

export interface AgentQualityStatus {
  state: 'NONE' | 'PASSED' | 'FAILED' | 'UNAVAILABLE' | 'UNKNOWN' | string;
  run_id?: string | null;
  mode?: string | null;
  gate_result?: string | null;
  block_fail_count?: number | null;
  incomplete_count?: number | null;
  warn_count?: number | null;
  exempted?: boolean | null;
  checked_at?: string | null;
  definition_revision?: number | null;
  current_revision?: number | null;
  policy_revision?: number | null;
  policy_changed?: boolean | null;
  content_changed?: boolean | null;
  message?: string | null;
}

export interface AgentHealth {
  status: 'OK' | 'ATTENTION' | 'UNKNOWN' | string;
  needs_attention?: boolean;
  reference_issues?: AgentReferenceIssue[];
  quality?: AgentQualityStatus | null;
}

export interface AgentDefinition {
  id: string;
  name: string;
  description: string;
  display_name?: string | null;
  system_prompt: string;
  system_prompt_id: string;
  model: string;
  multi_modal_model?: string;
  prefer_caption_path?: boolean;
  temperature: number;
  thinking_effort?: string | null;
  max_turns: number;
  timeout_seconds: number;
  tools: ToolRef[];
  input_template: string;
  variables: Record<string, string>;
  system_default: boolean;
  type: string;
  response_schema: unknown;
  response_schema_strict?: boolean | null;
  outcome_guard?: AgentOutcomeGuardConfig | null;
  budget_config?: AgentBudgetConfig | null;
  doom_loop_config?: AgentDoomLoopConfig | null;
  decide_fail_closed?: boolean | null;
  created_by: string;
  status: string;
  definition_revision?: number;
  has_unpublished_changes?: boolean;
  published_definition_revision?: number | null;
  unpublished_fields?: string[] | null;
  published_name?: string | null;
  published_description?: string | null;
  published_display_name?: string | null;
  quality?: AgentQualityReceipt | null;
  health?: AgentHealth | null;
  published_at: string;
  created_at: string;
  updated_at: string;
  updated_by?: string;
  subagent_ids?: string[];
  skill_ids?: string[];
  sub_agents?: { id: string; name: string }[];
  skills?: { id: string; name: string }[];
  sandbox_config?: SandboxConfig;
  dataset_config?: AgentDatasetConfig[];
  knowledge_config?: AgentKnowledgeConfig[];
  enable_memory?: boolean;
  favorite?: boolean;
}

export interface AgentKnowledgeConfig {
  knowledge_base_id: string;
  allow_propose?: boolean;
}

export interface AgentSkillRef {
  id?: string;
  qualified_name?: string;
  name?: string;
}

export interface AgentSubAgentRef {
  id?: string;
  name?: string;
}

export interface AgentExportView {
  format?: string;
  exported_at?: string;
  name: string;
  description?: string;
  display_name?: string | null;
  type?: string;
  system_prompt?: string;
  model?: string;
  multi_modal_model?: string;
  prefer_caption_path?: boolean;
  temperature?: number;
  thinking_effort?: string;
  max_turns?: number;
  timeout_seconds?: number;
  tools?: ToolRef[];
  skills?: AgentSkillRef[];
  subagents?: AgentSubAgentRef[];
  skill_ids?: string[];
  subagent_ids?: string[];
  input_template?: string;
  variables?: Record<string, string>;
  response_schema?: string;
  enable_memory?: boolean;
}

export interface AgentImportConfig {
  name: string;
  description?: string;
  display_name?: string | null;
  type?: string;
  system_prompt?: string;
  model?: string;
  multi_modal_model?: string;
  prefer_caption_path?: boolean;
  temperature?: number;
  thinking_effort?: string;
  max_turns?: number;
  timeout_seconds?: number;
  tools?: ToolRef[];
  skill_ids?: string[];
  subagent_ids?: string[];
  input_template?: string;
  variables?: Record<string, string>;
  response_schema?: string;
  enable_memory?: boolean;
}

export interface AgentUnresolvedReference {
  ref_type: string;
  ref_id?: string;
  ref_name?: string;
  message: string;
}

export interface AgentImportResponse {
  agent?: AgentDefinition;
  config: AgentImportConfig;
  unresolved_references: AgentUnresolvedReference[];
}

export interface AgentMemoryView {
  id: string;
  agent_id: string;
  type: string;
  layer: string;
  content: string;
  source_trace_ids: string[];
  created_at: string;
  updated_at: string;
}

export interface ListAgentMemoriesResponse {
  memories: AgentMemoryView[];
}

export interface AgentDatasetConfig {
  dataset_id: string;
  permission: 'READ' | 'WRITE' | 'FULL';
  is_output?: boolean;
}

export interface ListAgentsResponse {
  agents: AgentDefinition[];
  total: number;
  page?: number;
  limit?: number;
}

export interface WorkflowAgentOption {
  id: string;
  name: string;
  type: 'AGENT' | 'LLM_CALL';
  status: 'DRAFT' | 'PUBLISHED';
  ownership: 'MINE' | 'SHARED' | 'SYSTEM';
  updated_at?: string;
}

export interface ListWorkflowAgentOptionsResponse {
  items: WorkflowAgentOption[];
  selected?: WorkflowAgentOption;
  total: number;
  page: number;
  limit: number;
}

export interface TriggerRunResponse {
  run_id: string;
}

export interface LLMCallResponse {
  output: string;
  token_usage: Record<string, number>;
}

export interface ExperimentRun {
  id: string;
  agent_id: string;
  session_id: string;
  run_id: string;
  enabled: boolean;
  enabled_layers: string[];
  ranking_strategy: string;
  top_k: number;
  injection_probability: number;
  injection_mode: string;
  injection_decision: boolean;
  injected_memory_ids: string[];
  injected_memory_count: number;
  layer_breakdown: Record<string, number>;
  prompt_tokens: number;
  outcome: string;
  user_rating: number;
  created_at: string;
  updated_at: string;
}

export interface ListExperimentRunsResponse {
  runs: ExperimentRun[];
  total: number;
}

export interface ExperimentConfigItem {
  id: string;
  agent_id: string;
  enabled: boolean;
  enabled_layers: string[];
  ranking_strategy: string;
  top_k: number;
  injection_probability: number;
}

export interface ListExperimentConfigsResponse {
  configs: ExperimentConfigItem[];
  total: number;
}

export interface ReplayUsage {
  input_tokens?: number;
  output_tokens?: number;
  cached_tokens?: number;
  cost_usd?: number;
  duration_ms?: number;
}

export interface ReplaySample {
  index: number;
  status: string;
  output?: string;
  input_tokens?: number;
  output_tokens?: number;
  cost_usd?: number;
  duration_ms?: number;
  error_message?: string;
  replay_trace_id?: string;
}

export interface ReplayRunSummary {
  id: string;
  label?: string;
  status?: string;
  sample_count?: number;
  created_at?: string;
}

export interface ReplayExperiment {
  id: string;
  user_id?: string;
  origin?: 'SPAN' | 'BLANK';
  trace_id?: string;
  span_id?: string;
  agent_id?: string;
  agent_name?: string;
  session_id?: string;
  trace_source?: string;
  span_name?: string;
  original_model?: string;
  original_input?: string;
  original_output?: string;
  original_params?: string;
  original_usage?: ReplayUsage;
  trace_snapshot?: string;
  draft_request?: string;
  note?: string;
  run_count?: number;
  runs?: ReplayRunSummary[];
  created_at?: string;
  updated_at?: string;
}

export interface ReplayExperimentListItem {
  id: string;
  origin?: 'SPAN' | 'BLANK';
  span_name?: string;
  agent_id?: string;
  agent_name?: string;
  original_model?: string;
  run_count?: number;
  created_at?: string;
}

export interface ListReplayExperimentsResponse {
  experiments: ReplayExperimentListItem[];
  total: number;
}

export interface ReplayRun {
  id: string;
  experiment_id?: string;
  label?: string;
  request?: string;
  model?: string;
  temperature?: number;
  reasoning_effort?: string;
  sample_count?: number;
  samples?: ReplaySample[];
  status?: string;
  created_at?: string;
  completed_at?: string;
}

export interface CreateReplayRunResponse {
  run_id: string;
  status: string;
}

export interface AgentMemoryExperimentConfig {
  id: string;
  agent_id: string;
  enabled: boolean;
  injection_probability: number;
  enabled_layers: string[];
  top_k: number;
  ranking_strategy: string;
  injection_mode: string;
}

export interface ConvertJavaToSchemaResponse {
  schema: string | null;
  error: string | null;
}

export interface AgentOutcomeProbeConfig {
  name: string;
  type: 'noul' | 'choice' | 'score' | string;
  instructions?: string | null;
  criteria?: Record<string, string> | null;
  levels?: string[] | null;
  fail_when?: string | null;
  fail_threshold?: number | null;
  gray_zone_low?: number | null;
  remediation_hint?: string | null;
}

export interface AgentOutcomeGuardConfig {
  enabled?: boolean | null;
  rubric?: string | null;
  rubric_ref?: string | null;
  probes?: AgentOutcomeProbeConfig[] | null;
  grader_mode?: string | null;
  gray_zone_low?: number | null;
  gray_zone_high?: number | null;
  llm_grader_model?: string | null;
  max_iterations?: number | null;
  on_grader_error?: string | null;
  escalation_trigger_json_paths?: string[] | null;
  required_evidence_tools?: string[] | null;
  tool_evidence_max_chars?: number | null;
  evidence_include_tools?: string[] | null;
  evidence_exclude_tools?: string[] | null;
}

export interface AgentBudgetConfig {
  max_tokens?: number | null;
  max_output_tokens?: number | null;
  max_cost_usd?: number | null;
  max_time_seconds?: number | null;
}

export interface AgentDoomLoopConfig {
  enabled?: boolean | null;
  window_size?: number | null;
  threshold?: number | null;
}

export interface OutcomeEvaluation {
  status?: 'SATISFIED' | 'NEEDS_REVISION' | 'MAX_ITERATIONS_REACHED' | 'GRADER_ERROR' | string | null;
  schema_valid?: boolean | null;
  native_response_format_degraded?: boolean | null;
  evidence_truncated?: boolean | null;
  iterations_used?: number | null;
  grader_mode?: string | null;
  probe_scores?: Record<string, number> | null;
  failed_criteria?: string[] | null;
  grader_degraded?: boolean | null;
  error_message?: string | null;
}

export interface StageLatencies {
  queue_wait_ms?: number | null;
  mcp_ms?: number | null;
  decision_ms?: number | null;
  llm_ms?: number | null;
  outcome_grade_ms?: number | null;
  total_ms?: number | null;
}

export interface AgentRun {
  id: string;
  agent_id: string;
  user_id: string;
  triggered_by: string;
  status: string;
  input: string;
  output: string;
  error: string;
  error_stack?: string;
  token_usage: Record<string, number>;
  trace_id?: string;
  started_at: string;
  completed_at: string;
  outcome_evaluation?: OutcomeEvaluation | null;
  stage_latencies_ms?: StageLatencies | null;
  cost_usd?: number | null;
  budget_exhausted?: boolean | null;
}

export interface AgentRunDetail extends AgentRun {
  transcript: TranscriptEntry[];
  pending_approval?: PendingApprovalView | null;
}

export interface AgentCallResponse {
  status: string;
  output?: string | null;
  error?: string | null;
  token_usage?: Record<string, number> | null;
  trace_id?: string | null;
  outcome_evaluation?: OutcomeEvaluation | null;
  stage_latencies_ms?: StageLatencies | null;
  cost_usd?: number | null;
  budget_exhausted?: boolean | null;
  run_id?: string | null;
  pending_approval?: PendingApprovalView | null;
}

export interface TranscriptEntry {
  ts: string;
  role: string;
  content: string;
  name: string;
  args: string;
  status: string;
  result: string;
}

export interface ListRunsResponse {
  runs: AgentRun[];
  total: number;
}

export interface SkillSdkCapability {
    kind: string;
    path: string;
    raw: string;
    supported: boolean;
}

export interface SkillRuntimeRequirement {
    tool: string;
    satisfied_by: string[];
}

export interface SkillSdkPlanResponse {
    plan_digest: string;
    skills: {
        skill_id: string;
        qualified_name: string;
        content_digest: string;
        sdk_capabilities_version?: string;
        capabilities: SkillSdkCapability[];
    }[];
}

export type SkillTier = 'IMPORTED' | 'DOMAIN' | 'CORE' | 'ALWAYS_ON';

export interface SkillDefinition {
    id: string;
    namespace: string;
    name: string;
    qualified_name: string;
    description: string;
    source_type: 'UPLOAD' | 'REPO';
    tier?: SkillTier;
    allowed_tools: string[];
    ui_events?: string[];
    sdk_capabilities?: SkillSdkCapability[];
    sdk_capabilities_version?: string;
    runtime_requirements?: SkillRuntimeRequirement[];
    runtime_suggested_refs?: string[];
    metadata: Record<string, string>;
    version: string;
    digest?: string;
    last_sync_status?: string;
    last_rejected_commit_hash?: string;
    last_sync_error?: string;
    user_id: string;
    updated_by?: string;
    revision?: number;
    created_at: string;
    updated_at: string;
}

export interface SkillNamespace {
    name: string;
    description?: string;
    created_by: string;
    created_at: string;
}

export interface ListSkillNamespacesResponse {
    namespaces: SkillNamespace[];
}

export interface TransferSkillNamespaceRequest {
    target_namespace: string;
    reason?: string;
    create_alias?: boolean;
    expected_revision?: number;
}

export interface TransferSkillNamespaceResponse {
    skill: SkillDefinition;
    from_namespace: string;
    to_namespace: string;
    alias_created: boolean;
    warnings?: string[];
}

export interface MarketplaceRepoView {
    id: string;
    name: string;
    repo_url: string;
    description: string;
    icon_url: string;
    skill_count: number;
    featured: boolean;
    category: string;
    installed: boolean;
    created_at: string;
}

export interface MarketplaceListResponse {
    repos: MarketplaceRepoView[];
    uploaded_count: number;
}

export interface MarketplaceRepoDetailResponse {
    id: string;
    name: string;
    repo_url: string;
    description: string;
    icon_url: string;
    branch: string;
    skill_path: string;
    skill_count: number;
    category: string;
    installed: boolean;
    created_at: string;
    skills: SkillDefinition[];
}

export interface ListSkillsResponse {
  skills: SkillDefinition[];
  total: number;
}

export interface SkillDownloadResponse {
  name: string;
  namespace: string;
  content: string;
  resources: { path: string; content?: string; kind?: 'text' | 'blob'; size?: number }[];
}

export interface UpdateSkillRequest {
  description?: string;
  content?: string;
  allowed_tools?: string[];
  resources?: { path: string; content?: string; keep?: boolean }[];
}

export interface ToolRegistryView {
  id: string;
  name: string;
  description: string;
  type: string;
  category: string;
  config: Record<string, string>;
  raw_config?: string;
  enabled: boolean;
}

export interface ListToolsResponse {
  tools: ToolRegistryView[];
  total: number;
}

export interface ListToolCategoriesResponse {
  categories: string[];
}

export interface McpToolInfo {
  name: string;
  description: string;
  input_schema?: string;
  group?: string;
}

export interface McpServerToolsResponse {
  server_id: string;
  server_name: string;
  tools: McpToolInfo[];
}

export interface BuiltinGroupToolsResponse {
  group_id: string;
  group_name: string;
  tools: McpToolInfo[];
}

export type McpConnectionState =
  | 'NOT_CONNECTED'
  | 'CONNECTING'
  | 'CONNECTED'
  | 'DISCONNECTED'
  | 'RECONNECTING'
  | 'FAILED';

export interface McpServerStatusResponse {
  server_id: string;
  state: McpConnectionState;
  message?: string;
}

export interface TestMcpToolResponse {
  success: boolean;
  result: string;
  duration_ms: number;
}

export interface TestApiToolResponse {
  success: boolean;
  result: string;
  duration_ms: number;
}

export interface ApiAppView {
  name: string;
  base_url: string;
  version: string;
  description: string;
}

export interface ApiPayloadService {
  name: string;
  description: string;
  operations: ApiPayloadOperation[];
}

export interface ApiPayload {
  app: string;
  base_url: string;
  version: string;
  services: ApiPayloadService[];
  types: ApiPayloadType[];
}

export interface ListApiAppsResponse {
  apps: ApiAppView[];
}

export interface ApiServiceView {
  name: string;
  description: string;
  operation_count: number;
  operations: ApiOperationView[];
}

export interface ListApiAppServicesResponse {
  services: ApiServiceView[];
}

// Service API types
export interface OperationAdditionalView {
  name: string;
  description?: string;
  example?: string;
  enabled?: boolean;
  need_auth?: boolean;
  path_param_additional?: PathParamAdditionalView[];
}

export interface PathParamAdditionalView {
  name: string;
  description?: string;
  example?: string;
}

export interface ServiceAdditionalView {
  name: string;
  description?: string;
  enabled?: boolean;
  operation_additional?: OperationAdditionalView[];
}

export interface FieldAdditionalView {
  name: string;
  description?: string;
  example?: string;
}

export interface TypeAdditionalView {
  name: string;
  description?: string;
  field_additional?: FieldAdditionalView[];
}

export interface ServiceApiView {
  id: string;
  name: string;
  enabled: boolean;
  description: string;
  base_url: string;
  url: string;
  version: string;
  definition_format?: string;
  payload: string;
  service_additional: ServiceAdditionalView[];
  type_additional: TypeAdditionalView[];
  created_by: string;
  created_at: string;
  updated_by: string;
  updated_at: string;
}

// Parsed payload types (from ServiceApi.payload JSON)
export interface ApiPayloadPathParam {
  name: string;
  description: string;
  example: string;
  type: string;
}

export interface ApiPayloadOperation {
  name: string;
  description: string;
  need_auth: boolean;
  example: string;
  method: string;
  path: string;
  pathParams: ApiPayloadPathParam[];
  requestType: string;
  responseType: string;
  optional: boolean;
  deprecated: boolean;
}

export interface ApiServiceView {
  name: string;
  description: string;
  operation_count: number;
  operations: ApiOperationView[];
}

export interface ApiOperationView {
  name: string;
  tool_name?: string;
  description: string;
  method: string;
  path: string;
  need_auth?: boolean;
  request_type?: string;
  response_type?: string;
  input_schema?: string;
  output_schema?: string;
}

export interface ApiPayloadTypeField {
  name: string;
  description: string;
  example: string;
  type: string;
  typeParams: string[];
  constraints: Record<string, unknown>;
}

export interface ApiPayloadType {
  name: string;
  type: string;
  fields: ApiPayloadTypeField[];
  enumConstants: { name: string; value: string }[];
}

export interface ApiPayload {
  app: string;
  base_url: string;
  version: string;
  services: ApiPayloadService[];
  types: ApiPayloadType[];
}

export interface ListServiceApiResponse {
  service_apis: ServiceApiView[];
}

export interface AgentScheduleView {
  id: string;
  agent_id: string;
  name?: string;
  remark?: string;
  cron_expression: string;
  timezone: string;
  enabled: boolean;
  input: string;
  variables?: Record<string, string>;
  channel_id?: string;
  channel_recipient_id?: string;
  // optional project binding: runs and their artifacts are attributed to this subject deterministically
  project_id?: string;
  subject_id?: string;
  concurrency_policy: string;
  next_run_at: string;
  created_at: string;
  updated_at: string;
}

export interface ListSchedulesResponse {
  schedules: AgentScheduleView[];
}

export interface SessionScheduleView {
  id: string;
  session_id: string;
  user_id: string;
  name?: string;
  cron_expression: string;
  timezone: string;
  input?: string;
  enabled: boolean;
  next_run_at: string;
  created_at: string;
  updated_at: string;
}

export interface ListSessionSchedulesResponse {
  session_schedules: SessionScheduleView[];
  total?: number;
}

export interface CreateScheduleRequest {
  agent_id: string;
  name?: string;
  remark?: string;
  cron_expression: string;
  timezone?: string;
  input?: string;
  variables?: Record<string, string>;
  channel_id?: string;
  channel_recipient_id?: string;
  // optional project binding: runs and their artifacts are attributed to this subject deterministically
  project_id?: string;
  subject_id?: string;
  concurrency_policy?: string;
}

export interface UpdateScheduleRequest {
  name?: string;
  remark?: string;
  cron_expression?: string;
  timezone?: string;
  enabled?: boolean;
  input?: string;
  variables?: Record<string, string>;
  channel_id?: string;
  channel_recipient_id?: string;
  // optional project binding: runs and their artifacts are attributed to this subject deterministically
  project_id?: string;
  subject_id?: string;
  concurrency_policy?: string;
}

export interface CloneWorkflowResponse {
  workflow: WorkflowView;
  warnings?: string[];   // publish-blocking issues the clone already has (e.g. agent nodes the caller doesn't own)
}

export interface ExploreWorkflowsResponse {
  workflows: WorkflowView[];
  total: number;
}

export interface WorkflowView {
  id: string;
  user_id?: string;
  user_name?: string;
  editable?: boolean;   // false = read-only (another user's published workflow); undefined/true = editable
  name: string;
  mode?: string;
  status?: string;
  visibility?: string;
  published_version?: number;
  published_version_id?: string;
  draft_graph?: string;
}

export interface WorkflowVersionView {
  id: string;
  workflow_id?: string;
  version?: number;
  preview?: boolean;
  status?: string;
  sha256?: string;
  published_by?: string;
  published_at?: string;
  current_public?: boolean;
}

export interface ListWorkflowVersionsResponse {
  versions: WorkflowVersionView[];
}

export interface ListWorkflowsResponse {
  workflows: WorkflowView[];
  total?: number;
  offset?: number;
  limit?: number;
}

export interface ExportWorkflowResponse {
  format: string;
  exported_at?: string;
  name: string;
  mode?: string;
  description?: string;
  graph: string;
}

export interface UnresolvedReferenceView {
  node_id: string;
  node_type: string;
  ref_type: string;
  ref_id?: string;
  message: string;
}

export interface ImportWorkflowResponse {
  workflow: WorkflowView;
  unresolved_references?: UnresolvedReferenceView[];
}

export interface WorkflowArtifactView {
  file_id?: string;
  file_name?: string;
  content_type?: string;
  size?: number;
  url?: string;
  title?: string;
  description?: string;
}

export interface PendingInputFieldView {
  name?: string;
  type?: string;
  label?: string;
  required?: boolean;
  options?: string;
}

// present on single-run reads when status is PAUSED: the human waits blocking the run and how to resume each
export interface PendingInputView {
  node_id?: string;
  mode?: string;
  prompt?: string;
  fields?: PendingInputFieldView[];
}

export interface WorkflowRunView {
  id: string;
  workflow_id?: string;
  status?: string;
  visibility?: string;
  input?: string;
  output?: string;
  artifacts?: WorkflowArtifactView[];
  error?: string;
  started_at?: string;
  completed_at?: string;
  resumed_from_run_id?: string;   // set when this run was resumed from an intermediate node of another run
  resume_from_node_id?: string;
  parent_run_id?: string;
  parent_node_id?: string;
  pending_inputs?: PendingInputView[];
}

export interface ListWorkflowRunsResponse {
  runs: WorkflowRunView[];
}

export interface WorkflowNodeRunView {
  node_id: string;
  node_type?: string;
  status?: string;
  input?: string;
  output?: string;
  artifacts?: WorkflowArtifactView[];
  error?: string;
  error_stack?: string;
  child_run_id?: string;
  child_run_type?: string;
  child_workflow_id?: string;
  trace_id?: string;
  span_id?: string;
  trace_metadata?: WorkflowNodeTraceMetadataView;
  started_at?: string;
  completed_at?: string;
}

export interface WorkflowNodeTraceMetadataView {
  agent_id?: string;
  agent_name?: string;
  model?: string;
  multi_modal_model?: string;
  child_trace_id?: string;
  child_status?: string;
  token_usage?: {
    input?: number;
    output?: number;
  };
}

export interface ListNodeRunsResponse {
  node_runs: WorkflowNodeRunView[];
}

export interface WorkflowRunGraphResponse {
  graph: string;
}

export interface ProjectSummary {
  id: string;
  name: string;
  description?: string;
  goal?: string;
  status: string;
  created_at: string;
  updated_at: string;
  archived_at?: string;
}

export interface ListProjectsResponse {
  projects: ProjectSummary[];
  total: number;
}

export interface CreateProjectResponse {
  id: string;
}

export interface ProjectSubject {
  id: string;
  name: string;
  description?: string;
  external_link?: string;
  status?: string;
  attributed_count?: number;
  profile?: string;
  analyzed_at?: string;
  report_file_id?: string;
  report_share_token?: string;
  report_generated_at?: string;
  report_error?: string;
  report_run_id?: string;
  // auto-discovery: 'auto' = proposed by the attribution pipeline, missing/'manual' = created by hand
  source?: string;
  proposal_reason?: string;
  proposed_at?: string;
  created_at: string;
  updated_at: string;
}

export interface AnalyzeProjectResponse {
  status?: string;   // 'running' = accepted, poll GET /api/projects/:id until analysis_status leaves 'running'
  attributed?: number;
  analyzed?: number;
  updated?: number;
}

export interface ProjectSubjectStatus {
  subject_id: string;
  phase?: string;
  summary?: string;
  updated_at: string;
  updated_by?: string;
}

export interface ProjectKpi {
  subject_id?: string;
  key: string;
  value: string;
  unit?: string;
  created_at: string;
  created_by?: string;
}

export interface ProjectActionItem {
  subject_id?: string;
  id: string;
  title: string;
  status: string;
  note?: string;
  created_at: string;
  updated_at: string;
  updated_by?: string;
}

export interface ProjectNote {
  subject_id?: string;
  content: string;
  created_at: string;
  created_by?: string;
}

export interface ProjectReportSource {
  type: 'agent' | 'workflow';
  id: string;
  name?: string;
}

export interface ProjectView {
  id: string;
  name: string;
  description?: string;
  goal?: string;
  playbook?: string;
  // off | propose | create; missing = propose (the server default)
  auto_subjects?: string;
  rejected_subject_names?: string[];
  report_sources: ProjectReportSource[];
  status: string;
  last_analyzed_at?: string;
  attribution_backfilled_at?: string;
  analysis_status?: string;
  analysis_error?: string;
  subjects: ProjectSubject[];
  subject_statuses: ProjectSubjectStatus[];
  kpis: ProjectKpi[];
  action_items: ProjectActionItem[];
  notes: ProjectNote[];
  created_at: string;
  updated_at: string;
  archived_at?: string;
}

export interface ProjectEvent {
  id: string;
  subject_id?: string;
  type: string;   // phase | summary | kpi | action_item | note | subject_status
  key?: string;
  value?: string;
  meta?: string;
  at: string;
  created_by?: string;
}

export interface ListProjectEventsResponse {
  events: ProjectEvent[];
}

export interface ProjectExecution {
  id: string;
  type: 'chat' | 'run' | 'workflow';
  title?: string;
  agent_name?: string;
  status?: string;
  started_at?: string;
  input_tokens?: number;
  output_tokens?: number;
  cost_usd?: number;
  trace_id?: string;
  subject_id?: string;
}

export interface ListProjectExecutionsResponse {
  executions: ProjectExecution[];
  total: number;
}

export interface ProjectReport {
  file_id: string;
  file_name: string;
  content_type?: string;
  size?: number;
  created_at: string;
  subject_id?: string;
  agent_id?: string;
  agent_name?: string;
  // agent = produced by a member session/run; upload = pushed via CLI/UI
  source?: 'agent' | 'upload' | string;
  share_token?: string;
}

export interface ProjectReportFilter {
  subjectId?: string;
  agentId?: string;
  from?: string;
  to?: string;
  unassigned?: boolean;
  offset?: number;
  limit?: number;   // default 50, max 200
}

export interface ProjectReportStats {
  // unfiled reports among the recent member material (same bound as the inbox list)
  unassigned: number;
  subjects: { subject_id: string; count: number; latest_at?: string }[];
}

export interface ListProjectReportsResponse {
  reports: ProjectReport[];
  // matching reports before paging
  total?: number;
}

export interface ListProjectSubjectsResponse {
  subjects: ProjectSubject[];
  total?: number;
}

export interface CreateSubjectResponse {
  id: string;
}

export interface ProjectAgentStat {
  agent_id?: string;
  agent_name?: string;
  tokens?: number;
  cost_usd?: number;
  count?: number;
}

export interface ProjectSubjectStat {
  subject_id?: string;
  tokens?: number;
  cost_usd?: number;
  count?: number;
}

export interface ProjectStatsView {
  trace_count?: number;
  total_tokens?: number;
  total_cost_usd?: number;
  computed_at?: string;
  by_agent: ProjectAgentStat[];
  by_subject: ProjectSubjectStat[];
}

export interface ProjectMember {
  id: string;
  name: string;
}

export interface ListProjectMembersResponse {
  agents: ProjectMember[];
  workflows: ProjectMember[];
}

export interface TimelineEntry {
  type: string;
  title?: string;
  detail?: string;
  subject_id?: string;
  session_id?: string;
  trace_id?: string;
  at: string;
}

export interface ListTimelineResponse {
  entries: TimelineEntry[];
}

export interface CreateRunResponse {
  run_id: string;
  status: string;
}

export interface ValidateWorkflowResponse {
  valid: boolean;
  errors: string[];
}

export interface GatewayProvider {
  id: string;
  name: string;
  type: string;
  baseUrl: string;
  apiKeyMasked?: string;
  hasApiKey?: boolean;
  apiVersion?: string;
  enabled?: boolean;
  allowPrivateNetwork?: boolean;
  modelPrefix?: string;
  defaultChatModel?: string;
  defaultResponsesModel?: string;
  defaultImageModel?: string;
  defaultVideoModel?: string;
  defaultDecisionModel?: string;
  mediaProtocol?: string;
  decisionProtocol?: string;
  mediaAuthType?: string;
  hasGoogleCredentials?: boolean;
  googleCredentialsJson?: string;
  vertexProjectId?: string;
  vertexLocation?: string;
  vertexGcsBucket?: string;
  requestExtraBody?: string;
  timeoutSeconds?: number;
  connectTimeoutSeconds?: number;
  creditUsdRate?: number;
  pool?: string | null;
  poolPriority?: number | null;
  billingMode?: 'PAY_PER_TOKEN' | 'SUBSCRIPTION' | 'CREDIT' | string | null;
  monthlyFixedCostUsd?: number | null;
  modelManagementMode?: 'EXPLICIT_ROWS' | 'BINDINGS' | string | null;
  modelBindings?: Record<string, string> | null;
  createdBy?: string;
  updatedBy?: string;
  createdAt?: string;
  updatedAt?: string;
  lastTestStatus?: string;
  lastTestMessage?: string;
  lastTestAt?: string;
}

export interface GatewayProviderRequest {
  name?: string;
  type?: string;
  baseUrl?: string;
  apiKey?: string;
  apiVersion?: string;
  enabled?: boolean;
  allowPrivateNetwork?: boolean;
  modelPrefix?: string;
  defaultChatModel?: string;
  defaultResponsesModel?: string;
  defaultImageModel?: string;
  defaultVideoModel?: string;
  defaultDecisionModel?: string;
  mediaProtocol?: string;
  decisionProtocol?: string;
  mediaAuthType?: string;
  hasGoogleCredentials?: boolean;
  googleCredentialsJson?: string;
  vertexProjectId?: string;
  vertexLocation?: string;
  vertexGcsBucket?: string;
  requestExtraBody?: string;
  timeoutSeconds?: number;
  connectTimeoutSeconds?: number;
  creditUsdRate?: number;
  pool?: string | null;
  poolPriority?: number | null;
  billingMode?: 'PAY_PER_TOKEN' | 'SUBSCRIPTION' | 'CREDIT' | string | null;
  monthlyFixedCostUsd?: number | null;
  modelManagementMode?: 'EXPLICIT_ROWS' | 'BINDINGS' | string | null;
  modelBindings?: Record<string, string> | null;
}

export interface GatewayOverflowCircuitBreaker {
  consecutiveQuotaFailures: number;
  openMinutes: number;
}

export interface GatewayPlaneRule {
  plane: 'external' | 'agent';
  primaryPools: string[];
  overflowEnabled: boolean;
  overflowPools: string[];
  overflowTrigger: 'QUOTA_ONLY' | 'QUOTA_AND_OUTAGE';
  missingModelPolicy: 'allow-official-direct' | 'strict';
  messagesFallbackModelId?: string | null;
  defaultChatModelId?: string | null;
}

export interface GatewayRoutingPolicy {
  enabled: boolean;
  scopedEndpoints: string[];
  planes: GatewayPlaneRule[];
  quotaErrorKeywords: string[];
  overflowCircuitBreaker: GatewayOverflowCircuitBreaker;
  // enabled providers that serve the scoped endpoints but have no pool; the server refuses to enable the policy while any remain
  unpooledProviders?: string[];
}

export interface GatewayOverflowReasonCount {
  reason: string;
  count: number;
}

export interface GatewayOverflowBreakerState {
  state: 'CLOSED' | 'OPEN' | 'HALF_OPEN';
  consecutiveQuotaFailures: number;
  threshold: number;
  openMinutes: number;
}

export interface GatewayOverflowStats {
  windowMinutes: number;
  overflowCount: number;
  byReason: GatewayOverflowReasonCount[];
  lastOverflowAt: string | null;
  overflowEnabled: boolean;
  circuitBreaker: GatewayOverflowBreakerState | null;
}

export interface GatewayRoutePreviewAttempt {
  order: number;
  pool: string;
  providerId: string;
  providerName: string;
  modelId: string;
  upstreamModel: string;
  stage: 'LEGACY' | 'PRIMARY_POOL' | 'IN_POOL_FALLBACK_MODEL' | 'CROSS_POOL_OVERFLOW' | 'MISSING_MODEL_DIRECT';
  crossPoolOverflow: boolean;
}

export interface GatewayRoutePreview {
  plane: 'external' | 'agent';
  model: string;
  endpoint: 'chat.completions' | 'responses' | 'messages';
  policyActive: boolean;
  primaryPools: string[];
  attempts: GatewayRoutePreviewAttempt[];
  overflowReason: string | null;
  overflowSuppressed: boolean;
}

export interface ListGatewayProvidersResponse {
  providers: GatewayProvider[];
}

export interface TestGatewayProviderResponse {
  ok: boolean;
  status: string;
  message?: string;
  durationMs: number;
}

export interface GatewayModel {
  id: string;
  modelId: string;
  displayName?: string;
  providerId: string;
  providerName?: string;
  upstreamModel: string;
  endpointTypes?: string[];
  enabled?: boolean;
  isDefault?: boolean;
  messagesFallback?: boolean | null;
  fallbackModelIds?: string[] | null;
  priority?: number | null;
  contextWindow?: number | null;
  supportsStream?: boolean;
  supportsTools?: boolean;
  supportsVision?: boolean;
  supportsVideo?: boolean;
  supportsFile?: boolean;
  responseFormat?: string | null;
  reasoningEfforts?: string[] | null;
  supportsReasoningEffort?: boolean | null;
  temperature?: number | null;
  maxVideoBytes?: number | null;
  maxVideoSeconds?: number | null;
  maxImageReferences?: number | null;
  maxVideoReferences?: number | null;
  maxAudioReferences?: number | null;
  maxMixedReferences?: number | null;
  addressingSyntax?: string | null;
  acceptsAudioReference?: boolean | null;
  nativeAudio?: boolean | null;
  maxOutputDurationSec?: number | null;
  inputPricePer1MTokens?: number | null;
  outputPricePer1MTokens?: number | null;
  cacheReadInputPricePer1MTokens?: number | null;
  peakPriceMultiplier?: number | null;
  imagePricePerImage?: number | null;
  videoPricePerSecond?: number | null;
}

export interface GatewayModelRequest {
  modelId?: string;
  displayName?: string;
  providerId?: string;
  upstreamModel?: string;
  endpointTypes?: string[];
  enabled?: boolean;
  messagesFallback?: boolean | null;
  fallbackModelIds?: string[] | null;
  priority?: number | null;
  contextWindow?: number | null;
  supportsStream?: boolean;
  supportsTools?: boolean;
  supportsVision?: boolean | null;
  supportsVideo?: boolean;
  supportsFile?: boolean | null;
  responseFormat?: string | null;
  reasoningEfforts?: string[] | null;
  supportsReasoningEffort?: boolean | null;
  temperature?: number | null;
  maxVideoBytes?: number | null;
  maxVideoSeconds?: number | null;
  maxImageReferences?: number | null;
  maxVideoReferences?: number | null;
  maxAudioReferences?: number | null;
  maxMixedReferences?: number | null;
  addressingSyntax?: string | null;
  acceptsAudioReference?: boolean | null;
  nativeAudio?: boolean | null;
  maxOutputDurationSec?: number | null;
  inputPricePer1MTokens?: number | null;
  outputPricePer1MTokens?: number | null;
  cacheReadInputPricePer1MTokens?: number | null;
  peakPriceMultiplier?: number | null;
  imagePricePerImage?: number | null;
  videoPricePerSecond?: number | null;
}

export interface ListGatewayModelsResponse {
  models: GatewayModel[];
}

export interface GatewayAvailableModel {
  modelId: string;
  displayName?: string | null;
  providerName?: string | null;
  endpointTypes?: string[] | null;
  supportsVision?: boolean | null;
  supportsFile?: boolean | null;
}

export interface ListGatewayAvailableModelsResponse {
  models: GatewayAvailableModel[];
}

export interface GatewayDiscoveredModel {
  id: string;
  displayName?: string;
  endpointTypes?: string[];
  contextWindow?: number | null;
  supportsStream?: boolean;
  supportsTools?: boolean;
  supportsVision?: boolean;
  supportsVideo?: boolean;
  supportsFile?: boolean;
  maxVideoBytes?: number | null;
  maxVideoSeconds?: number | null;
  inputPricePer1MTokens?: number | null;
  outputPricePer1MTokens?: number | null;
  imported?: boolean;
}

export interface ListGatewayDiscoveredModelsResponse {
  providerId: string;
  providerName?: string;
  models: GatewayDiscoveredModel[];
}

export interface ImportGatewayModelsRequest {
  models: Array<{
    upstreamModel: string;
    alias?: string;
    enabled?: boolean;
    priority?: number;
  }>;
}

export interface RuntimeLimits {
  admission_enabled?: boolean;
  heap_watermark_percent?: number;
  max_in_flight_turns_per_pod?: number;
  max_in_flight_turns_global?: number;
  max_sessions_per_pod?: number;
  max_sessions_per_user?: number;
  max_concurrent_turns_per_user?: number;
  max_queued_messages_per_session?: number;
  turn_timeout_seconds?: number;
  sse_max_queue_depth?: number;
  sse_max_queue_bytes?: number;
  run_queue_capacity?: number;
  max_sandboxes_per_pod?: number;
  max_sandboxes_per_user?: number;
  max_sandbox_memory_mb_per_user?: number;
  max_sandboxes_per_agent?: number;
  span_ingest_queue_capacity?: number;
  updated_by?: string | null;
  updated_at?: string | null;
}

export type RuntimeLimitsRequest = Omit<RuntimeLimits, 'updated_by' | 'updated_at'>;

export interface RuntimeStats {
  pod?: string;
  uptime_seconds?: number;
  memory?: { heap_used?: number; heap_max?: number; heap_used_percent?: number };
  sessions?: { active?: number; max?: number };
  turns?: { in_flight?: number; max?: number; rejected_total?: number; saturated_total?: number };
  runs?: { active?: number; queued?: number; max_queue?: number; rejected_total?: number };
  sandbox?: { live?: number; max?: number; rejected_total?: number };
  sandbox_fleet?: { live_by_kind?: Record<string, number>; live_by_user?: Record<string, number> };
  span_ingest?: { queue_depth?: number; capacity?: number; dropped_total?: number };
}

export interface AdminSandboxOverview {
  enabled?: boolean;
  providerType?: string;
  claimsLive?: number;
  directCrsLive?: number;
  podsLive?: number;
  bindingsTotal?: number;
  orphansTotal?: number;
  danglingBindingsTotal?: number;
  warmPoolReady?: number;
  warmPoolDesired?: number;
  createsTotal?: number;
  createsFailedTotal?: number;
  evictedTotal?: number;
  rejectedTotal?: number;
  oomCount24h?: number;
  replacedCount24h?: number;
  evictedOrScheduledFailed24h?: number;
  snapshotFailed24h?: number;
  failuresByCode24h?: Record<string, number>;
}

export interface AdminSandboxItem {
  sandboxId: string;
  kind?: string;
  status?: string;
  reconciliationState?: string;
  userId?: string | null;
  sessionId?: string | null;
  podName?: string | null;
  podPhase?: string | null;
  podIp?: string | null;
  nodeName?: string | null;
  restartCount?: number;
  exitCode?: number | null;
  k8sReason?: string | null;
  failureCode?: string | null;
  failureSummary?: string | null;
  memoryUsageBytes?: number | null;
  memoryLimitBytes?: number | null;
  oomKillCount?: number | null;
  runningAsyncTasks?: number | null;
  createdAt?: string | null;
  shutdownTime?: string | null;
  bindingUpdatedAt?: string | null;
  latestSnapshotAt?: string | null;
  latestSnapshotBytes?: number | null;
  latestSnapshotFileCount?: number | null;
  trackedLocally?: boolean;
  turnActive?: boolean;
}

export interface AdminSandboxList {
  enabled?: boolean;
  providerType?: string;
  total?: number;
  items: AdminSandboxItem[];
}

export interface AdminSandboxContainer {
  name?: string;
  ready?: boolean;
  restartCount?: number;
  image?: string;
  waitingReason?: string | null;
  waitingMessage?: string | null;
  terminatedReason?: string | null;
  lastTerminatedReason?: string | null;
  exitCode?: number | null;
  finishedAt?: string | null;
  terminatedMessage?: string | null;
}

export interface AdminSandboxK8sEvent {
  type?: string;
  reason?: string;
  message?: string;
  count?: number;
  lastTimestamp?: string | null;
}

export interface AdminSandboxSnapshot {
  id: string;
  epoch?: number;
  status?: string;
  sizeBytes?: number;
  fileCount?: number;
  runtimeVersion?: string | null;
  createdAt?: string | null;
  expiresAt?: string | null;
}

export interface AdminSandboxEvent {
  id: string;
  sandboxId: string;
  sessionId?: string | null;
  userId?: string | null;
  providerType?: string;
  sandboxKind?: string | null;
  eventType?: string;
  severity?: string;
  failureCode?: string | null;
  summary?: string;
  podName?: string | null;
  podPhase?: string | null;
  exitCode?: number | null;
  restartCount?: number | null;
  k8sReason?: string | null;
  serverPod?: string | null;
  actorUserId?: string | null;
  detailJson?: string | null;
  createdAt?: string | null;
}

export interface AdminSandboxEventList {
  total?: number;
  items: AdminSandboxEvent[];
}

export interface AdminSandboxDetail {
  sandbox: AdminSandboxItem;
  runtimeVersion?: string | null;
  runtimeBound?: boolean | null;
  maxAsyncTasks?: number | null;
  workspaceAvailBytes?: number | null;
  tmpAvailBytes?: number | null;
  uptimeSeconds?: number | null;
  containers: AdminSandboxContainer[];
  k8sEvents: AdminSandboxK8sEvent[];
  snapshots: AdminSandboxSnapshot[];
  events: AdminSandboxEvent[];
}

export interface AdminSandboxLogs {
  sandboxId: string;
  podName?: string | null;
  previous?: boolean;
  logs?: string;
}

export interface AdminSandboxActionResult {
  success?: boolean;
  message?: string;
  sandboxId?: string;
  snapshotId?: string | null;
  shutdownTime?: string | null;
}

export interface AdminSandboxPruneResult {
  dryRun?: boolean;
  orphanResources: string[];
  danglingBindingSessions: string[];
  deletedCount?: number;
}

export interface AdminSandboxListParams {
  q?: string;
  kind?: string;
  status?: string;
  userId?: string;
  sessionId?: string;
  onlyAbnormal?: boolean;
  onlyOrphan?: boolean;
  onlyOom?: boolean;
}

export interface AdminSandboxEventsParams {
  q?: string;
  sandboxId?: string;
  sessionId?: string;
  userId?: string;
  severity?: string;
  failureCode?: string;
  eventType?: string;
  onlyFailures?: boolean;
  hours?: number;
  limit?: number;
  offset?: number;
}

export interface RuntimePodWatermark {
  pod?: string;
  collected_at?: string;
  age_seconds?: number;
  heap_used_percent?: number;
  heap_used?: number;
  heap_max?: number;
  heap_after_gc_percent?: number;
  container_memory_percent?: number;
  old_gen_percent?: number;
  gc_kind?: string;
  gc_reclaimed_bytes?: number;
  sessions_estimated_bytes_total?: number;
  sessions_estimated_bytes_peak_max?: number;
  sessions_inline_image_bytes_total?: number;
  sessions_media_ref_bytes_total?: number;
  sessions_active?: number;
  in_flight_turns?: number;
  turns_saturated_total?: number;
  turns_rejected_total?: number;
  runs_active?: number;
  runs_queued?: number;
  runs_rejected_total?: number;
  sandboxes_live?: number;
  sandboxes_rejected_total?: number;
  span_ingest_depth?: number;
  span_ingest_dropped_total?: number;
  claims_live?: number;
  direct_crs_live?: number;
  creates_total?: number;
  creates_failed_total?: number;
}

export interface RuntimePods {
  limits?: RuntimeLimits;
  pods?: RuntimePodWatermark[];
}

export interface RuntimeSeriesPoint {
  bucket_start?: string;
  pods_reporting?: number;
  heap_peak_percent?: number;
  heap_avg_percent?: number;
  old_gen_peak_percent?: number;
  heap_after_gc_peak_percent?: number;
  container_peak_percent?: number;
  in_flight_turns_peak?: number;
  sessions_peak?: number;
  runs_queued_peak?: number;
  sandboxes_peak?: number;
  span_ingest_depth_peak?: number;
  sessions_sum_peak?: number;
  in_flight_turns_sum_peak?: number;
  runs_queued_sum_peak?: number;
  sandboxes_sum_peak?: number;
  turns_saturated_delta?: number;
  turns_rejected_delta?: number;
  runs_rejected_delta?: number;
  sandboxes_rejected_delta?: number;
  span_ingest_dropped_delta?: number;
  counter_resets?: number;
}

export interface RuntimeSeries {
  bucket_minutes?: number;
  points?: RuntimeSeriesPoint[];
}

export interface SandboxSnapshotSettings {
  retention_days: number;
  updated_by?: string;
  updated_at?: string;
}

export interface SandboxSnapshotSettingsRequest {
  retention_days: number;
}

export interface SystemSettings {
  memory_extraction_model?: string | null;
  default_memory_extraction_model?: string;
  llm_model?: string | null;
  default_llm_model?: string;
  caption_image_model?: string | null;
  default_caption_image_model?: string;
  summarize_pdf_model?: string | null;
  image_generation_model?: string | null;
  default_image_generation_model?: string;
  video_generation_model?: string | null;
  default_video_generation_model?: string;
  video_understanding_model?: string | null;
  default_video_understanding_model?: string;
  speech_transcription_model?: string | null;
  speech_synthesis_model?: string | null;
  storage_provider?: string | null;
  azure_blob_artifact_container?: string | null;
  azure_blob_public_artifact_container?: string | null;
  azure_blob_account_name?: string | null;
  has_azure_blob_account_key?: boolean;
  azure_blob_multimodal_container?: string | null;
  azure_blob_public_base_url?: string | null;
  azure_blob_cdn_base_url?: string | null;
  has_azure_speech_key?: boolean;
  azure_speech_region?: string | null;
  azure_speech_endpoint?: string | null;
  github_app_id?: string | null;
  github_app_installation_id?: string | null;
  has_github_app_private_key?: boolean;
  desktop_direct_conversation_mode?: string | null;
  desktop_direct_conversation_agents?: string[] | null;
  sandbox_snapshot_enabled?: boolean;
  sandbox_snapshot_deployment_allowed?: boolean;
  sandbox_snapshot_storage_ready?: boolean;
  sandbox_snapshot_effective?: boolean;
  sandbox_attachment_max_bytes?: number | null;
  default_sandbox_attachment_max_bytes?: number;
  skill_repo_sync_enabled?: boolean;
  skill_repo_sync_interval_minutes?: number;
  decision_multimodal_enabled?: boolean;
  decision_multimodal_allowed_uri_hosts?: string | null;
  decision_audit_full_media_path?: boolean;
  trace_archive_interval_minutes?: number;
  created_by?: string;
  updated_by?: string;
  created_at?: string;
  updated_at?: string;
}

export interface SystemSettingsRequest {
  memory_extraction_model?: string | null;
  llm_model?: string | null;
  caption_image_model?: string | null;
  summarize_pdf_model?: string | null;
  image_generation_model?: string | null;
  video_generation_model?: string | null;
  video_understanding_model?: string | null;
  speech_transcription_model?: string | null;
  speech_synthesis_model?: string | null;
  storage_provider?: string | null;
  azure_blob_artifact_container?: string | null;
  azure_blob_public_artifact_container?: string | null;
  azure_blob_account_name?: string | null;
  azure_blob_account_key?: string | null;
  azure_blob_multimodal_container?: string | null;
  azure_blob_public_base_url?: string | null;
  azure_blob_cdn_base_url?: string | null;
  azure_speech_key?: string | null;
  azure_speech_region?: string | null;
  azure_speech_endpoint?: string | null;
  github_app_id?: string | null;
  github_app_installation_id?: string | null;
  github_app_private_key?: string | null;
  desktop_direct_conversation_mode?: string | null;
  desktop_direct_conversation_agents?: string[] | null;
  sandbox_snapshot_enabled?: boolean;
  sandbox_attachment_max_bytes?: number | null;
  skill_repo_sync_enabled?: boolean | null;
  skill_repo_sync_interval_minutes?: number | null;
  decision_multimodal_enabled?: boolean | null;
  decision_multimodal_allowed_uri_hosts?: string | null;
  decision_audit_full_media_path?: boolean | null;
  trace_archive_interval_minutes?: number | null;
}

export interface NotificationView {
  id: string;
  category: string;
  type: string;
  title: string;
  message: string;
  agent_id?: string;
  session_id?: string;
  status: string;
  created_at: string;
  read_at?: string;
}

export interface ListNotificationsResponse {
  notifications: NotificationView[];
  total: number;
}

export interface UnreadCountResponse {
  unread_count: number;
}

export interface PluginRegistryEntry {
  id: string;
  name: string;
  version: string;
  description?: string | null;
  vendor?: string | null;
  homepage?: string | null;
  download_url: string;
  sha256: string;
  size?: number | null;
  manifest: string;
  required_capabilities?: string[] | null;
  optional_capabilities?: string[] | null;
  components?: string[] | null;
  owner_id?: string | null;
  updated_at?: string | null;
}

export interface PluginRegistryListResponse {
  plugins: PluginRegistryEntry[];
  total: number;
}

export interface RegisterPluginRequest {
  manifest: string;
  download_url: string;
  sha256: string;
  size?: number | null;
  vendor?: string | null;
  homepage?: string | null;
}

function buildAnalyticsParams(params: AnalyticsParams): string {
  const p = new URLSearchParams();
  p.set('mode', params.mode);
  if (params.range) p.set('range', params.range);
  if (params.from) p.set('from', params.from);
  if (params.to) p.set('to', params.to);
  if (params.sort) p.set('sort', params.sort);
  return p.toString();
}

export interface WorkspaceView {
  id: string;
  name: string;
  agent_id?: string;
  is_default: boolean;
  volume_status: string;
  runtime_status: string;
  active_volume_generation?: number;
  runtime_generation: number;
  size_gb: number;
  used_bytes?: number;
  capacity_bytes?: number;
  storage_class: string;
  profile: string;
  mount_path: string;
  network_enabled: boolean;
  network_profile?: string;
  idle_sleep_minutes: number;
  last_used_at?: string;
  last_provisioned_at?: string;
  last_woken_at?: string;
  last_slept_at?: string;
  bootstrap_completed_at?: string;
  bootstrap_script_hash?: string;
  start_script_hash?: string;
  bootstrap_script_changed?: boolean;
  last_bootstrap_log?: string;
  env_file_present?: boolean;
  bootstrap_script?: string;
  start_script?: string;
  error_code?: string;
  error_message?: string;
  deleted_at?: string;
  image?: string;
  archive_count?: number;
  latest_archive_at?: string;
  recoverable?: boolean;
  created_at: string;
  updated_at: string;
}

export interface WorkspaceEventView {
  id: string;
  event_type: string;
  actor?: string;
  payload?: string;
  created_at: string;
}

export interface WorkspaceUsageView {
  used_bytes?: number;
  capacity_bytes?: number;
  available_bytes?: number;
  inodes_used?: number;
  inodes_total?: number;
  sampled_at: string;
}

export interface WorkspaceArchiveView {
  id: string;
  workspace_id: string;
  volume_generation: number;
  sha256: string;
  size_bytes: number;
  file_count?: number;
  image?: string;
  status: string;
  failure_reason?: string;
  created_by?: string;
  created_at: string;
  updated_at: string;
}

export const api = {
  workspaces: {
    list: async (includeDeleted = false) => (await request<{ items: WorkspaceView[] }>(
      `/api/workspaces${includeDeleted ? '?include_deleted=true' : ''}`)).items,
    get: (id: string) => request<WorkspaceView>(`/api/workspaces/${id}`),
    getUsage: (id: string) => request<WorkspaceUsageView>(`/api/workspaces/${id}/usage`),
    create: (data: {
      name: string;
      agent_id?: string;
      size_gb?: number;
      profile?: string;
      idle_sleep_minutes?: number;
      bootstrap_script?: string;
      start_script?: string;
    }) =>
      request<WorkspaceView>('/api/workspaces', { method: 'POST', body: JSON.stringify(data) }),
    events: async (id: string, limit = 20) => (await request<{ items: WorkspaceEventView[] }>(
      `/api/workspaces/${id}/events?limit=${limit}`)).items,
    update: (id: string, data: {
      name?: string;
      idle_sleep_minutes?: number;
      bootstrap_script?: string;
      start_script?: string;
      image?: string;
      template?: string;
    }) =>
      request<WorkspaceView>(`/api/workspaces/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    wake: (id: string) =>
      request<WorkspaceView>(`/api/workspaces/${id}/wake`, { method: 'POST' }),
    sleep: (id: string) =>
      request<WorkspaceView>(`/api/workspaces/${id}/sleep`, { method: 'POST' }),
    reset: (id: string, data: { confirm_name: string }) =>
      request<WorkspaceView>(`/api/workspaces/${id}/reset`, { method: 'POST', body: JSON.stringify(data) }),
    retry: (id: string, data: { rerun_bootstrap?: boolean } = {}) =>
      request<WorkspaceView>(`/api/workspaces/${id}/retry`, { method: 'POST', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/workspaces/${id}`, { method: 'DELETE' }),
    undelete: (id: string) =>
      request<WorkspaceView>(`/api/workspaces/${id}/undelete`, { method: 'POST' }),
    listArchives: async (id: string) => (await request<{ items: WorkspaceArchiveView[] }>(
      `/api/workspaces/${id}/archives`)).items,
    createArchive: (id: string) =>
      request<WorkspaceArchiveView>(`/api/workspaces/${id}/archives`, { method: 'POST' }),
    restoreArchive: (id: string, data: { archive_id: string; new_name?: string; allow_overwrite?: boolean }) =>
      request<WorkspaceView>(`/api/workspaces/${id}/restore`, { method: 'POST', body: JSON.stringify(data) }),
    deleteArchive: (id: string, archiveId: string) =>
      request<void>(`/api/workspaces/${id}/archives/${archiveId}`, { method: 'DELETE' }),
  },
  user: {
    // self-service session-completion notification target (no admin permission involved)
    notificationSettings: () =>
      request<NotificationSettings>('/api/user/notification-settings'),
    updateNotificationSettings: (data: { channel_id: string; recipient: string; min_minutes?: number }) =>
      request<void>('/api/user/notification-settings', { method: 'PUT', body: JSON.stringify(data) }),
  },
  traces: {
    list: (offset = 0, limit = 20, filters?: TraceFilter) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (filters) {
        Object.entries(filters).forEach(([k, v]) => { if (v) params.set(k, v); });
      }
      return request<TraceListResponse>(`/api/traces?${params}`);
    },
    get: (id: string) => request<Trace>(`/api/traces/${id}`),
    spans: async (id: string) =>
      (await request<{ spans: Span[] }>(`/api/traces/${id}/spans`)).spans,
    span: (traceId: string, spanId: string) => request<Span>(`/api/traces/${traceId}/spans/${spanId}`),
    sessionSummary: (sessionId: string) =>
      request<SessionSummary>(`/api/traces/sessions/${encodeURIComponent(sessionId)}/summary`),
    facets: async (field: 'model' | 'agentName' | 'source', filters?: TraceFilter) => {
      const params = new URLSearchParams({ field });
      if (filters) {
        Object.entries(filters).forEach(([k, v]) => { if (v) params.set(k, v); });
      }
      return (await request<{ facets: TraceFacet[] }>(`/api/traces/facets?${params}`)).facets;
    },
    scopeUsers: async () =>
      (await request<{ users: TraceAccount[] }>('/api/traces/scope-users')).users,
    // admin only: stops the agent run behind the trace
    stop: (traceId: string) =>
      request<void>(`/api/traces/${traceId}/stop`, { method: 'POST' }),
  },
  mediaJobs: {
    list: async (offset = 0, limit = 20, filters?: { mediaType?: string; costSource?: string; userId?: string }, signal?: AbortSignal) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (filters) {
        Object.entries(filters).forEach(([k, v]) => { if (v) params.set(k, v); });
      }
      return request<{ total: number; jobs: MediaJob[] }>(`/api/media-jobs?${params}`, { signal });
    },
    // Model-comparison runs: one call = one model = one image, so the caller fans out and
    // renders each result as it lands (no server-side orchestration, no persisted experiment).
    compareModels: async () =>
      (await request<{ models: ImageCompareModel[] }>('/api/media-jobs/compare-models')).models,
    compare: (data: { prompt: string; model: string; size?: string; quality?: string }) =>
      request<ImageCompareRun>('/api/media-jobs/compare', { method: 'POST', body: JSON.stringify(data) }),
  },
  media: {
    imageEditModels: () =>
      request<ImageEditModelListResponse>('/api/media/image-edit-models'),
    imageEdit: (data: ImageEditRequest) =>
      request<ImageEditResponse>('/api/media/image-edits', { method: 'POST', body: JSON.stringify(data) }),
  },
  hubCalls: {
    list: (offset = 0, limit = 20, filters?: HubCallFilter) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (filters) {
        Object.entries(filters).forEach(([k, v]) => { if (v) params.set(k, v); });
      }
      return request<HubCallListResponse>(`/api/hub/calls?${params}`);
    },
  },
  prompts: {
    list: async (offset = 0, limit = 20) =>
      (await request<{ prompts: PromptTemplate[] }>(`/api/prompts?offset=${offset}&limit=${limit}`)).prompts,
    get: (id: string) => request<PromptTemplate>(`/api/prompts/${id}`),
    create: (data: Partial<PromptTemplate>) =>
      request<PromptTemplate>('/api/prompts', { method: 'POST', body: JSON.stringify(data) }),
    update: (id: string, data: Partial<PromptTemplate>) =>
      request<PromptTemplate>(`/api/prompts/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/prompts/${id}`, { method: 'DELETE' }),
    publish: (id: string) =>
      request<PromptTemplate>(`/api/prompts/${id}/publish`, { method: 'POST' }),
  },
  sandboxSnapshotSettings: {
    get: () =>
      request<SandboxSnapshotSettings>('/api/settings/sandbox-snapshot'),
    update: (data: SandboxSnapshotSettingsRequest) =>
      request<SandboxSnapshotSettings>('/api/settings/sandbox-snapshot', { method: 'PUT', body: JSON.stringify(data) }),
  },
  systemSettings: {
    get: () =>
      request<SystemSettings>('/api/admin/system-settings'),
    update: (data: SystemSettingsRequest) =>
      request<SystemSettings>('/api/admin/system-settings', { method: 'PUT', body: JSON.stringify(data) }),
  },
  runtime: {
    limits: () =>
      request<RuntimeLimits>('/api/admin/runtime/limits'),
    updateLimits: (data: RuntimeLimitsRequest) =>
      request<RuntimeLimits>('/api/admin/runtime/limits', { method: 'PUT', body: JSON.stringify(data) }),
    stats: () =>
      request<RuntimeStats>('/api/admin/runtime/stats'),
    pods: () =>
      request<RuntimePods>('/api/admin/runtime/pods'),
    series: (hours: number, bucketMinutes: number) =>
      request<RuntimeSeries>(`/api/admin/runtime/series/${hours}/${bucketMinutes}`),
  },
  adminSandboxes: {
    overview: () =>
      request<AdminSandboxOverview>('/api/admin/sandboxes/overview'),
    list: (params: AdminSandboxListParams = {}) => {
      const qs = new URLSearchParams();
      if (params.q) qs.set('q', params.q);
      if (params.kind) qs.set('kind', params.kind);
      if (params.status) qs.set('status', params.status);
      if (params.userId) qs.set('userId', params.userId);
      if (params.sessionId) qs.set('sessionId', params.sessionId);
      if (params.onlyAbnormal) qs.set('onlyAbnormal', 'true');
      if (params.onlyOrphan) qs.set('onlyOrphan', 'true');
      if (params.onlyOom) qs.set('onlyOom', 'true');
      const query = qs.toString();
      return request<AdminSandboxList>(`/api/admin/sandboxes${query ? `?${query}` : ''}`);
    },
    detail: (id: string) =>
      request<AdminSandboxDetail>(`/api/admin/sandboxes/${encodeURIComponent(id)}`),
    logs: (id: string, opts: { tailLines?: number; previous?: boolean } = {}) => {
      const qs = new URLSearchParams();
      if (opts.tailLines) qs.set('tailLines', String(opts.tailLines));
      if (opts.previous) qs.set('previous', 'true');
      const query = qs.toString();
      return request<AdminSandboxLogs>(`/api/admin/sandboxes/${encodeURIComponent(id)}/logs${query ? `?${query}` : ''}`);
    },
    events: (params: AdminSandboxEventsParams = {}) => {
      const qs = new URLSearchParams();
      if (params.q) qs.set('q', params.q);
      if (params.sandboxId) qs.set('sandboxId', params.sandboxId);
      if (params.sessionId) qs.set('sessionId', params.sessionId);
      if (params.userId) qs.set('userId', params.userId);
      if (params.severity) qs.set('severity', params.severity);
      if (params.failureCode) qs.set('failureCode', params.failureCode);
      if (params.eventType) qs.set('eventType', params.eventType);
      if (params.onlyFailures) qs.set('onlyFailures', 'true');
      if (params.hours) qs.set('hours', String(params.hours));
      if (params.limit) qs.set('limit', String(params.limit));
      if (params.offset) qs.set('offset', String(params.offset));
      const query = qs.toString();
      return request<AdminSandboxEventList>(`/api/admin/sandboxes/events${query ? `?${query}` : ''}`);
    },
    captureSnapshot: (id: string) =>
      request<AdminSandboxActionResult>(`/api/admin/sandboxes/${encodeURIComponent(id)}/snapshot`, { method: 'POST' }),
    renew: (id: string, extendSeconds = 3600) =>
      request<AdminSandboxActionResult>(`/api/admin/sandboxes/${encodeURIComponent(id)}/renew`, {
        method: 'POST',
        body: JSON.stringify({ extendSeconds }),
      }),
    delete: (id: string, opts: { snapshotBeforeDelete?: boolean; force?: boolean } = {}) => {
      const qs = new URLSearchParams();
      if (opts.snapshotBeforeDelete) qs.set('snapshotBeforeDelete', 'true');
      if (opts.force) qs.set('force', 'true');
      const query = qs.toString();
      return request<AdminSandboxActionResult>(`/api/admin/sandboxes/${encodeURIComponent(id)}${query ? `?${query}` : ''}`, {
        method: 'DELETE',
      });
    },
    pruneOrphans: (dryRun: boolean) =>
      request<AdminSandboxPruneResult>('/api/admin/sandboxes/prune-orphans', {
        method: 'POST',
        body: JSON.stringify({ dryRun }),
      }),
  },
  gateway: {
    listProviders: () =>
      request<ListGatewayProvidersResponse>('/api/gateway/providers'),
    routingModels: () =>
      request<{ object: string; data: { id: string; object: string; owned_by?: string }[] }>('/api/gateway/v1/models'),
    createProvider: (data: GatewayProviderRequest) =>
      request<GatewayProvider>('/api/gateway/providers', { method: 'POST', body: JSON.stringify(data) }),
    updateProvider: (id: string, data: GatewayProviderRequest) =>
      request<GatewayProvider>(`/api/gateway/providers/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    deleteProvider: (id: string, cascade?: boolean) =>
      request<void>(`/api/gateway/providers/${id}${cascade ? '?cascade=true' : ''}`, { method: 'DELETE' }),
    testProvider: (id: string) =>
      request<TestGatewayProviderResponse>(`/api/gateway/providers/${id}/test`, { method: 'POST' }),
    listModels: () =>
      request<ListGatewayModelsResponse>('/api/gateway/models'),
    listAvailableModels: () =>
      request<ListGatewayAvailableModelsResponse>('/api/gateway/models/available'),
    createModel: (data: GatewayModelRequest) =>
      request<GatewayModel>('/api/gateway/models', { method: 'POST', body: JSON.stringify(data) }),
    updateModel: (id: string, data: GatewayModelRequest) =>
      request<GatewayModel>(`/api/gateway/models/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    deleteModel: (id: string) =>
      request<void>(`/api/gateway/models/${id}`, { method: 'DELETE' }),
    setDefaultModel: (id: string) =>
      request<GatewayModel>(`/api/gateway/models/${id}/set-default`, { method: 'POST' }),
    clearDefaultModel: (id: string) =>
      request<GatewayModel>(`/api/gateway/models/${id}/clear-default`, { method: 'POST' }),
    discoverModels: (providerId: string) =>
      request<ListGatewayDiscoveredModelsResponse>(`/api/gateway/providers/${providerId}/models/discover`, { method: 'POST' }),
    importModels: (providerId: string, data: ImportGatewayModelsRequest) =>
      request<ListGatewayModelsResponse>(`/api/gateway/providers/${providerId}/models/import`, { method: 'POST', body: JSON.stringify(data) }),
    getRoutingPolicy: () =>
      request<GatewayRoutingPolicy>('/api/gateway/routing-policy'),
    updateRoutingPolicy: (data: GatewayRoutingPolicy) =>
      request<GatewayRoutingPolicy>('/api/gateway/routing-policy', { method: 'PUT', body: JSON.stringify(data) }),
    overflowStats: (windowMinutes = 60) =>
      request<GatewayOverflowStats>(`/api/gateway/routing-policy/overflow/stats?windowMinutes=${windowMinutes}`),
    disableOverflow: () =>
      request<GatewayRoutingPolicy>('/api/gateway/routing-policy/overflow/disable', { method: 'POST' }),
    previewRoute: (p: { plane: string; model: string; endpoint?: string; overflowAllowed?: boolean }) => {
      const params = new URLSearchParams({ plane: p.plane, model: p.model });
      if (p.endpoint) params.set('endpoint', p.endpoint);
      if (p.overflowAllowed !== undefined) params.set('overflowAllowed', String(p.overflowAllowed));
      return request<GatewayRoutePreview>(`/api/gateway/routing-policy/preview?${params}`);
    },
  },
  agents: {
    list: (my?: boolean, query?: string, limit?: number, page?: number, sort?: string, includeSystemDefault?: boolean, type?: string, summary?: boolean, view?: string) => {
      const params = new URLSearchParams();
      if (my !== undefined) params.set('my', String(my));
      if (query) params.set('query', query);
      if (limit) params.set('limit', String(limit));
      if (page) params.set('page', String(page));
      if (sort) params.set('sort', sort);
      if (includeSystemDefault !== undefined) params.set('include_system_default', String(includeSystemDefault));
      if (type) params.set('type', type);
      if (summary !== undefined) params.set('summary', String(summary));
      if (view) params.set('view', view);
      const qs = params.toString();
      return request<ListAgentsResponse>(`/api/agents${qs ? `?${qs}` : ''}`);
    },
    listPickers: (my?: boolean) =>
      request<ListAgentsResponse>(`/api/agents?view=picker${my ? '&my=true' : ''}`),
    listSummaries: (my?: boolean) =>
      request<ListAgentsResponse>(`/api/agents?view=summary${my ? '&my=true' : ''}`),
    get: (id: string) =>
      request<AgentDefinition>(`/api/agents/${id}`),
    create: (data: Partial<AgentDefinition>) =>
      request<AgentDefinition>('/api/agents', { method: 'POST', body: JSON.stringify(data) }),
    exportAgent: (id: string) =>
      request<AgentExportView>(`/api/agents/${id}/export`),
    importAgent: (content: string, name?: string, preview?: boolean) =>
      request<AgentImportResponse>('/api/agents/import', {
        method: 'POST',
        body: JSON.stringify({ content, name, preview }),
      }),
    update: (id: string, data: Partial<AgentDefinition>) =>
      request<AgentDefinition>(`/api/agents/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/agents/${id}`, { method: 'DELETE' }),
    publish: (id: string) =>
      request<AgentDefinition>(`/api/agents/${id}/publish`, { method: 'POST' }),
    favorites: () =>
      request<ListAgentsResponse>('/api/agents/favorites'),
    favorite: (id: string) =>
      request<void>(`/api/agents/${id}/favorite`, { method: 'POST' }),
    unfavorite: (id: string) =>
      request<void>(`/api/agents/${id}/favorite`, { method: 'DELETE' }),
    trigger: (agentId: string, input: string) =>
      request<TriggerRunResponse>(`/api/runs/agent/${agentId}/trigger`, { method: 'POST', body: JSON.stringify({ input }) }),
    runs: (agentId: string, options?: { status?: string; limit?: number }) => {
      const params = new URLSearchParams();
      if (options?.status) params.set('status', options.status);
      if (options?.limit !== undefined) params.set('limit', String(options.limit));
      const qs = params.toString();
      return request<ListRunsResponse>(`/api/runs/agent/${agentId}/list${qs ? `?${qs}` : ''}`);
    },
    getRun: (runId: string) =>
      request<AgentRunDetail>(`/api/runs/${runId}`),
    llmCall: (id: string, input: string, attachments?: { url?: string; type: string; data?: string; media_type?: string }[]) =>
      request<LLMCallResponse>(`/api/llm/${id}/call`, { method: 'POST', body: JSON.stringify({ input, attachments }) }),
    javaToSchema: (javaCode: string) =>
      request<ConvertJavaToSchemaResponse>('/api/utils/java-to-schema', { method: 'POST', body: JSON.stringify({ java_code: javaCode }) }),
    memories: (agentId: string) =>
      request<ListAgentMemoriesResponse>(`/api/agents/${agentId}/memories`),
    deleteMemory: (agentId: string, memoryId: string) =>
      request<void>(`/api/agents/${agentId}/memories/${memoryId}`, { method: 'DELETE' }),
    deleteAllMemories: (agentId: string) =>
      request<void>(`/api/agents/${agentId}/memories`, { method: 'DELETE' }),
  },
  workflows: {
    agentOptions: (
      scope: 'mine' | 'shared',
      type: 'AGENT' | 'LLM_CALL',
      query = '',
      page = 1,
      limit = 20,
      selectedId?: string,
    ) => {
      const params = new URLSearchParams({ scope, type, page: String(page), limit: String(limit) });
      if (query.trim()) params.set('query', query.trim());
      if (selectedId) params.set('selected_id', selectedId);
      return request<ListWorkflowAgentOptionsResponse>(`/api/workflows/agent-options?${params}`);
    },
    list: (my?: boolean, keyword?: string, offset?: number, limit?: number, archived?: boolean) => {
      const params = new URLSearchParams();
      if (my !== undefined) params.set('my', String(my));
      if (keyword) params.set('keyword', keyword);
      if (offset !== undefined) params.set('offset', String(offset));
      if (limit !== undefined) params.set('limit', String(limit));
      if (archived) params.set('archived', 'true');
      return request<ListWorkflowsResponse>(`/api/workflows${params.toString() ? `?${params}` : ''}`);
    },
    clone: (id: string) => request<CloneWorkflowResponse>(`/api/workflows/${id}/clone`, { method: 'POST' }),
    explore: (keyword: string, offset: number, limit: number) =>
      request<ExploreWorkflowsResponse>(
        `/api/explore/workflows?keyword=${encodeURIComponent(keyword)}&offset=${offset}&limit=${limit}`,
      ),
    create: (data: { name: string; mode?: string; graph: string }) =>
      request<WorkflowView>('/api/workflows', { method: 'POST', body: JSON.stringify(data) }),
    get: (id: string) => request<WorkflowView>(`/api/workflows/${id}`),
    update: (id: string, data: { name?: string; graph?: string }) =>
      request<WorkflowView>(`/api/workflows/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) => request<void>(`/api/workflows/${id}`, { method: 'DELETE' }),
    validate: (id: string) =>
      request<ValidateWorkflowResponse>(`/api/workflows/${id}/validate`, { method: 'POST' }),
    publish: (id: string) =>
      request<WorkflowView>(`/api/workflows/${id}/publish`, { method: 'POST' }),
    versions: (id: string) => request<ListWorkflowVersionsResponse>(`/api/workflows/${id}/versions`),
    saveVersion: (id: string) =>
      request<WorkflowVersionView>(`/api/workflows/${id}/versions`, { method: 'POST' }),
    publishVersion: (id: string, versionId: string) =>
      request<WorkflowView>(`/api/workflows/${id}/versions/${versionId}/publish`, { method: 'POST' }),
    restoreVersion: (id: string, versionId: string) =>
      request<WorkflowView>(`/api/workflows/${id}/versions/${versionId}/restore`, { method: 'POST' }),
    unpublish: (id: string) =>
      request<WorkflowView>(`/api/workflows/${id}/unpublish`, { method: 'POST' }),
    createRun: (id: string, input: string, visibility?: 'PRIVATE' | 'PUBLIC') =>
      request<CreateRunResponse>(`/api/workflows/${id}/runs`, { method: 'POST', body: JSON.stringify({ input, visibility }) }),
    runSync: (id: string, input: string, visibility?: 'PRIVATE' | 'PUBLIC') =>
      request<WorkflowRunView>(`/api/workflows/${id}/run-sync`, { method: 'POST', body: JSON.stringify({ input, visibility }) }),
    previewRun: (id: string, input: string) =>
      request<CreateRunResponse>(`/api/workflows/${id}/preview-runs`, { method: 'POST', body: JSON.stringify({ input }) }),
    runs: (id: string) => request<ListWorkflowRunsResponse>(`/api/workflows/${id}/runs`),
    getRun: (runId: string) => request<WorkflowRunView>(`/api/workflow-runs/${runId}`),
    nodeRuns: (runId: string) => request<ListNodeRunsResponse>(`/api/workflow-runs/${runId}/nodes`),
    runGraph: (runId: string) => request<WorkflowRunGraphResponse>(`/api/workflow-runs/${runId}/graph`),
    versionGraph: (versionId: string) => request<WorkflowRunGraphResponse>(`/api/workflow-versions/${versionId}/graph`),
    resume: (runId: string, body: { node_id: string; approve?: boolean; input?: string }) =>
      request<CreateRunResponse>(`/api/workflow-runs/${runId}/resume`, { method: 'POST', body: JSON.stringify(body) }),
    // resume a finished/failed run from an intermediate node: upstream is reused, the node + its forward cone re-run.
    // returns a NEW run id — the caller must re-point polling to it.
    resumeFromNode: (runId: string, nodeId: string) =>
      request<CreateRunResponse>(`/api/workflow-runs/${runId}/resume-from-node`, { method: 'POST', body: JSON.stringify({ node_id: nodeId }) }),
    export: (id: string) => request<ExportWorkflowResponse>(`/api/workflows/${id}/export`),
    import: (content: string, name?: string) =>
      request<ImportWorkflowResponse>('/api/workflows/import', { method: 'POST', body: JSON.stringify({ content, name }) }),
  },
  projects: {
    list: (offset = 0, limit = 50, archived?: boolean) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (archived !== undefined) params.set('archived', String(archived));
      return request<ListProjectsResponse>(`/api/projects?${params}`);
    },
    create: (data: { name: string; description?: string; goal?: string }) =>
      request<CreateProjectResponse>('/api/projects', { method: 'POST', body: JSON.stringify(data) }),
    get: (id: string, subjectId?: string) =>
      request<ProjectView>(`/api/projects/${id}${subjectId ? `?subject_id=${encodeURIComponent(subjectId)}` : ''}`),
    update: (id: string, data: { name?: string; description?: string; goal?: string; playbook?: string; auto_subjects?: string; report_sources?: { type: 'agent' | 'workflow'; id: string }[]; status?: string }) =>
      request<void>(`/api/projects/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    archive: (id: string) => request<void>(`/api/projects/${id}/archive`, { method: 'POST' }),
    activate: (id: string) => request<void>(`/api/projects/${id}/activate`, { method: 'POST' }),
    executions: (id: string, type?: string, offset = 0, limit = 50, subjectId?: string) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (type) params.set('type', type);
      if (subjectId) params.set('subject_id', subjectId);
      return request<ListProjectExecutionsResponse>(`/api/projects/${id}/executions?${params}`);
    },
    reports: (id: string, filter: ProjectReportFilter | string = {}, agentId?: string) => {
      // legacy positional call: reports(id, subjectId, agentId)
      const f: ProjectReportFilter = typeof filter === 'string' ? { subjectId: filter, agentId } : filter;
      const params = new URLSearchParams();
      if (f.subjectId) params.set('subject_id', f.subjectId);
      if (f.agentId) params.set('agent_id', f.agentId);
      if (f.from) params.set('from', f.from);
      if (f.to) params.set('to', f.to);
      if (f.unassigned) params.set('unassigned', 'true');
      if (f.offset !== undefined) params.set('offset', String(f.offset));
      if (f.limit !== undefined) params.set('limit', String(f.limit));
      const qs = params.toString();
      return request<ListProjectReportsResponse>(`/api/projects/${id}/reports${qs ? `?${qs}` : ''}`);
    },
    reportStats: (id: string) => request<ProjectReportStats>(`/api/projects/${id}/reports/stats`),
    // re-home a report under another subject; null = back to the unassigned bucket
    moveReport: (id: string, fileId: string, subjectId: string | null) =>
      request<void>(`/api/projects/${id}/reports/${encodeURIComponent(fileId)}/subject`, { method: 'PUT', body: JSON.stringify({ subject_id: subjectId }) }),
    renameReport: (id: string, fileId: string, fileName: string) =>
      request<void>(`/api/projects/${id}/reports/${encodeURIComponent(fileId)}?file_name=${encodeURIComponent(fileName)}`, { method: 'PUT' }),
    // deletes the file record itself (content included), not just its place in the project
    deleteReport: (id: string, fileId: string) =>
      request<void>(`/api/projects/${id}/reports/${encodeURIComponent(fileId)}`, { method: 'DELETE' }),
    uploadReport: async (id: string, subjectId: string, file: File): Promise<ProjectReport> => {
      const form = new FormData();
      form.append('file', file, file.name);
      // multipart: let the browser set Content-Type (boundary); keep the bearer token from the shared headers
      const headers = getAuthHeaders();
      delete headers['Content-Type'];
      const res = await fetch(`${BASE}/api/projects/${id}/subjects/${encodeURIComponent(subjectId)}/reports`, { method: 'POST', headers, body: form });
      if (!res.ok) throw await apiError(res);
      return res.json();
    },
    analyze: (id: string, subjectId?: string) =>
      request<AnalyzeProjectResponse>(`/api/projects/${id}/analyze`, { method: 'POST', body: JSON.stringify({ subject_id: subjectId }) }),
    report: (id: string, subjectId: string) =>
      request<void>(`/api/projects/${id}/subjects/${subjectId}/report`, { method: 'POST' }),
    resetAnalysis: (id: string, subjectId: string) =>
      request<void>(`/api/projects/${id}/subjects/${subjectId}/reset-analysis`, { method: 'POST' }),
    events: (id: string, subjectId?: string, type?: string) => {
      const params = new URLSearchParams();
      if (subjectId) params.set('subject_id', subjectId);
      if (type) params.set('type', type);
      const qs = params.toString();
      return request<ListProjectEventsResponse>(`/api/projects/${id}/events${qs ? `?${qs}` : ''}`);
    },
    resetBuiltinAgents: () =>
      request<void>('/api/projects/builtin-agents/reset', { method: 'POST' }),
    subjects: (id: string, offset = 0, limit = 12, query?: string) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (query) params.set('query', query);
      return request<ListProjectSubjectsResponse>(`/api/projects/${id}/subjects?${params}`);
    },
    createSubject: (id: string, data: { name: string; description?: string; external_link?: string }) =>
      request<CreateSubjectResponse>(`/api/projects/${id}/subjects`, { method: 'POST', body: JSON.stringify(data) }),
    updateSubject: (id: string, subjectId: string, data: { name?: string; description?: string; external_link?: string; status?: string }) =>
      request<void>(`/api/projects/${id}/subjects/${subjectId}`, { method: 'PUT', body: JSON.stringify(data) }),
    deleteSubject: (id: string, subjectId: string) =>
      request<void>(`/api/projects/${id}/subjects/${subjectId}`, { method: 'DELETE' }),
    // auto-discovered proposals (status='proposed'): accept starts it, reject deletes it and
    // remembers the name, merge re-homes its material onto an existing subject
    acceptSubject: (id: string, subjectId: string) =>
      request<void>(`/api/projects/${id}/subjects/${subjectId}/accept`, { method: 'POST' }),
    rejectSubject: (id: string, subjectId: string) =>
      request<void>(`/api/projects/${id}/subjects/${subjectId}/reject`, { method: 'POST' }),
    mergeSubject: (id: string, subjectId: string, intoSubjectId: string) =>
      request<void>(`/api/projects/${id}/subjects/${subjectId}/merge`, { method: 'POST', body: JSON.stringify({ into_subject_id: intoSubjectId }) }),
    // explicit, costly rerun: clears the scan markers of material that never got attributed
    rescanUnassigned: (id: string) =>
      request<{ dropped?: number }>(`/api/projects/${id}/rescan-unassigned`, { method: 'POST' }),
    // drafts the playbook from the project's members, subjects and recent material — returns the
    // text only, saving stays an explicit update
    generatePlaybook: (id: string) =>
      request<{ playbook: string }>(`/api/projects/${id}/playbook/generate`, { method: 'POST' }),
    stats: (id: string, subjectId?: string) =>
      request<ProjectStatsView>(`/api/projects/${id}/stats${subjectId ? `?subject_id=${encodeURIComponent(subjectId)}` : ''}`),
    members: (id: string) => request<ListProjectMembersResponse>(`/api/projects/${id}/members`),
    memberOptions: (id: string) => request<ListProjectMembersResponse>(`/api/projects/${id}/member-options`),
    addMember: (id: string, type: 'agent' | 'workflow', memberId: string) =>
      request<void>(`/api/projects/${id}/members`, { method: 'POST', body: JSON.stringify({ type, id: memberId }) }),
    removeMember: (id: string, type: 'agent' | 'workflow', memberId: string) =>
      request<void>(`/api/projects/${id}/members/${type}/${memberId}`, { method: 'DELETE' }),
    timeline: (id: string, subjectId?: string) =>
      request<ListTimelineResponse>(`/api/projects/${id}/timeline${subjectId ? `?subject_id=${encodeURIComponent(subjectId)}` : ''}`),
  },
  utils: {
    generate: (data: { system_prompt: string; user_prompt: string }) =>
      request<{ output: string }>('/api/utils/generate', { method: 'POST', body: JSON.stringify(data) }),
  },
  systemPrompts: {
    list: async (offset = 0, limit = 20) =>
      (await request<{ prompts: SystemPrompt[] }>(`/api/system-prompts?offset=${offset}&limit=${limit}`)).prompts,
    get: (promptId: string) =>
      request<SystemPrompt>(`/api/system-prompts/${promptId}`),
    create: (data: { name: string; description?: string; content: string; tags?: string[] }) =>
      request<SystemPrompt>('/api/system-prompts', { method: 'POST', body: JSON.stringify(data) }),
    update: (promptId: string, data: { name?: string; description?: string; content?: string; tags?: string[]; changelog?: string }) =>
      request<SystemPrompt>(`/api/system-prompts/${promptId}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (promptId: string) =>
      request<void>(`/api/system-prompts/${promptId}`, { method: 'DELETE' }),
    versions: async (promptId: string) =>
      (await request<{ versions: SystemPromptVersion[] }>(`/api/system-prompts/${promptId}/versions`)).versions,
    getVersion: (promptId: string, version: number) =>
      request<SystemPrompt>(`/api/system-prompts/${promptId}/versions/${version}`),
    test: (promptId: string, data: { model: string; userMessage: string; variables?: Record<string, string> }) =>
      request<SystemPromptTestResult>(`/api/system-prompts/${promptId}/test`, { method: 'POST', body: JSON.stringify(data) }),
  },
    skills: {
        list: (namespace?: string, sourceType?: string, q?: string, userId?: string, offset?: number, limit?: number, searchIn?: string) => {
            const params = new URLSearchParams();
            if (namespace) params.set('namespace', namespace);
            if (sourceType) params.set('source_type', sourceType);
            if (q) params.set('q', q);
            if (searchIn) params.set('search_in', searchIn);
            if (userId) params.set('user_id', userId);
            if (offset !== undefined) params.set('offset', String(offset));
            if (limit !== undefined) params.set('limit', String(limit));
            return request<ListSkillsResponse>(`/api/skills${params.toString() ? `?${params}` : ''}`);
        },
        get: (id: string) =>
            request<SkillDefinition>(`/api/skills/${id}`),
        sdkPlan: (skillIds: string[]) =>
            request<SkillSdkPlanResponse>('/api/skills/sdk-plan', {
                method: 'POST',
                body: JSON.stringify({ skill_ids: skillIds }),
            }),
        update: (id: string, data: UpdateSkillRequest) =>
            request<SkillDefinition>(`/api/skills/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
        delete: (id: string) =>
            request<void>(`/api/skills/${id}`, { method: 'DELETE' }),
        sync: (id: string) =>
            request<SkillDefinition>(`/api/skills/${id}/sync`, { method: 'POST' }),
        listNamespaces: () =>
            request<ListSkillNamespacesResponse>('/api/skill-namespaces'),
        createNamespace: (data: { name: string; description?: string }) =>
            request<SkillNamespace>('/api/skill-namespaces', { method: 'POST', body: JSON.stringify(data) }),
        transferNamespace: (id: string, data: TransferSkillNamespaceRequest) =>
            request<TransferSkillNamespaceResponse>(`/api/skills/${id}/namespace`, { method: 'PUT', body: JSON.stringify(data) }),
        download: (id: string) =>
            request<SkillDownloadResponse>(`/api/skills/${id}/download`),
        upload: async (skillFile: File, resourceFiles?: File[], skillDir?: string): Promise<SkillDefinition> => {
            const formData = new FormData();
            formData.append('skill_file', skillFile);
            if (skillDir) formData.append('skill_dir', skillDir);
            if (resourceFiles) {
                for (const f of resourceFiles) {
                    formData.append(f.name, f);
                }
            }
            const headers: Record<string, string> = { 'Accept': 'application/json' };
            const apiKey = localStorage.getItem('apiKey');
            if (apiKey) headers['Authorization'] = `Bearer ${apiKey}`;
            const res = await fetch('/api/skills/upload', { method: 'POST', headers, body: formData });
            if (!res.ok) throw await apiError(res);
            return res.json();
        },
        registerFromRepo: (repoUrl: string, branch?: string, skillPath?: string) =>
            request<{ skills: SkillDefinition[] }>('/api/skills/repo', {
                method: 'POST',
                body: JSON.stringify({ repo_url: repoUrl, branch, skill_path: skillPath }),
            }),
        getMarketplace: () =>
            request<MarketplaceListResponse>('/api/skills/marketplace'),
        getMarketplaceRepo: (repoId: string) =>
            request<MarketplaceRepoDetailResponse>(`/api/skills/marketplace/${repoId}`),
        installMarketplaceRepo: (repoId: string) =>
            request<{ skills: SkillDefinition[] }>(`/api/skills/marketplace/${repoId}/install`, { method: 'POST' }),
        deleteMarketplaceRepo: (repoId: string) =>
            request<void>(`/api/skills/marketplace/${repoId}`, { method: 'DELETE' }),
        createMarketplaceRepo: (data: { repo_url: string; branch?: string }) =>
            request<MarketplaceRepoView>('/api/skills/marketplace', { method: 'POST', body: JSON.stringify(data) }),
    },
  plugins: {
    list: (query?: string, offset?: number, limit?: number) => {
      const params = new URLSearchParams();
      if (query) params.set('query', query);
      if (offset !== undefined) params.set('offset', String(offset));
      if (limit !== undefined) params.set('limit', String(limit));
      return request<PluginRegistryListResponse>(`/api/plugins${params.toString() ? `?${params}` : ''}`);
    },
    get: (id: string) => request<PluginRegistryEntry>(`/api/plugins/${encodeURIComponent(id)}`),
    register: (data: RegisterPluginRequest) =>
      request<PluginRegistryEntry>('/api/plugins', { method: 'POST', body: JSON.stringify(data) }),
    delete: (id: string) => request<void>(`/api/plugins/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  },
  tools: {
    list: (category?: string) => {
      const params = category ? `?category=${category}` : '';
      return request<ListToolsResponse>(`/api/tools${params}`);
    },
    categories: () =>
      request<ListToolCategoriesResponse>('/api/tools/categories'),
    get: (id: string) =>
      request<ToolRegistryView>(`/api/tools/${id}`),
    createMcpServer: (data: { name: string; description?: string; category?: string; config: Record<string, string>; enabled?: boolean }) =>
      request<ToolRegistryView>('/api/tools/mcp-servers', { method: 'POST', body: JSON.stringify(data) }),
    updateMcpServer: (id: string, data: { name?: string; description?: string; category?: string; config?: Record<string, string>; raw_config?: string; enabled?: boolean }) =>
      request<ToolRegistryView>(`/api/tools/mcp-servers/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    deleteMcpServer: (id: string) =>
      request<void>(`/api/tools/mcp-servers/${id}`, { method: 'DELETE' }),
    importMcpServers: (data: { config: string; name?: string; category?: string; enabled?: boolean }) =>
      request<{ servers: ToolRegistryView[]; total: number }>('/api/tools/mcp-servers/import', { method: 'POST', body: JSON.stringify(data) }),
    enableMcpServer: (id: string) =>
      request<ToolRegistryView>(`/api/tools/mcp-servers/${id}/enable`, { method: 'PUT' }),
    disableMcpServer: (id: string) =>
      request<ToolRegistryView>(`/api/tools/mcp-servers/${id}/disable`, { method: 'PUT' }),
    listApiApps: () =>
      request<ListApiAppsResponse>('/api/tools/service-api/apps'),
    listApiAppServices: (appName: string) =>
      request<ListApiAppServicesResponse>(`/api/tools/service-api/apps/${appName}/services`),
    listMcpServerTools: (serverId: string) =>
      request<McpServerToolsResponse>(`/api/tools/mcp-servers/${serverId}/tools`),
    listBuiltinGroupTools: (groupId: string) =>
      request<BuiltinGroupToolsResponse>(`/api/tools/builtin/${groupId}/tools`),
    getMcpServerStatus: (serverId: string) =>
      request<McpServerStatusResponse>(`/api/tools/mcp-servers/${serverId}/status`),
    connectMcpServer: (serverId: string) =>
      request<McpServerStatusResponse>(`/api/tools/mcp-servers/${serverId}/connect`, { method: 'POST' }),
    testMcpServerTool: (serverId: string, toolName: string, args: string) =>
      request<TestMcpToolResponse>(`/api/tools/mcp-servers/${serverId}/test-tool`, {
        method: 'POST',
        body: JSON.stringify({ tool_name: toolName, arguments: args }),
      }),
    testServiceApiTool: (toolId: string, args: string) =>
      request<TestApiToolResponse>('/api/tools/service-api/test-tool', {
        method: 'POST',
        body: JSON.stringify({ tool_id: toolId, arguments: args }),
      }),
  },
  serviceApis: {
    list: () =>
      request<ListServiceApiResponse>('/api/service-api'),
    get: (id: string) =>
      request<ServiceApiView>(`/api/service-api/${id}`),
    create: (data: { name: string; description?: string; operator: string }) =>
      request<void>('/api/service-api', { method: 'POST', body: JSON.stringify(data) }),
    update: (id: string, data: { name?: string; enabled?: boolean; description?: string; url?: string; base_url?: string; payload?: string; service_additional?: ServiceAdditionalView[]; type_additional?: TypeAdditionalView[]; operator: string }) =>
      request<void>(`/api/service-api/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/service-api/${id}`, { method: 'DELETE' }),
    updateFromSysApi: (id: string, url: string, operator: string) =>
      request<void>(`/api/service-api/${id}/update-from-sys-api`, { method: 'PUT', body: JSON.stringify({ url, operator }) }),
    updateAllFromSysApi: (operator: string) =>
      request<void>('/api/service-api/update-all-from-sys-api', { method: 'PUT', body: JSON.stringify({ operator }) }),
    enable: (id: string, operator: string) =>
      request<void>(`/api/service-api/${id}`, { method: 'PUT', body: JSON.stringify({ enabled: true, operator }) }),
    disable: (id: string, operator: string) =>
      request<void>(`/api/service-api/${id}`, { method: 'PUT', body: JSON.stringify({ enabled: false, operator }) }),
  },
  schedules: {
    list: () =>
      request<ListSchedulesResponse>('/api/schedules'),
    listByAgent: (agentId: string) =>
      request<ListSchedulesResponse>(`/api/schedules/agent/${agentId}/list`),
    listSessionSchedules: (offset = 0, limit = 50) =>
      request<ListSessionSchedulesResponse>(`/api/schedules/sessions?offset=${offset}&limit=${limit}`),
    updateSessionSchedule: (id: string, data: { enabled: boolean }) =>
      request<SessionScheduleView>(`/api/schedules/sessions/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    create: (data: CreateScheduleRequest) =>
      request<AgentScheduleView>('/api/schedules', { method: 'POST', body: JSON.stringify(data) }),
    update: (id: string, data: UpdateScheduleRequest) =>
      request<AgentScheduleView>(`/api/schedules/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/schedules/${id}`, { method: 'DELETE' }),
    trigger: (id: string) =>
      request<TriggerRunResponse>(`/api/schedules/${id}/trigger`, { method: 'POST' }),
  },
  triggers: {
    list: (type?: string) => {
      const params = type ? `?type=${type}` : '';
      return request<ListTriggersResponse>(`/api/triggers${params}`);
    },
    get: (id: string) =>
      request<TriggerView>(`/api/triggers/${id}`),
    create: (data: CreateTriggerRequest) =>
      request<TriggerView>('/api/triggers', { method: 'POST', body: JSON.stringify(data) }),
    update: (id: string, data: UpdateTriggerRequest) =>
      request<TriggerView>(`/api/triggers/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/triggers/${id}`, { method: 'DELETE' }),
    enable: (id: string) =>
      request<TriggerView>(`/api/triggers/${id}/enable`, { method: 'POST' }),
    disable: (id: string) =>
      request<TriggerView>(`/api/triggers/${id}/disable`, { method: 'POST' }),
    rotateSecret: (id: string) =>
      request<TriggerView>(`/api/triggers/${id}/rotate-secret`, { method: 'POST' }),
  },
  channels: {
    list: () =>
      request<ListChannelsResponse>('/api/admin/channels'),
    get: (id: string) =>
      request<ChannelResponse>(`/api/admin/channels/${id}`),
    create: (data: Record<string, unknown>) =>
      request<ChannelResponse>('/api/admin/channels', { method: 'POST', body: JSON.stringify(data) }),
    update: (id: string, data: Record<string, unknown>) =>
      request<ChannelResponse>(`/api/admin/channels/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/admin/channels/${id}`, { method: 'DELETE' }),
    types: () =>
      request<ChannelTypesResponse>('/api/admin/channel-types'),
  },
  costAlerts: {
    listRules: () =>
      request<ListCostAlertRulesResponse>('/api/admin/cost-alert-rules'),
    getRule: (id: string) =>
      request<CostAlertRuleResponse>(`/api/admin/cost-alert-rules/${id}`),
    createRule: (data: Record<string, unknown>) =>
      request<CostAlertRuleResponse>('/api/admin/cost-alert-rules', { method: 'POST', body: JSON.stringify(data) }),
    updateRule: (id: string, data: Record<string, unknown>) =>
      request<CostAlertRuleResponse>(`/api/admin/cost-alert-rules/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    deleteRule: (id: string) =>
      request<void>(`/api/admin/cost-alert-rules/${id}`, { method: 'DELETE' }),
    listEvents: (params?: { ruleId?: string; dateFrom?: string; dateTo?: string; limit?: number }) => {
      const p = new URLSearchParams();
      if (params?.ruleId) p.set('ruleId', params.ruleId);
      if (params?.dateFrom) p.set('dateFrom', params.dateFrom);
      if (params?.dateTo) p.set('dateTo', params.dateTo);
      if (params?.limit) p.set('limit', String(params.limit));
      const qs = p.toString();
      return request<ListCostAlertEventsResponse>(`/api/admin/cost-alert-events${qs ? `?${qs}` : ''}`);
    },
  },
  ocg: {
    list: () =>
      request<ListOcgConfigsResponse>('/api/admin/ocg-configs'),
    get: (id: string) =>
      request<OcgConfigResponse>(`/api/admin/ocg-configs/${id}`),
    create: (data: Record<string, unknown>) =>
      request<OcgConfigResponse>('/api/admin/ocg-configs', { method: 'POST', body: JSON.stringify(data) }),
    update: (id: string, data: Record<string, unknown>) =>
      request<OcgConfigResponse>(`/api/admin/ocg-configs/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/admin/ocg-configs/${id}`, { method: 'DELETE' }),
    start: (id: string) =>
      request<OcgConfigResponse>(`/api/admin/ocg-configs/${id}/start`, { method: 'POST' }),
    stop: (id: string) =>
      request<OcgConfigResponse>(`/api/admin/ocg-configs/${id}/stop`, { method: 'POST' }),
    restart: (id: string) =>
      request<OcgConfigResponse>(`/api/admin/ocg-configs/${id}/restart`, { method: 'POST' }),
    command: (id: string, command: string) =>
      request<{ ok: boolean }>(`/api/admin/ocg-configs/${id}/command`, { method: 'POST', body: JSON.stringify({ command }) }),
    logs: (id: string, type: 'gateway' | 'terminal' = 'gateway', tail = 300) =>
      request<OcgLogsResponse>(`/api/admin/ocg-configs/${id}/logs?type=${encodeURIComponent(type)}&tail=${tail}`),
    status: (id: string) =>
      request<OcgStatusResponse>(`/api/admin/ocg-configs/${id}/status`),
  },
  datasets: {
    list: (q?: string, offset?: number, limit?: number) => {
      const params = new URLSearchParams();
      if (q) params.set('q', q);
      if (offset !== undefined) params.set('offset', String(offset));
      if (limit !== undefined) params.set('limit', String(limit));
      return request<ListDatasetsResponse>(`/api/datasets${params.toString() ? `?${params}` : ''}`);
    },
    get: (id: string) =>
      request<DatasetView>(`/api/datasets/${id}`),
    create: (data: CreateDatasetRequest) =>
      request<DatasetView>('/api/datasets', { method: 'POST', body: JSON.stringify(data) }),
    update: (id: string, data: UpdateDatasetRequest) =>
      request<DatasetView>(`/api/datasets/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    delete: (id: string) =>
      request<void>(`/api/datasets/${id}`, { method: 'DELETE' }),
    records: (id: string, filters?: DatasetRecordFilter) => {
      const params = new URLSearchParams();
      if (filters) {
        Object.entries(filters).forEach(([k, v]) => { if (v !== undefined && v !== null) params.set(k, String(v)); });
      }
      const qs = params.toString();
      return request<ListDatasetRecordsResponse>(`/api/datasets/${id}/records${qs ? `?${qs}` : ''}`);
    },
  },
  forYou: {
    dashboard: () =>
      request<ForYouDashboard>('/api/for-you'),
    listReports: () =>
      request<{ reports: ForYouReport[] }>('/api/for-you/reports'),
    createReport: (data: { title: string; content?: string; type?: string; tags?: string[] }) =>
      request<{ report: ForYouReport }>('/api/for-you/reports', { method: 'POST', body: JSON.stringify(data) }),
    updateReport: (id: string, data: { title?: string; content?: string; type?: string; tags?: string[] }) =>
      request<{ report: ForYouReport }>(`/api/for-you/reports/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    deleteReport: (id: string) =>
      request<{ deleted: boolean }>(`/api/for-you/reports/${id}`, { method: 'DELETE' }),
    listTodos: () =>
      request<{ todos: ForYouTodo[] }>('/api/for-you/todos'),
    createTodo: (data: { title: string; description?: string; priority?: string; due_date?: string }) =>
      request<{ todo: ForYouTodo }>('/api/for-you/todos', { method: 'POST', body: JSON.stringify(data) }),
    updateTodo: (id: string, data: { title?: string; description?: string; completed?: boolean; priority?: string; due_date?: string }) =>
      request<{ todo: ForYouTodo }>(`/api/for-you/todos/${id}`, { method: 'PUT', body: JSON.stringify(data) }),
    deleteTodo: (id: string) =>
      request<{ deleted: boolean }>(`/api/for-you/todos/${id}`, { method: 'DELETE' }),
    listFiles: () =>
      request<{ files: ForYouFile[] }>('/api/for-you/files'),
    tokenUsage: (range?: string, from?: string, to?: string) => {
        const params = new URLSearchParams();
        if (from && to) {
          params.set('from', from);
          params.set('to', to);
        } else if (range) {
          params.set('range', range);
        } else {
          params.set('range', '7d');
        }
        return request<ForYouTokenUsage>(`/api/for-you/token-usage?${params.toString()}`);
      },
  },
  reports: {
    list: (offset = 0, limit = 20) =>
      request<ListReportsResponse>(`/api/reports?offset=${offset}&limit=${limit}`),
    get: (id: string) =>
      request<ReportView>(`/api/reports/${encodeURIComponent(id)}`),
    data: (id: string, params?: {
      parameters_json?: string;
      range_kind?: string; days?: number; from?: string; to?: string;
      page_size?: number; offset?: number; refresh?: boolean;
    }) => {
      const qs = new URLSearchParams();
      if (params?.parameters_json) qs.set('parameters_json', params.parameters_json);
      if (params?.range_kind) qs.set('range_kind', params.range_kind);
      if (params?.days !== undefined) qs.set('days', String(params.days));
      if (params?.from) qs.set('from', params.from);
      if (params?.to) qs.set('to', params.to);
      if (params?.page_size !== undefined) qs.set('page_size', String(params.page_size));
      if (params?.offset !== undefined) qs.set('offset', String(params.offset));
      if (params?.refresh) qs.set('refresh', 'true');
      const suffix = qs.toString() ? `?${qs}` : '';
      return request<ReportDataView>(`/api/reports/${encodeURIComponent(id)}/data${suffix}`);
    },
    delete: (id: string, expectedRevision: number, expectedLayoutRevision?: number) => {
      const qs = new URLSearchParams({ expected_revision: String(expectedRevision) });
      if (expectedLayoutRevision !== undefined) qs.set('expected_layout_revision', String(expectedLayoutRevision));
      return request<{ deleted: boolean }>(`/api/reports/${encodeURIComponent(id)}?${qs}`, { method: 'DELETE' });
    },
    pins: {
      layout: () =>
        request<ReportPinsView>('/api/for-you/report-pins'),
      pin: (data: { report_id: string; width?: string; expected_layout_revision: number }) =>
        request<ReportPinView>('/api/for-you/report-pins', { method: 'POST', body: JSON.stringify(data) }),
      unpin: (pinId: string, expectedLayoutRevision: number) =>
        request<{ deleted: boolean }>(`/api/for-you/report-pins/${encodeURIComponent(pinId)}?expected_layout_revision=${expectedLayoutRevision}`, { method: 'DELETE' }),
      reorder: (expectedLayoutRevision: number, items: { pin_id: string; width?: string }[]) =>
        request<ReportPinsView>('/api/for-you/report-pins/layout', {
          method: 'PUT',
          body: JSON.stringify({ expected_layout_revision: expectedLayoutRevision, items }),
        }),
      data: (data: {
        pin_ids: string[]; range_kind?: string; days?: number; from?: string; to?: string;
        page_size?: number; offset?: number; refresh?: boolean;
      }) =>
        request<ReportPinsDataResponse>('/api/for-you/report-pins/data', { method: 'POST', body: JSON.stringify(data) }),
    },
  },
  adminAnalytics: {
    global: (params: AnalyticsParams) => {
      const qs = buildAnalyticsParams(params);
      return request<AnalyticsGlobal>(`/api/admin/analytics/global?${qs}`);
    },
    trend: async (params: AnalyticsParams) => {
      const qs = buildAnalyticsParams(params);
      return (await request<{ points: TrendPoint[] }>(`/api/admin/analytics/trend?${qs}`)).points;
    },
    bySource: (params: AnalyticsParams) => {
      const qs = buildAnalyticsParams(params);
      return request<DimensionAnalytics>(`/api/admin/analytics/by-source?${qs}`);
    },
    byAgent: (params: AnalyticsParams) => {
      const qs = buildAnalyticsParams(params);
      return request<DimensionAnalytics>(`/api/admin/analytics/by-agent?${qs}`);
    },
    byUser: (params: AnalyticsParams) => {
      const qs = buildAnalyticsParams(params);
      return request<DimensionAnalytics>(`/api/admin/analytics/by-user?${qs}`);
    },
    byProvider: (params: AnalyticsParams) => {
      const qs = buildAnalyticsParams(params);
      return request<DimensionAnalytics>(`/api/admin/analytics/by-provider?${qs}`);
    },
    byModel: (params: AnalyticsParams) => {
      const qs = buildAnalyticsParams(params);
      return request<DimensionAnalytics>(`/api/admin/analytics/by-model?${qs}`);
    },
    dimensionTrend: async (dimension: AnalyticsDimension, params: AnalyticsParams & { keys: string }) => {
      const qs = buildAnalyticsParams(params);
      return (await request<{ points: DimensionTrendPoint[] }>(`/api/admin/analytics/${dimension}/trend?${qs}&keys=${encodeURIComponent(params.keys)}`)).points;
    },
    llmMetrics: (params: { minutes?: number; bucketMinutes?: number; from?: string; to?: string }) => {
      const qs = new URLSearchParams();
      if (params.minutes !== undefined) qs.set('minutes', String(params.minutes));
      if (params.from !== undefined) qs.set('from', params.from);
      if (params.to !== undefined) qs.set('to', params.to);
      if (params.bucketMinutes !== undefined) qs.set('bucket_minutes', String(params.bucketMinutes));
      const suffix = qs.toString() ? `?${qs}` : '';
      return request<LlmMetrics>(`/api/admin/analytics/llm-metrics${suffix}`);
    },
  },
  artifacts: {
    listMy: (offset = 0, limit = 20, agentId?: string) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (agentId) params.set('agent_id', agentId);
      return request<ListMyArtifactsResponse>(`/api/artifacts/my?${params}`);
    },
    listShared: (offset = 0, limit = 20, name?: string, userId?: string, agentId?: string) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (name) params.set('name', name);
      if (userId) params.set('user_id', userId);
      if (agentId) params.set('agent_id', agentId);
      return request<ListSharedArtifactsResponse>(`/api/artifacts/shared?${params}`);
    },
    listSharedUsers: () =>
      request<ListSharedArtifactUsersResponse>('/api/artifacts/shared/users'),
  },
  notifications: {
    list: (category?: string, status?: string, offset = 0, limit = 20) => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (category) params.set('category', category);
      if (status) params.set('status', status);
      return request<ListNotificationsResponse>(`/api/notifications?${params}`);
    },
    unreadCount: () =>
      request<UnreadCountResponse>('/api/notifications/unread-count'),
    markRead: (id: string) =>
      request<void>(`/api/notifications/${id}/read`, { method: 'POST' }),
    markAllRead: () =>
      request<void>('/api/notifications/read-all', { method: 'POST' }),
  },
  experiments: {
    listRuns: (agentId?: string, skip = 0, limit = 10) => {
      const params = new URLSearchParams({ skip: String(skip), limit: String(limit) });
      if (agentId) params.set('agentId', agentId);
      return request<ListExperimentRunsResponse>(`/api/memory-experiments/runs?${params}`);
    },
    getRun: (id: string) => request<ExperimentRun>(`/api/memory-experiments/runs/${id}`),
    listConfigs: (skip = 0, limit = 10) => {
      const params = new URLSearchParams({ skip: String(skip), limit: String(limit) });
      return request<ListExperimentConfigsResponse>(`/api/memory-experiments/configs?${params}`);
    },
    getConfig: (agentId: string) => request<AgentMemoryExperimentConfig>(`/api/agents/${agentId}/memory-experiment-config`),
    saveConfig: (agentId: string, data: AgentMemoryExperimentConfig) =>
      request<AgentMemoryExperimentConfig>(`/api/agents/${agentId}/memory-experiment-config`, {
        method: 'PUT',
        body: JSON.stringify(data),
      }),
    deleteConfig: (agentId: string) =>
      request<{ ok: true }>(`/api/agents/${agentId}/memory-experiment-config`, { method: 'DELETE' }),
  },
  replay: {
    // omit both ids to create a blank (playground) experiment
    create: (traceId?: string, spanId?: string) =>
      request<ReplayExperiment>('/api/replay-experiments', {
        method: 'POST',
        body: JSON.stringify({ trace_id: traceId, span_id: spanId }),
      }),
    list: (agentId?: string, offset = 0, limit = 20, origin?: 'SPAN' | 'BLANK') => {
      const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
      if (agentId) params.set('agentId', agentId);
      if (origin) params.set('origin', origin);
      return request<ListReplayExperimentsResponse>(`/api/replay-experiments?${params}`);
    },
    get: (id: string) => request<ReplayExperiment>(`/api/replay-experiments/${id}`),
    update: (id: string, data: { draft_request?: string; note?: string }) =>
      request<ReplayExperiment>(`/api/replay-experiments/${id}`, {
        method: 'PUT',
        body: JSON.stringify(data),
      }),
    delete: (id: string) =>
      request<void>(`/api/replay-experiments/${id}`, { method: 'DELETE' }),
    createRun: (id: string, data: { request: string; model?: string; temperature?: number; reasoning_effort?: string; sample_count?: number; label?: string }) =>
      request<CreateReplayRunResponse>(`/api/replay-experiments/${id}/runs`, {
        method: 'POST',
        body: JSON.stringify(data),
      }),
    getRun: (id: string, runId: string) =>
      request<ReplayRun>(`/api/replay-experiments/${id}/runs/${runId}`),
    cancelRun: (id: string, runId: string) =>
      request<void>(`/api/replay-experiments/${id}/runs/${runId}/cancel`, { method: 'POST' }),
  },
};

export interface TriggerView {
  id: string;
  name: string;
  description: string;
  type: string;
  enabled: boolean;
  config: Record<string, string>;
  webhook_url?: string;
  action_type: string;
  action_config: Record<string, string>;
  last_triggered_at: string;
  created_at: string;
  updated_at: string;
}

export interface ListTriggersResponse {
  triggers: TriggerView[];
  total: number;
}

export interface CreateTriggerRequest {
  name: string;
  description?: string;
  type: string;
  config?: Record<string, string>;
  action_type: string;
  action_config?: Record<string, string>;
}

export interface UpdateTriggerRequest {
  name?: string;
  description?: string;
  enabled?: boolean;
  config?: Record<string, string>;
  action_type?: string;
  action_config?: Record<string, string>;
}

export interface SchemaFieldView {
  name: string;
  type: string;
  label: string;
}

export interface DatasetView {
  id: string;
  name: string;
  description: string;
  type?: string;
  schema: SchemaFieldView[];
  created_at: string;
  created_by: string;
  updated_at: string;
}

export interface ListDatasetsResponse {
  datasets: DatasetView[];
  total: number;
}

export interface CreateDatasetRequest {
  name: string;
  description?: string;
  type?: string;
  schema: SchemaFieldView[];
}

export interface UpdateDatasetRequest {
  name?: string;
  description?: string;
  type?: string;
  schema?: SchemaFieldView[];
}

export interface DatasetRecordView {
  id: string;
  run_id: string;
  session_id: string;
  agent_id: string;
  run_started_at: string;
  data: string;
  user_id: string;
  created_by: string;
  created_at: string;
  updated_at: string;
  updated_by: string;
}

export interface ListDatasetRecordsResponse {
  records: DatasetRecordView[];
  total: number;
}

export interface DatasetRecordFilter {
  from?: string;
  to?: string;
  fields?: string;
  limit?: number;
  offset?: number;
  agent_id?: string;
}

// --- For You types ---

export interface ForYouDashboard {
  report_count: number;
  todo_count: number;
  active_todo_count: number;
  file_count: number;
  recent_sessions: ForYouSession[];
  recent_reports: ForYouReport[];
  active_todos: ForYouTodo[];
  recent_files: ForYouFile[];
}

export interface ForYouSession {
  id: string;
  user_id: string;
  agent_id: string;
  source: string;
  title: string;
  message_count: number;
  created_at: string;
  last_message_at: string | null;
}

export interface ForYouReport {
  id: string;
  user_id: string;
  title: string;
  content: string | null;
  type: string;
  tags: string[];
  created_at: string;
  updated_at: string;
}

export interface ForYouTodo {
  id: string;
  user_id: string;
  title: string;
  description: string;
  completed: boolean;
  priority: string;
  due_date: string | null;
  created_at: string;
  updated_at: string;
}

export interface ForYouFile {
  id: string;
  user_id: string;
  file_name: string;
  content_type: string;
  size: number;
  created_at: string;
}

export interface ForYouTokenUsage {
  total_input_tokens: number;
  total_output_tokens: number;
  total_tokens: number;
  total_cached_tokens: number;
  total_cost_usd: number;
  daily: DailyTokenUsage[];
  hourly?: HourlyTokenUsage[];
  models?: ForYouModelUsage[];
  media?: ForYouMediaUsage;
}

export interface ForYouModelUsage {
  model: string;
  call_count: number;
  input_tokens: number;
  output_tokens: number;
  total_tokens: number;
  cached_tokens: number;
  cost_usd: number;
}

export interface ForYouMediaUsage {
  available: boolean;
  image_jobs: number;
  image_count: number;
  image_cost_usd: number;
  image_unpriced_jobs: number;
  video_jobs: number;
  video_seconds: number;
  video_unknown_duration_jobs: number;
  video_cost_usd: number;
  video_unpriced_jobs: number;
  total_cost_usd: number;
  daily: ForYouMediaBucket[];
  hourly?: ForYouMediaBucket[];
  models: ForYouMediaModelUsage[];
}

export interface ForYouMediaBucket {
  bucket: string;
  image_jobs: number;
  image_count: number;
  image_cost_usd: number;
  image_unpriced_jobs: number;
  video_jobs: number;
  video_seconds: number;
  video_unknown_duration_jobs: number;
  video_cost_usd: number;
  video_unpriced_jobs: number;
  total_cost_usd: number;
}

export interface ForYouMediaModelUsage {
  model: string;
  media_type: string;
  job_count: number;
  image_count: number;
  video_seconds: number;
  unknown_duration_jobs: number;
  cost_usd: number;
  unpriced_jobs: number;
}

export interface DailyTokenUsage {
  date: string;
  input_tokens: number;
  output_tokens: number;
  total_tokens: number;
  cached_tokens: number;
  cost_usd: number;
}

export interface HourlyTokenUsage {
  hour: string;
  input_tokens: number;
  output_tokens: number;
  total_tokens: number;
  cached_tokens: number;
  cost_usd: number;
}

// --- Report types ---

export interface ReportView {
  id: string;
  title: string;
  description?: string | null;
  created_by?: string | null;
  owned?: boolean;
  revision: number;
  spec_version: number;
  engine_version: number;
  dataset_id: string;
  dataset_name?: string | null;
  display_type?: string | null;
  spec_json?: string | null;
  parameter_options_json?: string | null;
  pin_id?: string | null;
  pin_width?: string | null;
  created_at?: string | null;
  updated_at?: string | null;
}

export interface ListReportsResponse {
  reports: ReportView[];
  total: number;
}

export interface ReportColumnView {
  name: string;
  type: string;
  label?: string | null;
}

export interface ReportDataView {
  report_id?: string | null;
  report_revision?: number | null;
  spec_version?: number | null;
  components?: ReportComponentDataView[] | null;
  status: string;
  from_inclusive?: string | null;
  to_exclusive?: string | null;
  timezone?: string | null;
  columns_json: string;
  rows_json: string;
  matched_record_count?: number | null;
  invalid_value_count?: number | null;
  source_time?: string | null;
  source_updated_at?: string | null;
  evaluated_at?: string | null;
  freshness_status?: string | null;
  has_more?: boolean | null;
}

export interface ReportComponentDataView {
  id: string;
  title?: string | null;
  display_type?: string | null;
  status: string;
  from_inclusive?: string | null;
  to_exclusive?: string | null;
  timezone?: string | null;
  columns_json: string;
  rows_json: string;
  matched_record_count?: number | null;
  invalid_value_count?: number | null;
  source_time?: string | null;
  source_updated_at?: string | null;
  evaluated_at?: string | null;
  freshness_status?: string | null;
  has_more?: boolean | null;
}

export interface ReportPinView {
  id: string;
  report_id: string;
  position: number;
  width: string;
  title?: string | null;
  display_type?: string | null;
  display_json?: string | null;
  dataset_id?: string | null;
  report_revision?: number | null;
  updated_at?: string | null;
}

export interface ReportPinsView {
  layout_revision: number;
  pins: ReportPinView[];
}

export interface ReportPinDataView {
  pin_id?: string | null;
  report_id?: string | null;
  data?: ReportDataView | null;
  error_code?: string | null;
  error_message?: string | null;
}

export interface ReportPinsDataResponse {
  items: ReportPinDataView[];
}

// --- Admin Analytics types ---

export interface AnalyticsGlobal {
  totalInputTokens: number;
  totalOutputTokens: number;
  totalTokens: number;
  totalCachedTokens: number;
  totalCostUsd: number;
  totalCalls: number;
  avgTokensPerCall: number;
  avgCostPerCall: number;
  maxTokensPerCall: number;
  maxCostPerCall: number;
  p90TokensPerCall: number;
  prevTotalTokens: number | null;
  prevTotalCostUsd: number | null;
}

export interface TrendPoint {
  timestamp: string;
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
  costUsd: number;
  callCount: number;
}

export interface DimensionTrendPoint extends TrendPoint {
  key: string;
}

export interface DimensionItem {
  key: string;
  label: string;
  inputTokens: number;
  outputTokens: number;
  totalTokens: number;
  cachedTokens: number;
  costUsd: number;
  callCount: number;
  avgInputTokens: number;
  avgOutputTokens: number;
  avgTotalTokens: number;
  avgCostUsd: number;
  maxTotalTokens: number;
  maxCostUsd: number;
  p90TotalTokens: number;
  tokenShare: number;
  costShare: number;
}

export interface DimensionAnalytics {
  items: DimensionItem[];
  totals: AnalyticsGlobal;
}

export type AnalyticsMode = 'history' | 'realtime';
export type AnalyticsDimension = 'source' | 'agent' | 'user' | 'provider' | 'model';

export interface AnalyticsParams {
  mode: AnalyticsMode;
  range?: string;
  from?: string;
  to?: string;
  sort?: string;
}

export interface LlmThroughputPoint {
  bucketStart: string;
  calls: number;
  errors: number;
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
  costUsd: number;
  callMs: number;
  ttftMs: number;
  streamMs: number;
  thinkMs: number;
}

export interface LlmModelMetrics {
  model: string;
  calls: number;
  errors: number;
  callsWithTtft: number;
  callsWithDecode: number;
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
  costUsd: number;
  avgTtftMs: number | null;
  p50TtftMs: number | null;
  p95TtftMs: number | null;
  avgDurationMs: number | null;
  p50DurationMs: number | null;
  p95DurationMs: number | null;
  avgOutputTokensPerSecond: number | null;
  p50OutputTokensPerSecond: number | null;
  p95OutputTokensPerSecond: number | null;
  avgTpotMs: number | null;
  p50TpotMs: number | null;
  p95TpotMs: number | null;
  totalDurationMs: number;
  totalTtftMs: number;
  totalStreamMs: number;
  totalThinkMs: number;
}

export interface LlmMetrics {
  windowMinutes: number;
  bucketMinutes: number;
  points: LlmThroughputPoint[];
  models: LlmModelMetrics[];
}

// --- Artifacts ---

export interface MyArtifactView {
  id: string;
  file_name: string;
  content_type: string;
  size: number;
  created_at: string;
  session_id?: string;
  session_title?: string;
}

export interface ListMyArtifactsResponse {
  total: number;
  artifacts: MyArtifactView[];
}

export interface SharedArtifactView {
  id: string;
  file_name: string;
  content_type: string;
  size: number;
  user_id: string;
  created_at: string;
  shared_at: string;
}

export interface ListSharedArtifactsResponse {
  total: number;
  artifacts: SharedArtifactView[];
}

export interface SharedArtifactUserView {
  user_id: string;
  name: string;
}

export interface ListSharedArtifactUsersResponse {
  users: SharedArtifactUserView[];
}

// Channel types

export interface ChannelView {
  channelId: string;
  channelType: string;
  mode: string;
  enabled: boolean;
  requireAuth: boolean;
  agentId: string;
  userId: string | null;
  sessionTtlMinutes: number;
  webhookUrl: string;
  config: Record<string, string>;
  filterConfig: Record<string, string> | null;
}

export interface ChannelResponse {
  channel: ChannelView;
}

export interface ListChannelsResponse {
  channels: ChannelView[];
}

export interface ChannelTypeInfo {
  type: string;
  label: string;
}

export interface ChannelTypesResponse {
  types: ChannelTypeInfo[];
}

// Cost alerts

export interface CostAlertTarget {
  type: 'notification' | 'channel';
  userId?: string;
  channelId?: string;
  recipient?: string;
}

export interface CostAlertRuleView {
  id: string;
  name: string;
  enabled: boolean;
  metric: string;
  scope: string;
  scope_value: string;
  threshold: number;
  targets: string;
  created_at: string;
  updated_at: string;
}

export interface CostAlertRuleResponse {
  rule: CostAlertRuleView;
}

export interface ListCostAlertRulesResponse {
  rules: CostAlertRuleView[];
}

export interface CostAlertEventView {
  id: string;
  rule_id: string;
  rule_name: string;
  date: string;
  scope: string;
  scope_value: string;
  metric: string;
  threshold: number;
  actual_value: number;
  detail: string;
  status: string;
  created_at: string;
}

export interface ListCostAlertEventsResponse {
  events: CostAlertEventView[];
}

export type OcgSandboxStatus = 'stopped' | 'starting' | 'running' | 'error';

export interface OcgConfigView {
  id: string;
  channelId: string;
  channelName?: string;
  configJson: string;
  enabled?: boolean;
  sandboxId?: string;
  sandboxIp?: string;
  sandboxStatus: OcgSandboxStatus;
  createdAt?: string;
  updatedAt?: string;
}

export interface OcgConfigResponse {
  config: OcgConfigView;
}

export interface ListOcgConfigsResponse {
  configs: OcgConfigView[];
}

export interface OcgStatusResponse {
  status: OcgSandboxStatus;
  sandboxId?: string;
  sandboxIp?: string;
}

export interface OcgLogsResponse {
  logs: string;
}

