import { ApiRequestError, getAuthHeaders } from './client';

export type KnowledgeVisibility = 'PRIVATE' | 'PUBLIC';
export type KnowledgeBaseStatus = 'ACTIVE' | 'ARCHIVED';
export type KnowledgeRole = 'OWNER' | 'ADMIN' | 'EDITOR' | 'VIEWER';
export type KnowledgeManagedBy = 'NATIVE' | 'EXTERNAL';
export type KnowledgeDocStatus = 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';
export type KnowledgeDocType = 'Process' | 'Guide' | 'Rule' | 'Reference' | 'Decision' | 'Note';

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
};
