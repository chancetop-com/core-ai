import { ApiRequestError, getAuthHeaders } from './client';

export type KnowledgeVisibility = 'PRIVATE' | 'PUBLIC';
export type KnowledgeBaseStatus = 'ACTIVE' | 'ARCHIVED';
export type KnowledgeRole = 'OWNER' | 'ADMIN' | 'EDITOR' | 'VIEWER';
export type KnowledgeManagedBy = 'NATIVE' | 'EXTERNAL';
export type KnowledgeDocStatus = 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';
export type KnowledgeDocType = 'Process' | 'Guide' | 'Rule' | 'Reference' | 'Decision' | 'Note';
export type KnowledgeProposalPatchMode = 'CREATE' | 'APPEND' | 'REPLACE_SECTION';
export type KnowledgeProposalStatus = 'PENDING' | 'APPROVED' | 'REJECTED';

export const KNOWLEDGE_DOC_TYPES: KnowledgeDocType[] = ['Process', 'Guide', 'Rule', 'Reference', 'Decision', 'Note'];

export interface KnowledgeBaseView {
  id: string;
  name: string;
  description?: string;
  owner_user_id: string;
  visibility: KnowledgeVisibility;
  allow_cli_access: boolean;
  pinned_budget: number;
  default_stale_days?: number;
  status: KnowledgeBaseStatus;
  my_role?: KnowledgeRole;
  pinned_paths?: string[];
  created_at: string;
  updated_at: string;
}

export interface CreateKnowledgeBaseRequest {
  name: string;
  description?: string;
  visibility?: KnowledgeVisibility;
  allow_cli_access?: boolean;
  pinned_budget?: number;
  default_stale_days?: number;
}

export interface UpdateKnowledgeBaseRequest {
  name?: string;
  description?: string;
  visibility?: KnowledgeVisibility;
  allow_cli_access?: boolean;
  pinned_budget?: number;
  default_stale_days?: number;
}

export interface KnowledgeMemberView {
  user_id: string;
  role: 'VIEWER' | 'EDITOR' | 'ADMIN';
  created_by: string;
  created_at: string;
}

export interface KnowledgeDocumentSummaryView {
  id: string;
  path: string;
  title: string;
  summary?: string;
  doc_type: KnowledgeDocType | string;
  managed_by: KnowledgeManagedBy;
  status: KnowledgeDocStatus;
  version: number;
  source_url?: string;
  pinned: boolean;
  pinned_priority: number;
  stale_after?: string;
  stale: boolean;
  verified_at?: string;
  char_count: number;
  read_count: number;
  last_read_at?: string;
  updated_by: string;
  updated_at: string;
}

export interface KnowledgeDocumentView {
  id: string;
  kb_id: string;
  path: string;
  title: string;
  summary?: string;
  content: string;
  doc_type: KnowledgeDocType | string;
  managed_by: KnowledgeManagedBy;
  status: KnowledgeDocStatus;
  version: number;
  current_version: number;
  source_version?: number;
  source_url?: string;
  source_ref?: string;
  pinned: boolean;
  pinned_priority: number;
  stale_after?: string;
  stale: boolean;
  verified_by?: string;
  verified_at?: string;
  char_count: number;
  created_by: string;
  created_at: string;
  updated_by: string;
  updated_at: string;
}

export interface CreateKnowledgeDocumentRequest {
  path: string;
  title?: string;
  summary?: string;
  content: string;
  doc_type?: string;
  status?: KnowledgeDocStatus;
  stale_after?: string;
  pinned?: boolean;
  pinned_priority?: number;
  change_note?: string;
}

export interface UpdateKnowledgeDocumentRequest {
  base_version: number;
  path?: string;
  title?: string;
  summary?: string;
  content?: string;
  doc_type?: string;
  status?: KnowledgeDocStatus;
  stale_after?: string;
  clear_stale_after?: boolean;
  pinned?: boolean;
  pinned_priority?: number;
  change_note?: string;
}

export interface KnowledgeRevisionView {
  version: number;
  path: string;
  title: string;
  status: KnowledgeDocStatus;
  change_note?: string;
  source_ref?: string;
  changed_by: string;
  changed_at: string;
}

export interface KnowledgeSearchHitView {
  kb_id: string;
  doc_id: string;
  path: string;
  title: string;
  doc_version: number;
  heading_path?: string;
  snippet: string;
  snippet_start_line: number;
  snippet_end_line: number;
  section_start_line: number;
  section_end_line: number;
  score: number;
  coverage: number;
  managed_by: KnowledgeManagedBy;
  pinned: boolean;
  stale: boolean;
  stale_after?: string;
  verified_at?: string;
  citation: string;
}

