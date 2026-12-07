import { useMemo, useState, type FormEvent } from 'react';
import { AlertTriangle, ArrowDown, ArrowUp, Play, Plus, RefreshCw, Save, ShieldAlert, X } from 'lucide-react';
import type {
  GatewayModel,
  GatewayOverflowStats,
  GatewayPlaneRule,
  GatewayProvider,
  GatewayRoutePreview,
  GatewayRoutingPolicy,
} from '../../api/client';

const POOL_NAME_REGEX = /^[a-z0-9][a-z0-9-]{0,31}$/;

const SCOPED_ENDPOINTS: { value: 'chat.completions' | 'responses' | 'messages'; label: string }[] = [
  { value: 'chat.completions', label: 'chat.completions' },
  { value: 'responses', label: 'responses' },
  { value: 'messages', label: 'messages' },
];

const OVERFLOW_WINDOWS = [
  { value: 15, label: '15m' },
  { value: 60, label: '1h (60m)' },
  { value: 360, label: '6h (360m)' },
  { value: 1440, label: '24h (1440m)' },
];

const inputClass = 'w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none disabled:opacity-50 disabled:cursor-not-allowed';
const inputStyle = {
  background: 'var(--color-bg-tertiary)',
  borderColor: 'var(--color-border)',
  color: 'var(--color-text)',
};

function formatWindowLabel(minutes: number) {
  if (minutes === 60) return 'last hour';
  if (minutes % 60 === 0 && minutes >= 60) return `last ${minutes / 60}h`;
  return `last ${minutes}m`;
}

function formatTimestamp(iso: string | null) {
  if (!iso) return '-';
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return iso;
  return parsed.toLocaleString();
}

function breakerBadgeStyle(state: 'CLOSED' | 'OPEN' | 'HALF_OPEN') {
  if (state === 'OPEN') {
    return { background: 'var(--color-error-bg)', color: 'var(--color-error)' };
  }
  if (state === 'HALF_OPEN') {
    return { background: 'var(--color-warning-bg)', color: 'var(--color-warning)' };
  }
  return { background: 'var(--color-success-bg)', color: 'var(--color-success)' };
}

