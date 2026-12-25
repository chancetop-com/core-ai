import { Shield, SlidersHorizontal } from 'lucide-react';
import type { ToolRef } from '../../api/client';
import type { ApprovalWaitTimeoutAction } from '../../api/approvals';

export function isGroupToolRef(toolRef: ToolRef): boolean {
  if (toolRef.id.startsWith('api-app:') || toolRef.id.startsWith('api-service:')) return true;
  if (toolRef.type === 'MCP' && !toolRef.id.startsWith('mcp-tool:')) return true;
  return false;
}

export function isApprovalConfigurableRef(toolRef: ToolRef): boolean {
  if (toolRef.id.startsWith('api-app:') || toolRef.id.startsWith('api-service:') || toolRef.id.startsWith('api-operation:')) {
    return true;
  }
  if (toolRef.type === 'MCP' || toolRef.id.startsWith('mcp-tool:')) return true;
  return false;
}

export function isHttpsGuideUrlValid(url: string): boolean {
  const trimmed = url.trim();
  if (!trimmed) return true;
  return trimmed.startsWith('https://');
}

interface ToolApprovalConfigPanelProps {
  toolRef: ToolRef;
  displayName: string;
  onChange: (updated: ToolRef) => void;
  onClose: () => void;
}

export default function ToolApprovalConfigPanel({
  toolRef,
  displayName,
  onChange,
  onClose,
}: ToolApprovalConfigPanelProps) {
  const isGroup = isGroupToolRef(toolRef);
  const guideUrl = toolRef.approval_guide_url ?? '';
  const guideInvalid = !isHttpsGuideUrlValid(guideUrl);
  const subsetText = (toolRef.require_approval_tool_names ?? []).join(', ');

  const parseOptionalInt = (raw: string): number | null => {
    const trimmed = raw.trim();
    if (!trimmed) return null;
    const parsed = Number.parseInt(trimmed, 10);
    return Number.isFinite(parsed) && parsed > 0 ? parsed : null;
  };

  return (
    <div
      className="mt-2 mb-3 rounded-lg border p-3 text-xs space-y-2.5"
      style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)' }}
      data-testid={`approval-config-${toolRef.id}`}
    >
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-1.5 font-medium">
          <Shield size={13} style={{ color: '#f59e0b' }} />
          <span>Approval Settings: {displayName}</span>
        </div>
        <button
          type="button"
          onClick={onClose}
          className="text-[11px] px-1.5 py-0.5 rounded cursor-pointer hover:underline"
          style={{ color: 'var(--color-text-secondary)' }}
        >
          Done
        </button>
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-3 gap-2.5">
        <label className="block">
          <span className="block mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Wait timeout (seconds, blank = never expire)
          </span>
          <input
            type="number"
            min={60}
            aria-label="Wait timeout seconds"
            placeholder="Never auto-expire"
            value={toolRef.approval_wait_timeout_seconds ?? ''}
            onChange={e => onChange({
              ...toolRef,
              approval_wait_timeout_seconds: parseOptionalInt(e.target.value),
            })}
            className="w-full px-2 py-1 rounded border text-xs"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
          />
        </label>

        <label className="block">
          <span className="block mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Capability link TTL (seconds, default 86400)
          </span>
          <input
            type="number"
            min={300}
            max={604800}
            aria-label="Capability link TTL seconds"
            placeholder="86400 (24h)"
            value={toolRef.approval_token_ttl_seconds ?? ''}
            onChange={e => onChange({
              ...toolRef,
              approval_token_ttl_seconds: parseOptionalInt(e.target.value),
            })}
            className="w-full px-2 py-1 rounded border text-xs"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
          />
        </label>

        <label className="block">
          <span className="block mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            On wait timeout
          </span>
          <select
            aria-label="On wait timeout"
            value={toolRef.on_wait_timeout ?? 'TERMINATE_TIMEOUT'}
            onChange={e => onChange({
              ...toolRef,
              on_wait_timeout: e.target.value as ApprovalWaitTimeoutAction,
            })}
            className="w-full px-2 py-1 rounded border text-xs"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
          >
            <option value="TERMINATE_TIMEOUT">Terminate with TIMEOUT</option>
            <option value="REJECT_AND_CONTINUE">Reject and continue loop</option>
          </select>
        </label>
      </div>

      <label className="block">
        <span className="block mb-1" style={{ color: 'var(--color-text-secondary)' }}>
          Business guide URL (optional, https:// only)
        </span>
        <input
          type="url"
          aria-label="Business guide URL"
          placeholder="https://docs.example.com/approval-guide"
          value={guideUrl}
          onChange={e => {
            const val = e.target.value.trim();
            onChange({
              ...toolRef,
              approval_guide_url: val ? val : null,
            });
          }}
          className="w-full px-2 py-1 rounded border text-xs"
          style={{
            background: 'var(--color-bg)',
            borderColor: guideInvalid ? '#ef4444' : 'var(--color-border)',
            color: 'var(--color-text)',
          }}
        />
        {guideInvalid && (
          <span className="block mt-0.5 text-[11px]" style={{ color: '#ef4444' }}>
            Guide URL must start with https://
          </span>
        )}
      </label>

      {isGroup && (
        <label className="block">
          <span className="block mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Only require approval for tool names (comma-separated, blank = all tools in group)
          </span>
          <input
            type="text"
            aria-label="Require approval tool names"
            placeholder="e.g. issueRefund, deleteAccount"
            value={subsetText}
            onChange={e => {
              const names = e.target.value
                .split(/[,\n]/)
                .map(s => s.trim())
                .filter(Boolean);
              onChange({
                ...toolRef,
                require_approval_tool_names: names.length > 0 ? names : null,
              });
            }}
            className="w-full px-2 py-1 rounded border text-xs"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
          />
        </label>
      )}
    </div>
  );
}

export function ToolApprovalToggleBadge({
  toolRef,
  onToggle,
  onOpenConfig,
}: {
  toolRef: ToolRef;
  onToggle: () => void;
  onOpenConfig: () => void;
}) {
  const requiresApproval = toolRef.approval_mode === 'REQUIRE_APPROVAL';
  return (
    <span className="inline-flex items-center gap-0.5">
      <button
        type="button"
        onClick={onToggle}
        title={requiresApproval ? 'Requires user approval (click to disable)' : 'Auto-approved (click to require user approval)'}
        aria-label={`Requires approval for ${toolRef.id}`}
        aria-pressed={requiresApproval}
        className="inline-flex items-center gap-0.5 px-1 py-0.2 rounded text-[10px] cursor-pointer"
        style={{
          background: requiresApproval ? 'rgba(245,158,11,0.18)' : 'transparent',
          color: requiresApproval ? '#d97706' : 'var(--color-text-secondary)',
        }}
      >
        <Shield size={10} />
        <span>{requiresApproval ? 'Approval' : 'Auto'}</span>
      </button>
      {requiresApproval && (
        <button
          type="button"
          onClick={onOpenConfig}
          title="Configure approval timeout and options"
          aria-label={`Configure approval for ${toolRef.id}`}
          className="inline-flex items-center p-0.5 rounded cursor-pointer hover:opacity-80"
          style={{ color: '#d97706' }}
        >
          <SlidersHorizontal size={10} />
        </button>
      )}
    </span>
  );
}