export interface SearchKnowledgeResponse {
  query: string;
  parsed_terms: string[];
  hits: KnowledgeSearchHitView[];
  weak_match: boolean;
  best_coverage: number;
  hint?: string;
}

export interface KnowledgeLinkedDocumentView {
  doc_id: string;
  path: string;
  title: string;
}

export interface ReadKnowledgeResponse {
  kb_id: string;
  doc_id: string;
  path: string;
  title: string;
  doc_version: number;
  current_version: number;
  managed_by: KnowledgeManagedBy;
  untrusted: boolean;
  source_url?: string;
  stale: boolean;
  stale_after?: string;
  verified_at?: string;
  start_line: number;
  end_line: number;
  total_lines: number;
  next_start_line?: number;
  content: string;
  citation: string;
  links?: KnowledgeLinkedDocumentView[];
}

export interface KnowledgeProposalView {
  id: string;
  kb_id: string;
  patch_mode: KnowledgeProposalPatchMode;
  target_document_id?: string;
  target_path: string;
  base_version?: number;
  heading_path?: string;
  old_text?: string;
  new_text: string;
  doc_type: string;
  title?: string;
  reason: string;
  evidence_ref?: string;
  stale_after?: string;
  status: KnowledgeProposalStatus;
  proposed_by_user_id: string;
  session_id?: string;
  reviewed_by?: string;
  reviewed_at?: string;
  review_note?: string;
  created_at: string;
}

export interface CreateKnowledgeProposalRequest {
  patch_mode: KnowledgeProposalPatchMode;
  target_document_id?: string;
  target_path?: string;
  base_version?: number;
  heading_path?: string;
  old_text?: string;
  new_text: string;
  doc_type?: string;
  title?: string;
  reason: string;
  evidence_ref?: string;
  stale_after?: string;
  session_id?: string;
}

export interface ReviewKnowledgeProposalRequest {
  review_note?: string;
  confirm_shrinkage?: boolean;
}

async function request<T>(url: string, options?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    headers: getAuthHeaders(),
    ...options,
  });
  if (res.status === 401) {
    const apiKey = localStorage.getItem('apiKey');
    if (apiKey !== 'local') {
      localStorage.removeItem('apiKey');
      localStorage.removeItem('user');
      window.location.href = '/login';
    }
    throw new ApiRequestError('Unauthorized', 401);
  }
  if (!res.ok) {
    let message = `${res.status} ${res.statusText}`;
    let errorCode: string | undefined;
    try {
      const body = await res.json();
      if (body && typeof body.message === 'string' && body.message) message = body.message;
      if (body && typeof body.errorCode === 'string') errorCode = body.errorCode;
    } catch {
      // keep status text fallback
    }
    throw new ApiRequestError(message, res.status, errorCode);
  }
  const text = await res.text();
  return text ? (JSON.parse(text) as T) : (undefined as T);
}

