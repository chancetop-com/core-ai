import { useCallback, useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { RefreshCw, ShieldCheck } from 'lucide-react';
import { approvalsApi, type ToolApprovalStatus, type ToolApprovalView } from '../../api/approvals';
import StatusBadge from '../../components/StatusBadge';

const STATUS_FILTERS: { value: ToolApprovalStatus; label: string }[] = [
  { value: 'PENDING', label: 'Pending' },
  { value: 'APPROVED', label: 'Approved' },
  { value: 'REJECTED', label: 'Rejected' },
  { value: 'EXPIRED', label: 'Expired' },
  { value: 'CANCELLED', label: 'Cancelled' },
];

export default function PendingApprovalsPage() {
  const navigate = useNavigate();
  const [status, setStatus] = useState<ToolApprovalStatus>('PENDING');
  const [approvals, setApprovals] = useState<ToolApprovalView[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (selectedStatus: ToolApprovalStatus) => {
    setLoading(true);
    setError(null);
    try {
      const res = await approvalsApi.list({ status: selectedStatus, limit: 50, offset: 0 });
      setApprovals(res.approvals ?? []);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load approvals');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load(status);
  }, [load, status]);

  return (
    <div className="p-6 max-w-6xl mx-auto space-y-5">
      <div className="flex items-center justify-between gap-4 flex-wrap">
        <div>
          <h1 className="text-xl font-semibold flex items-center gap-2">
            <ShieldCheck size={20} style={{ color: '#f59e0b' }} />
            <span>Tool Approvals</span>
          </h1>
          <p className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Review and approve or reject paused agent tool calls waiting for your authorization.
          </p>
        </div>
        <button
          type="button"
          onClick={() => void load(status)}
          disabled={loading}
          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border text-xs font-medium cursor-pointer disabled:opacity-50"
          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
        >
          <RefreshCw size={13} className={loading ? 'animate-spin' : ''} />
          Refresh
        </button>
      </div>

      <div className="flex items-center gap-1.5 flex-wrap">
        {STATUS_FILTERS.map(item => {
          const active = status === item.value;
          return (
            <button
              key={item.value}
              type="button"
              onClick={() => setStatus(item.value)}
              className="px-3 py-1 rounded-lg text-xs font-medium cursor-pointer transition-colors"
              style={{
                background: active ? 'var(--color-primary-bg)' : 'var(--color-bg-secondary)',
                color: active ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                border: `1px solid ${active ? 'var(--color-primary)' : 'var(--color-border)'}`,
              }}
            >
              {item.label}
            </button>
          );
        })}
      </div>

      {error && (
        <div className="rounded-lg border px-4 py-3 text-sm"
          style={{ borderColor: 'rgba(239,68,68,0.4)', background: 'rgba(239,68,68,0.08)', color: 'var(--color-error)' }}>
          {error}
        </div>
      )}

      <div className="rounded-xl border overflow-hidden" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        {loading ? (
          <div className="p-8 text-center text-sm" style={{ color: 'var(--color-text-secondary)' }}>
            Loading approvals...
          </div>
        ) : approvals.length === 0 ? (
          <div className="p-8 text-center text-sm" style={{ color: 'var(--color-text-secondary)' }}>
            No {status.toLowerCase()} tool approvals.
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b" style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
                  <th className="px-4 py-3 font-medium">Tool</th>
                  <th className="px-4 py-3 font-medium">Host</th>
                  <th className="px-4 py-3 font-medium">Agent</th>
                  <th className="px-4 py-3 font-medium">Initiator</th>
                  <th className="px-4 py-3 font-medium">Created</th>
                  <th className="px-4 py-3 font-medium">Wait Expiry</th>
                  <th className="px-4 py-3 font-medium">Status</th>
                </tr>
              </thead>
              <tbody className="divide-y" style={{ borderColor: 'var(--color-border)' }}>
                {approvals.map(item => (
                  <tr
                    key={item.approval_id}
                    onClick={() => navigate(`/approvals/${encodeURIComponent(item.approval_id)}`)}
                    className="cursor-pointer hover:bg-[var(--color-bg-tertiary)] transition-colors"
                  >
                    <td className="px-4 py-3 font-mono font-medium" style={{ color: 'var(--color-text)' }}>
                      <div>{item.tool_name}</div>
                      <div className="text-[11px] font-normal" style={{ color: 'var(--color-text-secondary)' }}>
                        {item.tool_source_type}
                        {item.tool_namespace ? ` · ${item.tool_namespace}` : ''}
                      </div>
                    </td>
                    <td className="px-4 py-3 font-mono" style={{ color: 'var(--color-text-secondary)' }}>
                      <div>{item.host_type}</div>
                      <div className="text-[11px]">{item.host_id}</div>
                    </td>
                    <td className="px-4 py-3 font-mono" style={{ color: 'var(--color-text-secondary)' }}>
                      {item.agent_id || '-'}
                    </td>
                    <td className="px-4 py-3 font-mono" style={{ color: 'var(--color-text-secondary)' }}>
                      {item.initiator_user_id}
                    </td>
                    <td className="px-4 py-3" style={{ color: 'var(--color-text-secondary)' }}>
                      {new Date(item.created_at).toLocaleString()}
                    </td>
                    <td className="px-4 py-3" style={{ color: 'var(--color-text-secondary)' }}>
                      {item.wait_expires_at ? new Date(item.wait_expires_at).toLocaleString() : 'Never'}
                    </td>
                    <td className="px-4 py-3">
                      <StatusBadge status={item.status} />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}