function stageBadgeStyle(stage: string, crossPoolOverflow: boolean) {
  if (crossPoolOverflow || stage === 'CROSS_POOL_OVERFLOW') {
    return { background: 'var(--color-warning-bg)', color: 'var(--color-warning)' };
  }
  if (stage === 'PRIMARY_POOL') {
    return { background: 'var(--color-primary-bg)', color: 'var(--color-primary)' };
  }
  return { background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' };
}

function findPlaneRule(policy: GatewayRoutingPolicy, plane: 'external' | 'agent'): GatewayPlaneRule {
  const existing = policy.planes.find(rule => rule.plane === plane);
  if (existing) return existing;
  return {
    plane,
    primaryPools: [],
    overflowEnabled: false,
    overflowPools: [],
    overflowTrigger: 'QUOTA_ONLY',
    missingModelPolicy: plane === 'agent' ? 'strict' : 'allow-official-direct',
    messagesFallbackModelId: null,
    defaultChatModelId: null,
  };
}

export function GatewayOverflowBanner({
  stats,
  windowMinutes,
  loading,
  disabling,
  onWindowChange,
  onRefresh,
  onDisableOverflow,
}: {
  stats: GatewayOverflowStats | null;
  windowMinutes: number;
  loading: boolean;
  disabling: boolean;
  onWindowChange: (minutes: number) => void;
  onRefresh: () => void;
  onDisableOverflow: () => void;
}) {
  if (!stats || stats.overflowCount <= 0) return null;
  const topReason = stats.byReason?.[0];
  const breaker = stats.circuitBreaker;

  return (
    <div
      role="alert"
      className="mb-4 rounded-lg border px-4 py-3"
      style={{
        background: 'var(--color-warning-bg)',
        borderColor: 'var(--color-warning)',
      }}>
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <div className="flex flex-wrap items-center gap-2 font-medium text-sm">
            <AlertTriangle size={16} style={{ color: 'var(--color-warning)' }} />
            <span>
              Cross-pool overflow active: {stats.overflowCount} {stats.overflowCount === 1 ? 'call' : 'calls'} in the {formatWindowLabel(stats.windowMinutes)}
            </span>
          </div>
          <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
            {topReason && (
              <span>
                Top reason: <strong style={{ color: 'var(--color-text)' }}>{topReason.reason}</strong> ({topReason.count})
              </span>
            )}
            <span>
              Last overflow: <strong style={{ color: 'var(--color-text)' }}>{formatTimestamp(stats.lastOverflowAt)}</strong>
            </span>
            {breaker && (
              <span
                className="inline-flex items-center gap-1.5"
                title="Circuit breaker state is tracked per pod (not shared across server replicas)">
                <span>Breaker (per pod):</span>
                <span
                  className="px-1.5 py-0.5 rounded font-mono font-medium"
                  style={breakerBadgeStyle(breaker.state)}>
                  {breaker.state}
                </span>
                <span>
                  {breaker.consecutiveQuotaFailures}/{breaker.threshold} failures · {breaker.openMinutes}m open
                </span>
              </span>
            )}
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <select
            aria-label="Overflow stats window"
            className="h-8 px-2 rounded-lg text-xs border outline-none"
            style={inputStyle}
            value={windowMinutes}
            onChange={e => onWindowChange(Number(e.target.value))}>
            {OVERFLOW_WINDOWS.map(option => (
              <option key={option.value} value={option.value}>{option.label}</option>
            ))}
          </select>
          <button
            type="button"
            onClick={onRefresh}
            disabled={loading}
            className="inline-flex items-center gap-1.5 h-8 px-2.5 rounded-lg text-xs font-medium cursor-pointer disabled:opacity-50"
            style={{ background: 'var(--color-bg-secondary)', color: 'var(--color-text)', border: '1px solid var(--color-border)' }}>
            <RefreshCw size={13} className={loading ? 'animate-spin' : ''} />
            Refresh
          </button>
          <button
            type="button"
            onClick={onDisableOverflow}
            disabled={disabling || !stats.overflowEnabled}
            className="inline-flex items-center gap-1.5 h-8 px-3 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-50"
            style={{ background: 'var(--color-error)' }}>
            <ShieldAlert size={13} />
            {disabling ? 'Disabling...' : stats.overflowEnabled ? 'Disable overflow' : 'Overflow disabled'}
          </button>
        </div>
      </div>
    </div>
  );
}

export function GatewayTrafficRouting({
  policy,
  loading,
  saving,
  savedNotice,
  providers,
  models,
  overflowStats,
  overflowWindowMinutes,
  overflowLoading,
  overflowDisabling,
  onPolicyChange,
  onSavePolicy,
  onOverflowWindowChange,
  onRefreshOverflow,
  onDisableOverflow,
  onPreviewRoute,
}: {
  policy: GatewayRoutingPolicy | null;
  loading: boolean;
  saving: boolean;
  savedNotice: string;
  providers: GatewayProvider[];
  models: GatewayModel[];
  overflowStats: GatewayOverflowStats | null;
  overflowWindowMinutes: number;
  overflowLoading: boolean;
  overflowDisabling: boolean;
  onPolicyChange: (policy: GatewayRoutingPolicy) => void;
  onSavePolicy: () => void;
  onOverflowWindowChange: (minutes: number) => void;
  onRefreshOverflow: () => void;
  onDisableOverflow: () => void;
  onPreviewRoute: (params: {
    plane: 'external' | 'agent';
    model: string;
    endpoint: 'chat.completions' | 'responses' | 'messages';
    overflowAllowed: boolean;
  }) => Promise<GatewayRoutePreview>;
}) {
  const [keywordInput, setKeywordInput] = useState('');
  const [previewPlane, setPreviewPlane] = useState<'external' | 'agent'>('external');
  const [previewModel, setPreviewModel] = useState('');
  const [previewEndpoint, setPreviewEndpoint] = useState<'chat.completions' | 'responses' | 'messages'>('chat.completions');
  const [previewOverflowAllowed, setPreviewOverflowAllowed] = useState(true);
  const [previewLoading, setPreviewLoading] = useState(false);
  const [previewError, setPreviewError] = useState('');
  const [previewResult, setPreviewResult] = useState<GatewayRoutePreview | null>(null);

  const knownPools = useMemo(() => {
    const set = new Set<string>(['coding', 'official']);
    providers.forEach(provider => {
      if (provider.pool?.trim()) set.add(provider.pool.trim());
    });
    return Array.from(set).sort();
  }, [providers]);

  const modelIds = useMemo(
    () => Array.from(new Set(models.map(model => model.modelId).filter(Boolean))).sort(),
    [models],
  );

  const enabledProvidersWithoutPool = useMemo(
    () => providers.filter(provider => provider.enabled !== false && !provider.pool?.trim()),
    [providers],
  );

  if (loading && !policy) {
    return (
      <div className="rounded-lg border p-10 text-center text-sm" style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
        Loading routing policy...
      </div>
    );
  }

  if (!policy) {
    return (
      <div className="rounded-lg border p-10 text-center text-sm" style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
        Routing policy unavailable.
      </div>
    );
  }

  const externalRule = findPlaneRule(policy, 'external');
  const agentRule = findPlaneRule(policy, 'agent');

  const updatePlaneRule = (plane: 'external' | 'agent', updater: (rule: GatewayPlaneRule) => GatewayPlaneRule) => {
    const current = findPlaneRule(policy, plane);
    const updated = updater(current);
    const normalized: GatewayPlaneRule = plane === 'agent'
      ? { ...updated, plane: 'agent', overflowEnabled: false, overflowPools: [] }
      : { ...updated, plane: 'external' };
    const nextPlanes: GatewayPlaneRule[] = [
      plane === 'external' ? normalized : externalRule,
      plane === 'agent' ? normalized : { ...agentRule, overflowEnabled: false, overflowPools: [] },
    ];
    onPolicyChange({ ...policy, planes: nextPlanes });
  };

  const toggleScopedEndpoint = (endpoint: string, checked: boolean) => {
    const next = checked
      ? Array.from(new Set([...policy.scopedEndpoints, endpoint]))
      : policy.scopedEndpoints.filter(item => item !== endpoint);
    onPolicyChange({ ...policy, scopedEndpoints: next });
  };

  const addKeyword = () => {
    const value = keywordInput.trim();
    if (!value) return;
    if (!policy.quotaErrorKeywords.includes(value)) {
      onPolicyChange({ ...policy, quotaErrorKeywords: [...policy.quotaErrorKeywords, value] });
    }
    setKeywordInput('');
  };

  const removeKeyword = (keyword: string) => {
    onPolicyChange({
      ...policy,
      quotaErrorKeywords: policy.quotaErrorKeywords.filter(item => item !== keyword),
    });
  };

  const submitPreview = async (e: FormEvent) => {
    e.preventDefault();
    const model = previewModel.trim();
    if (!model) return;
    setPreviewLoading(true);
    setPreviewError('');
    try {
      const result = await onPreviewRoute({
        plane: previewPlane,
        model,
        endpoint: previewEndpoint,
        overflowAllowed: previewOverflowAllowed,
      });
      setPreviewResult(result);
    } catch (err) {
      setPreviewError(err instanceof Error ? err.message : 'Failed to preview route');
    } finally {
      setPreviewLoading(false);
    }
  };

  const breakerInvalid =
    policy.overflowCircuitBreaker.consecutiveQuotaFailures <= 0
    || policy.overflowCircuitBreaker.openMinutes <= 0
    || !Number.isFinite(policy.overflowCircuitBreaker.consecutiveQuotaFailures)
    || !Number.isFinite(policy.overflowCircuitBreaker.openMinutes);

  return (
    <div className="space-y-6">
      <datalist id="gateway-routing-pools">
        {knownPools.map(pool => <option key={pool} value={pool} />)}
      </datalist>
      <datalist id="gateway-routing-models">
        {modelIds.map(id => <option key={id} value={id} />)}
      </datalist>

      <GatewayOverflowBanner
        stats={overflowStats}
        windowMinutes={overflowWindowMinutes}
        loading={overflowLoading}
        disabling={overflowDisabling}
        onWindowChange={onOverflowWindowChange}
        onRefresh={onRefreshOverflow}
        onDisableOverflow={onDisableOverflow}
      />

      {(!overflowStats || overflowStats.overflowCount <= 0) && (
        <div
          className="flex flex-wrap items-center justify-between gap-3 rounded-lg border px-4 py-2.5 text-xs"
          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
          <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
            <span>
              {overflowStats
                ? `No cross-pool overflows in the ${formatWindowLabel(overflowStats.windowMinutes)}.`
                : 'Overflow telemetry not loaded.'}
            </span>
            {overflowStats?.circuitBreaker && (
              <span
                className="inline-flex items-center gap-1.5"
                title="Circuit breaker state is tracked per pod (not shared across server replicas)">
                <span>Breaker (per pod):</span>
                <span
                  className="px-1.5 py-0.5 rounded font-mono font-medium"
                  style={breakerBadgeStyle(overflowStats.circuitBreaker.state)}>
                  {overflowStats.circuitBreaker.state}
                </span>
              </span>
            )}
          </div>
          <div className="flex items-center gap-2">
            <select
              aria-label="Overflow stats window"
              className="h-8 px-2 rounded-lg text-xs border outline-none"
              style={inputStyle}
              value={overflowWindowMinutes}
              onChange={e => onOverflowWindowChange(Number(e.target.value))}>
              {OVERFLOW_WINDOWS.map(option => (
                <option key={option.value} value={option.value}>{option.label}</option>
              ))}
            </select>
            <button
              type="button"
              onClick={onRefreshOverflow}
              disabled={overflowLoading}
              className="inline-flex items-center gap-1.5 h-8 px-2.5 rounded-lg text-xs font-medium cursor-pointer disabled:opacity-50"
              style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
              <RefreshCw size={13} className={overflowLoading ? 'animate-spin' : ''} />
              Refresh
            </button>
          </div>
        </div>
      )}

      <section className="rounded-lg border p-5 space-y-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h3 className="text-sm font-semibold">Routing Policy</h3>
            <p className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
              Route external developer traffic and server-side agents through separate provider pools.
            </p>
          </div>
          <label className="inline-flex items-center gap-2.5 px-3 py-2 rounded-lg text-sm font-medium cursor-pointer" style={{ background: 'var(--color-bg-tertiary)' }}>
            <input
              type="checkbox"
              checked={policy.enabled}
              onChange={e => onPolicyChange({ ...policy, enabled: e.target.checked })}
            />
            <span>Enable routing policy</span>
          </label>
        </div>

        {enabledProvidersWithoutPool.length > 0 && (
          <div
            className="rounded-lg px-3 py-2 text-xs"
            style={{ background: 'var(--color-warning-bg)', color: 'var(--color-text)' }}>
            Assign a routing pool in the Providers tab before enabling the policy. Unassigned enabled providers:{' '}
            <span className="font-medium">{enabledProvidersWithoutPool.map(p => p.name).join(', ')}</span>.
          </div>
        )}

        <div>
          <span className="block text-xs font-medium mb-2" style={{ color: 'var(--color-text-secondary)' }}>
            Scoped Endpoints
          </span>
          <div className="flex flex-wrap gap-2">
            {SCOPED_ENDPOINTS.map(endpoint => (
              <label
                key={endpoint.value}
                className="inline-flex items-center gap-2 h-9 px-3 rounded-lg text-sm cursor-pointer"
                style={{ background: 'var(--color-bg-tertiary)' }}>
                <input
                  type="checkbox"
                  checked={policy.scopedEndpoints.includes(endpoint.value)}
                  onChange={e => toggleScopedEndpoint(endpoint.value, e.target.checked)}
                />
                <span className="font-mono text-xs">{endpoint.label}</span>
              </label>
            ))}
          </div>
        </div>
      </section>

      <section className="rounded-lg border p-5 space-y-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        <div>
          <h3 className="text-sm font-semibold">Shared Overflow Detection &amp; Circuit Breaker</h3>
          <p className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
            Shared across routing planes. Circuit breaker counters are tracked per server pod.
          </p>
        </div>

        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
          <div className="space-y-2">
            <span className="block text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>
              Quota Error Keywords
            </span>
            <div className="flex flex-wrap gap-1.5 min-h-8">
              {policy.quotaErrorKeywords.length === 0 ? (
                <span className="text-xs" style={{ color: 'var(--color-text-tertiary)' }}>No keywords configured</span>
              ) : policy.quotaErrorKeywords.map(keyword => (
                <span
                  key={keyword}
                  className="inline-flex items-center gap-1 px-2 py-1 rounded-md text-xs font-mono"
                  style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
                  {keyword}
                  <button
                    type="button"
                    aria-label={`Remove keyword ${keyword}`}
                    className="cursor-pointer opacity-70 hover:opacity-100"
                    onClick={() => removeKeyword(keyword)}>
                    <X size={12} />
                  </button>
                </span>
              ))}
            </div>
            <div className="flex gap-2">
              <input
                aria-label="New quota error keyword"
                className={inputClass}
                style={inputStyle}
                value={keywordInput}
                placeholder="e.g. insufficient_quota"
                onChange={e => setKeywordInput(e.target.value)}
                onKeyDown={e => {
                  if (e.key === 'Enter') {
                    e.preventDefault();
                    addKeyword();
                  }
                }}
              />
              <button
                type="button"
                onClick={addKeyword}
                disabled={!keywordInput.trim()}
                className="inline-flex items-center gap-1 px-3 rounded-lg text-xs font-medium cursor-pointer disabled:opacity-50"
                style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
                <Plus size={14} />
                Add
              </button>
            </div>
          </div>

          <div className="grid grid-cols-2 gap-3 content-start">
            <label className="block">
              <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                Consecutive Quota Failures
              </span>
              <input
                type="number"
                min={1}
                className={inputClass}
                style={inputStyle}
                value={policy.overflowCircuitBreaker.consecutiveQuotaFailures}
                onChange={e => onPolicyChange({
                  ...policy,
                  overflowCircuitBreaker: {
                    ...policy.overflowCircuitBreaker,
                    consecutiveQuotaFailures: Number(e.target.value),
                  },
                })}
              />
            </label>
            <label className="block">
              <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                Open Minutes
              </span>
              <input
                type="number"
                min={1}
                className={inputClass}
                style={inputStyle}
                value={policy.overflowCircuitBreaker.openMinutes}
                onChange={e => onPolicyChange({
                  ...policy,
                  overflowCircuitBreaker: {
                    ...policy.overflowCircuitBreaker,
                    openMinutes: Number(e.target.value),
                  },
                })}
              />
            </label>
            {breakerInvalid && (
              <p className="col-span-2 text-xs" style={{ color: 'var(--color-error)' }}>
                Circuit breaker values must be positive integers.
              </p>
            )}
          </div>
        </div>
      </section>

      <div className="grid grid-cols-1 xl:grid-cols-2 gap-4">
        <PlaneRuleCard
          title="External (CLI / Desktop / developer traffic)"
          rule={externalRule}
          isAgent={false}
          onChange={updater => updatePlaneRule('external', updater)}
        />
        <PlaneRuleCard
          title="Agent (server-side agents)"
          rule={agentRule}
          isAgent={true}
          onChange={updater => updatePlaneRule('agent', updater)}
        />
      </div>

      <div className="flex flex-wrap items-center justify-end gap-3">
        {savedNotice && (
          <span className="text-xs font-medium" style={{ color: 'var(--color-success)' }}>
            {savedNotice}
          </span>
        )}
        <button
          type="button"
          onClick={onSavePolicy}
          disabled={saving}
          className="inline-flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50"
          style={{ background: 'var(--color-primary)' }}>
          <Save size={16} />
          {saving ? 'Saving...' : 'Save Policy'}
        </button>
      </div>

      <section className="rounded-lg border p-5 space-y-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        <div>
          <h3 className="text-sm font-semibold">Route Preview</h3>
          <p className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
            Inspect the exact candidate chain a request arriving now would walk. Cooled-down candidates are already excluded by the server.
          </p>
        </div>

        <form onSubmit={submitPreview} className="grid grid-cols-1 md:grid-cols-[160px_1fr_180px_auto_auto] gap-3 items-end">
          <label className="block">
            <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Plane</span>
            <select
              aria-label="Preview plane"
              className={inputClass}
              style={inputStyle}
              value={previewPlane}
              onChange={e => setPreviewPlane(e.target.value as 'external' | 'agent')}>
              <option value="external">external</option>
              <option value="agent">agent</option>
            </select>
          </label>

          <label className="block">
            <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Model</span>
            <input
              aria-label="Preview model"
              list="gateway-routing-models"
              className={inputClass}
              style={inputStyle}
              placeholder={modelIds[0] ? `e.g. ${modelIds[0]}` : 'e.g. gpt-4o'}
              value={previewModel}
              onChange={e => setPreviewModel(e.target.value)}
            />
          </label>

          <label className="block">
            <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Endpoint</span>
            <select
              aria-label="Preview endpoint"
              className={inputClass}
              style={inputStyle}
              value={previewEndpoint}
              onChange={e => setPreviewEndpoint(e.target.value as 'chat.completions' | 'responses' | 'messages')}>
              {SCOPED_ENDPOINTS.map(ep => (
                <option key={ep.value} value={ep.value}>{ep.label}</option>
              ))}
            </select>
          </label>

          <label className="h-10 inline-flex items-center gap-2 px-3 rounded-lg text-sm cursor-pointer" style={{ background: 'var(--color-bg-tertiary)' }}>
            <input
              type="checkbox"
              checked={previewOverflowAllowed}
              onChange={e => setPreviewOverflowAllowed(e.target.checked)}
            />
            <span>Allow overflow</span>
          </label>

          <button
            type="submit"
            disabled={previewLoading || !previewModel.trim()}
            className="inline-flex items-center justify-center gap-2 h-10 px-4 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50"
            style={{ background: 'var(--color-primary)' }}>
            <Play size={15} />
            {previewLoading ? 'Previewing...' : 'Preview Route'}
          </button>
        </form>

        {previewError && (
          <div className="px-3 py-2 rounded-lg text-xs" style={{ background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
            {previewError}
          </div>
        )}

        {previewResult && (
          <div className="space-y-3 pt-2 border-t" style={{ borderColor: 'var(--color-border)' }}>
            <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-xs">
              <span
                className="px-2 py-0.5 rounded font-medium"
                style={previewResult.policyActive
                  ? { background: 'var(--color-success-bg)', color: 'var(--color-success)' }
                  : { background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                {previewResult.policyActive ? 'Policy active' : 'Policy inactive (legacy plan)'}
              </span>
              <span style={{ color: 'var(--color-text-secondary)' }}>
                Primary pools:{' '}
                <strong className="font-mono" style={{ color: 'var(--color-text)' }}>
                  {previewResult.primaryPools.length ? previewResult.primaryPools.join(', ') : 'none'}
                </strong>
              </span>
              <span style={{ color: 'var(--color-text-secondary)' }}>
                Overflow reason:{' '}
                <strong className="font-mono" style={{ color: 'var(--color-text)' }}>
                  {previewResult.overflowReason ?? 'none'}
                </strong>
              </span>
            </div>

            {previewResult.overflowSuppressed && (
              <div
                className="px-3 py-2 rounded-lg text-xs"
                style={{ background: 'var(--color-warning-bg)', color: 'var(--color-text)' }}>
                Overflow suppressed — this plan is what the kill switch or an open circuit breaker would produce.
              </div>
            )}

            {previewResult.attempts.length === 0 ? (
              <div className="text-xs py-4 text-center" style={{ color: 'var(--color-text-secondary)' }}>
                No candidate attempts returned for this route.
              </div>
            ) : (
              <ol className="space-y-2">
                {previewResult.attempts.map(attempt => (
                  <li
                    key={`${attempt.order}-${attempt.providerId}-${attempt.modelId}`}
                    className="flex flex-wrap items-center justify-between gap-2 px-3 py-2.5 rounded-lg border text-sm"
                    style={{
                      borderColor: attempt.crossPoolOverflow ? 'var(--color-warning)' : 'var(--color-border)',
                      background: attempt.crossPoolOverflow ? 'var(--color-warning-bg)' : 'var(--color-bg)',
                    }}>
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-mono text-xs font-semibold px-1.5 py-0.5 rounded" style={{ background: 'var(--color-bg-tertiary)' }}>
                        #{attempt.order}
                      </span>
                      <span className="font-mono text-xs px-2 py-0.5 rounded" style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
                        {attempt.pool || 'unassigned'}
                      </span>
                      <span className="font-medium">{attempt.providerName}</span>
                      <span className="font-mono text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                        {attempt.modelId} → {attempt.upstreamModel}
                      </span>
                    </div>
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span
                        className="px-2 py-0.5 rounded text-xs font-mono"
                        style={stageBadgeStyle(attempt.stage, attempt.crossPoolOverflow)}>
                        {attempt.stage}
                      </span>
                      {attempt.crossPoolOverflow && (
                        <span
                          className="px-2 py-0.5 rounded text-xs font-semibold"
                          style={{ background: 'var(--color-warning)', color: 'var(--color-on-warning)' }}>
                          cross-pool overflow
                        </span>
                      )}
                    </div>
                  </li>
                ))}
              </ol>
            )}
          </div>
        )}
      </section>
    </div>
  );
}

function PlaneRuleCard({
  title,
  rule,
  isAgent,
  onChange,
}: {
  title: string;
  rule: GatewayPlaneRule;
  isAgent: boolean;
  onChange: (updater: (current: GatewayPlaneRule) => GatewayPlaneRule) => void;
}) {
  return (
    <section
      aria-label={title}
      className="rounded-lg border p-5 space-y-4"
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <div className="flex items-center justify-between gap-2">
        <h3 className="text-sm font-semibold">{title}</h3>
        <span className="text-xs font-mono px-2 py-0.5 rounded" style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
          {rule.plane}
        </span>
      </div>

      <PoolListEditor
        label="Primary Pools"
        inputLabel={`${rule.plane} primary pool`}
        pools={rule.primaryPools}
        disabled={false}
        onChange={primaryPools => onChange(current => ({ ...current, primaryPools }))}
      />

      <div className="rounded-lg border p-3.5 space-y-3" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
        <div className="flex items-center justify-between gap-2">
          <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>
            Cross-Pool Overflow
          </span>
          <label className={`inline-flex items-center gap-2 text-xs font-medium ${isAgent ? 'opacity-60 cursor-not-allowed' : 'cursor-pointer'}`}>
            <input
              type="checkbox"
              aria-label={`${rule.plane} overflow enabled`}
              checked={isAgent ? false : rule.overflowEnabled}
              disabled={isAgent}
              onChange={e => onChange(current => ({ ...current, overflowEnabled: e.target.checked }))}
            />
            <span>Enable overflow</span>
          </label>
        </div>

        {isAgent && (
          <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
            Agent traffic is pinned to the official pool and never crosses pools.
          </p>
        )}

        <PoolListEditor
          label="Overflow Pools"
          inputLabel={`${rule.plane} overflow pool`}
          pools={isAgent ? [] : rule.overflowPools}
          disabled={isAgent}
          onChange={overflowPools => onChange(current => ({ ...current, overflowPools }))}
        />

        {!isAgent && rule.overflowEnabled && rule.overflowPools.length === 0 && (
          <p className="text-xs" style={{ color: 'var(--color-warning)' }}>
            Overflow is enabled — add at least one overflow pool before saving.
          </p>
        )}

        <label className="block">
          <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Overflow Trigger
          </span>
          <select
            aria-label={`${rule.plane} overflow trigger`}
            className={inputClass}
            style={inputStyle}
            value={rule.overflowTrigger}
            disabled={isAgent}
            onChange={e => onChange(current => ({
              ...current,
              overflowTrigger: e.target.value as 'QUOTA_ONLY' | 'QUOTA_AND_OUTAGE',
            }))}>
            <option value="QUOTA_ONLY">QUOTA_ONLY (quota errors only)</option>
            <option value="QUOTA_AND_OUTAGE">QUOTA_AND_OUTAGE (quota errors and outages)</option>
          </select>
        </label>
      </div>

      <label className="block">
        <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
          Missing-Model Policy
        </span>
        <select
          aria-label={`${rule.plane} missing-model policy`}
          className={inputClass}
          style={inputStyle}
          value={rule.missingModelPolicy}
          onChange={e => onChange(current => ({
            ...current,
            missingModelPolicy: e.target.value as 'allow-official-direct' | 'strict',
          }))}>
          <option value="allow-official-direct">allow-official-direct</option>
          <option value="strict">strict</option>
        </select>
      </label>

      <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
        <label className="block">
          <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Messages Fallback Model ID
          </span>
          <input
            aria-label={`${rule.plane} messages fallback model`}
            list="gateway-routing-models"
            className={inputClass}
            style={inputStyle}
            placeholder="Optional model ID"
            value={rule.messagesFallbackModelId || ''}
            onChange={e => onChange(current => ({
              ...current,
              messagesFallbackModelId: e.target.value || null,
            }))}
          />
        </label>

        <label className="block">
          <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Default Chat Model ID
          </span>
          <input
            aria-label={`${rule.plane} default chat model`}
            list="gateway-routing-models"
            className={inputClass}
            style={inputStyle}
            placeholder="Optional model ID"
            value={rule.defaultChatModelId || ''}
            onChange={e => onChange(current => ({
              ...current,
              defaultChatModelId: e.target.value || null,
            }))}
          />
        </label>
      </div>
    </section>
  );
}

function PoolListEditor({
  label,
  inputLabel,
  pools,
  disabled,
  onChange,
}: {
  label: string;
  inputLabel: string;
  pools: string[];
  disabled: boolean;
  onChange: (pools: string[]) => void;
}) {
  const [input, setInput] = useState('');
  const [validationError, setValidationError] = useState('');

  const addPool = () => {
    const trimmed = input.trim();
    if (!trimmed) return;
    if (!POOL_NAME_REGEX.test(trimmed)) {
      setValidationError('Pool name must match ^[a-z0-9][a-z0-9-]{0,31}$ (lowercase letters, digits, hyphens).');
      return;
    }
    if (pools.includes(trimmed)) {
      setValidationError(`Pool "${trimmed}" is already in the list.`);
      return;
    }
    onChange([...pools, trimmed]);
    setInput('');
    setValidationError('');
  };

  const move = (index: number, delta: number) => {
    const target = index + delta;
    if (target < 0 || target >= pools.length) return;
    const next = [...pools];
    const [item] = next.splice(index, 1);
    next.splice(target, 0, item);
    onChange(next);
  };

  const remove = (pool: string) => {
    onChange(pools.filter(item => item !== pool));
  };

  return (
    <div className="space-y-2">
      <span className="block text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>{label}</span>
      {pools.length === 0 ? (
        <div className="text-xs" style={{ color: 'var(--color-text-tertiary)' }}>No pools configured</div>
      ) : (
        <ol className="space-y-1.5">
          {pools.map((pool, index) => {
            const invalid = !POOL_NAME_REGEX.test(pool);
            return (
              <li
                key={pool}
                className="flex items-center justify-between gap-2 px-2.5 py-1.5 rounded-lg text-xs"
                style={{
                  background: invalid ? 'var(--color-error-bg)' : 'var(--color-bg-tertiary)',
                  color: invalid ? 'var(--color-error)' : 'var(--color-text)',
                }}>
                <span className="font-mono">
                  {index + 1}. {pool}
                </span>
                {!disabled && (
                  <div className="flex items-center gap-1">
                    <button
                      type="button"
                      title="Move up"
                      disabled={index === 0}
                      className="p-1 rounded cursor-pointer disabled:opacity-30"
                      onClick={() => move(index, -1)}>
                      <ArrowUp size={12} />
                    </button>
                    <button
                      type="button"
                      title="Move down"
                      disabled={index === pools.length - 1}
                      className="p-1 rounded cursor-pointer disabled:opacity-30"
                      onClick={() => move(index, 1)}>
                      <ArrowDown size={12} />
                    </button>
                    <button
                      type="button"
                      aria-label={`Remove pool ${pool}`}
                      title="Remove"
                      className="p-1 rounded cursor-pointer"
                      onClick={() => remove(pool)}>
                      <X size={12} />
                    </button>
                  </div>
                )}
              </li>
            );
          })}
        </ol>
      )}

      <div className="flex gap-2">
        <input
          aria-label={inputLabel}
          list="gateway-routing-pools"
          className={inputClass}
          style={inputStyle}
          disabled={disabled}
          placeholder="e.g. coding"
          value={input}
          onChange={e => {
            setInput(e.target.value);
            if (validationError) setValidationError('');
          }}
          onKeyDown={e => {
            if (e.key === 'Enter') {
              e.preventDefault();
              addPool();
            }
          }}
        />
        <button
          type="button"
          onClick={addPool}
          disabled={disabled || !input.trim()}
          className="inline-flex items-center gap-1 px-3 rounded-lg text-xs font-medium cursor-pointer disabled:opacity-50"
          style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
          <Plus size={14} />
          Add
        </button>
      </div>
      {validationError && (
        <p className="text-xs" style={{ color: 'var(--color-error)' }}>{validationError}</p>
      )}
    </div>
  );
}