export const knowledgeApi = {
  listBases: () =>
    request<{ bases: KnowledgeBaseView[] }>('/api/knowledge/bases'),

  createBase: (data: CreateKnowledgeBaseRequest) =>
    request<KnowledgeBaseView>('/api/knowledge/bases', {
      method: 'POST',
      body: JSON.stringify(data),
    }),

  getBase: (kbId: string) =>
    request<KnowledgeBaseView>(`/api/knowledge/bases/${encodeURIComponent(kbId)}`),

  updateBase: (kbId: string, data: UpdateKnowledgeBaseRequest) =>
    request<KnowledgeBaseView>(`/api/knowledge/bases/${encodeURIComponent(kbId)}`, {
      method: 'PUT',
      body: JSON.stringify(data),
    }),

  transferOwner: (kbId: string, userId: string) =>
    request<KnowledgeBaseView>(`/api/knowledge/bases/${encodeURIComponent(kbId)}/owner`, {
      method: 'PUT',
      body: JSON.stringify({ user_id: userId }),
    }),

  archiveBase: (kbId: string) =>
    request<KnowledgeBaseView>(`/api/knowledge/bases/${encodeURIComponent(kbId)}/archive`, {
      method: 'POST',
    }),

  deleteBase: (kbId: string) =>
    request<void>(`/api/knowledge/bases/${encodeURIComponent(kbId)}`, {
      method: 'DELETE',
    }),

  listMembers: (kbId: string) =>
    request<{ members: KnowledgeMemberView[] }>(`/api/knowledge/bases/${encodeURIComponent(kbId)}/members`),

  putMember: (kbId: string, userId: string, role: 'VIEWER' | 'EDITOR' | 'ADMIN') =>
    request<KnowledgeMemberView>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/members/${encodeURIComponent(userId)}`,
      { method: 'PUT', body: JSON.stringify({ role }) },
    ),

  deleteMember: (kbId: string, userId: string) =>
    request<void>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/members/${encodeURIComponent(userId)}`,
      { method: 'DELETE' },
    ),

  listDocuments: (kbId: string, params?: { prefix?: string; includeArchived?: boolean }) => {
    const qs = new URLSearchParams();
    if (params?.prefix) qs.set('prefix', params.prefix);
    if (params?.includeArchived) qs.set('include_archived', 'true');
    const query = qs.toString();
    return request<{ documents: KnowledgeDocumentSummaryView[] }>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/documents${query ? `?${query}` : ''}`,
    );
  },

  createDocument: (kbId: string, data: CreateKnowledgeDocumentRequest) =>
    request<KnowledgeDocumentView>(`/api/knowledge/bases/${encodeURIComponent(kbId)}/documents`, {
      method: 'POST',
      body: JSON.stringify(data),
    }),

  getDocument: (kbId: string, docId: string, version?: number) => {
    const qs = version !== undefined ? `?version=${version}` : '';
    return request<KnowledgeDocumentView>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/documents/${encodeURIComponent(docId)}${qs}`,
    );
  },

  updateDocument: (kbId: string, docId: string, data: UpdateKnowledgeDocumentRequest) =>
    request<KnowledgeDocumentView>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/documents/${encodeURIComponent(docId)}`,
      { method: 'PUT', body: JSON.stringify(data) },
    ),

  verifyDocument: (kbId: string, docId: string) =>
    request<KnowledgeDocumentView>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/documents/${encodeURIComponent(docId)}/verify`,
      { method: 'POST' },
    ),

  archiveDocument: (kbId: string, docId: string) =>
    request<void>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/documents/${encodeURIComponent(docId)}`,
      { method: 'DELETE' },
    ),

  listRevisions: (kbId: string, docId: string) =>
    request<{ revisions: KnowledgeRevisionView[] }>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/documents/${encodeURIComponent(docId)}/revisions`,
    ),

  search: (kbId: string, params: { q: string; prefix?: string; excludeDocId?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    qs.set('q', params.q);
    if (params.prefix) qs.set('prefix', params.prefix);
    if (params.excludeDocId) qs.set('exclude_doc_id', params.excludeDocId);
    if (params.limit !== undefined) qs.set('limit', String(params.limit));
    return request<SearchKnowledgeResponse>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/search?${qs.toString()}`,
    );
  },

  read: (kbId: string, params: { docId?: string; path?: string; version?: number; startLine?: number; maxLines?: number }) => {
    const qs = new URLSearchParams();
    if (params.docId) qs.set('doc_id', params.docId);
    if (params.path) qs.set('path', params.path);
    if (params.version !== undefined) qs.set('version', String(params.version));
    if (params.startLine !== undefined) qs.set('start_line', String(params.startLine));
    if (params.maxLines !== undefined) qs.set('max_lines', String(params.maxLines));
    return request<ReadKnowledgeResponse>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/read?${qs.toString()}`,
    );
  },

  listProposals: (kbId: string, params?: { status?: KnowledgeProposalStatus; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.status) qs.set('status', params.status);
    if (params?.limit !== undefined) qs.set('limit', String(params.limit));
    const query = qs.toString();
    return request<{ proposals: KnowledgeProposalView[] }>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/proposals${query ? `?${query}` : ''}`,
    );
  },

  getProposal: (kbId: string, proposalId: string) =>
    request<KnowledgeProposalView>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/proposals/${encodeURIComponent(proposalId)}`,
    ),

  createProposal: (kbId: string, data: CreateKnowledgeProposalRequest) =>
    request<KnowledgeProposalView>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/proposals`,
      { method: 'POST', body: JSON.stringify(data) },
    ),

  approveProposal: (kbId: string, proposalId: string, data?: ReviewKnowledgeProposalRequest) =>
    request<KnowledgeProposalView>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/proposals/${encodeURIComponent(proposalId)}/approve`,
      { method: 'POST', body: JSON.stringify(data ?? {}) },
    ),

  rejectProposal: (kbId: string, proposalId: string, data?: ReviewKnowledgeProposalRequest) =>
    request<KnowledgeProposalView>(
      `/api/knowledge/bases/${encodeURIComponent(kbId)}/proposals/${encodeURIComponent(proposalId)}/reject`,
      { method: 'POST', body: JSON.stringify(data ?? {}) },
    ),
};
