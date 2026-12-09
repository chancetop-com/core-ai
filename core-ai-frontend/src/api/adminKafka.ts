import { getAuthHeaders } from './client';

export type AdminKafkaPasswordAction = 'KEEP' | 'REPLACE' | 'CLEAR';

export interface AdminKafkaConfig {
  revision: number;
  enabled: boolean;
  inbound_enabled: boolean;
  outbound_enabled: boolean;
  cluster_id?: string | null;
  bootstrap_servers?: string | null;
  security_protocol: string;
  sasl_mechanism?: string | null;
  sasl_username?: string | null;
  has_sasl_password: boolean;
  request_topic?: string | null;
  result_topic?: string | null;
  consumer_group_id: string;
  default_max_pending_per_biz: number;
  default_max_inflight_per_biz: number;
  updated_by?: string | null;
  updated_at?: string | null;
}

export interface UpdateAdminKafkaConfigRequest {
  expected_revision: number;
  enabled: boolean;
  inbound_enabled: boolean;
  outbound_enabled: boolean;
  bootstrap_servers?: string | null;
  security_protocol: string;
  sasl_mechanism?: string | null;
  sasl_username?: string | null;
  password_action: AdminKafkaPasswordAction;
  sasl_password?: string | null;
  request_topic?: string | null;
  result_topic?: string | null;
  default_max_pending_per_biz?: number;
  default_max_inflight_per_biz?: number;
}

export interface TestAdminKafkaRequest {
  bootstrap_servers?: string | null;
  security_protocol: string;
  sasl_mechanism?: string | null;
  sasl_username?: string | null;
  sasl_password?: string | null;
  use_stored_password?: boolean;
  request_topic?: string | null;
  result_topic?: string | null;
}

export interface TestAdminKafkaResponse {
  ok: boolean;
  cluster_id?: string | null;
  broker_count?: number | null;
  checks: { name: string; ok: boolean; detail?: string | null }[];
  error_code?: string | null;
  error_message?: string | null;
}

export interface AdminKafkaPodStatus {
  pod_instance: string;
  desired_revision: number;
  applied_revision: number;
  inbound_phase: string;
  outbound_phase: string;
  safe_error_code?: string | null;
  heartbeat_at?: string | null;
}

export interface AdminKafkaStatus {
  desired_revision: number;
  enabled: boolean;
  inbound_enabled: boolean;
  outbound_enabled: boolean;
  pods: AdminKafkaPodStatus[];
  outbox_pending_count: number;
  outbox_blocked_count: number;
  outbox_oldest_pending_age_seconds?: number | null;
  inbox_quarantined_count: number;
  queued_invocation_count: number;
  running_invocation_count: number;
}

export interface BlockedOutboxItem {
  event_id: string;
  invocation_id: string;
  business_user_id: string;
  target_type: string;
  target_id: string;
  destination: string;
  event_type: string;
  status_label: string;
  attempts: number;
  safe_error_code?: string | null;
  created_at?: string | null;
}

export interface QuarantinedInboxItem {
  cluster_id: string;
  topic_name: string;
  partition_no: number;
  record_offset: number;
  business_user_id?: string | null;
  request_id?: string | null;
  safe_error_code?: string | null;
  payload_hash?: string | null;
  payload_preview?: string | null;
  recorded_at?: string | null;
}

export class AdminKafkaApiError extends Error {
  status: number;
  errorCode?: string;

  constructor(status: number, message: string, errorCode?: string) {
    super(message);
    this.status = status;
    this.errorCode = errorCode;
  }
}

async function kafkaRequest<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(path, {
    ...init,
    credentials: 'include',
    headers: {
      'Content-Type': 'application/json',
      ...getAuthHeaders(),
      ...(init?.headers ?? {}),
    },
  });
  if (!res.ok) {
    let message = `Request failed (${res.status})`;
    let errorCode: string | undefined;
    try {
      const body = await res.json();
      message = body.message || body.error || message;
      errorCode = body.errorCode || body.error_code;
    } catch {
      const text = await res.text().catch(() => '');
      if (text) message = text;
    }
    throw new AdminKafkaApiError(res.status, message, errorCode);
  }
  return res.json() as Promise<T>;
}

export const adminKafkaApi = {
  getConfig: () => kafkaRequest<AdminKafkaConfig>('/api/admin/async/kafka'),
  updateConfig: (data: UpdateAdminKafkaConfigRequest) =>
    kafkaRequest<AdminKafkaConfig>('/api/admin/async/kafka', {
      method: 'PUT',
      body: JSON.stringify(data),
    }),
  testConnection: (data: TestAdminKafkaRequest) =>
    kafkaRequest<TestAdminKafkaResponse>('/api/admin/async/kafka/test', {
      method: 'POST',
      body: JSON.stringify(data),
    }),
  status: () => kafkaRequest<AdminKafkaStatus>('/api/admin/async/kafka/status'),
  listBlockedOutbox: (limit = 50) =>
    kafkaRequest<{ items: BlockedOutboxItem[]; total: number }>(`/api/admin/async/outbox/blocked?limit=${limit}`),
  redriveOutbox: (payload: { event_ids?: string[]; limit?: number }) =>
    kafkaRequest<{ redriven_count: number }>('/api/admin/async/outbox/redrive', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  listQuarantinedInbox: (limit = 50) =>
    kafkaRequest<{ items: QuarantinedInboxItem[]; total: number }>(`/api/admin/async/inbox/quarantine?limit=${limit}`),
};
