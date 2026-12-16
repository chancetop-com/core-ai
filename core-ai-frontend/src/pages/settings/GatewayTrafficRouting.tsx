import { useMemo, useState, type FormEvent } from 'react';
import { Activity, AlertTriangle, ArrowDown, ArrowUp, Bot, Play, Plus, RefreshCw, ShieldAlert, SquareTerminal, X } from 'lucide-react';
import type {
  GatewayModel,
  GatewayOverflowStats,
  GatewayPlaneRule,
  GatewayProvider,
  GatewayRoutePreview,
  GatewayRoutePreviewAttempt,
  GatewayRoutingPolicy,
} from '../../api/client';

const POOL_NAME_REGEX = /^[a-z0-9][a-z0-9-]{0,31}$/;

const SCOPED_ENDPOINTS: { value: 'chat.completions' | 'responses' | 'messages'; label: string }[] = [
  { value: 'chat.completions', label: 'chat.completions' },
  { value: 'responses', label: 'responses' },
  { value: 'messages', label: 'messages' },
];

const OVERFLOW_WINDOWS = [
  { value: 15, label: 'Last 15 min' },
  { value: 60, label: 'Last hour' },
  { value: 360, label: 'Last 6 hours' },
  { value: 1440, label: 'Last 24 hours' },
];

const inputClass = 'w-full min-w-0 h-9 px-3 py-2 rounded-lg text-sm border outline-none disabled:opacity-50 disabled:cursor-not-allowed';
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

const healthyBadge = {
  background: 'var(--color-success-bg)',
  color: 'color-mix(in srgb, var(--color-success) 55%, var(--color-text))',
};

function breakerBadgeStyle(state: 'CLOSED' | 'OPEN' | 'HALF_OPEN') {
  if (state === 'OPEN') {
    return { background: 'var(--color-error-bg)', color: 'var(--color-error)' };
  }
  if (state === 'HALF_OPEN') {
    return { background: 'var(--color-warning-bg)', color: 'var(--color-warning)' };
  }
  return healthyBadge;
}

const stageLabels: Record<GatewayRoutePreviewAttempt['stage'], string> = {
  LEGACY: 'Legacy',
  PRIMARY_POOL: 'Primary pool',
  IN_POOL_FALLBACK_MODEL: 'In-pool fallback model',
  CROSS_POOL_OVERFLOW: 'Cross-pool overflow',
  MISSING_MODEL_DIRECT: 'Direct route for missing model',
};

function stageBadgeStyle(stage: string, crossPoolOverflow: boolean) {
  if (crossPoolOverflow || stage === 'CROSS_POOL_OVERFLOW') {
    return { background: 'var(--color-warning-bg)', color: 'color-mix(in srgb, var(--color-warning) 55%, var(--color-text))' };
  }
  if (stage === 'PRIMARY_POOL') {
    return { background: 'var(--color-primary-bg)', color: 'var(--page-accent)' };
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
  showSummary,
  busy,
  windowMinutes,
  loading,
  disabling,
  onWindowChange,
  onRefresh,
  onDisableOverflow,
}: {
  stats: GatewayOverflowStats | null;
  showSummary: boolean;
  busy: boolean;
  windowMinutes: number;
  loading: boolean;
  disabling: boolean;
  onWindowChange: (minutes: number) => void;
  onRefresh: () => void;
  onDisableOverflow: () => void;
}) {
  const hasOverflow = stats && stats.overflowCount > 0;
  if (!showSummary && !hasOverflow) return null;
  const topReason = stats?.byReason?.[0];
  const breaker = stats?.circuitBreaker;

  return (
    <div className={`gateway-activity${hasOverflow ? ' has-overflow' : ''}`} role={hasOverflow ? 'alert' : undefined}>
      <div className="space-y-1">
        <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
          <span className="gateway-activity-label inline-flex items-center gap-2 text-sm font-medium">
            {hasOverflow ? <AlertTriangle size={16} /> : <Activity size={16} />}
            {hasOverflow
              ? `Cross-pool overflow · ${stats.overflowCount} ${stats.overflowCount === 1 ? 'call' : 'calls'} in the ${formatWindowLabel(stats.windowMinutes)}`
              : stats ? 'No cross-pool overflows' : loading ? 'Loading overflow stats…' : 'Overflow stats unavailable'}
          </span>
          {breaker && (
            <span className="inline-flex flex-wrap items-center gap-2" title="Each server pod tracks its own circuit breaker.">
              <span>Breaker (per pod)</span>
              <span className="px-1.5 py-0.5 rounded font-mono font-medium" style={breakerBadgeStyle(breaker.state)}>
                {breaker.state}
              </span>
              {hasOverflow && <span>{breaker.consecutiveQuotaFailures}/{breaker.threshold} failures · {breaker.openMinutes}m open</span>}
            </span>
          )}
        </div>
        {hasOverflow && (
          <div className="flex flex-wrap gap-x-4 gap-y-1">
            {topReason && <span>Top reason <strong>{topReason.reason}</strong> ({topReason.count})</span>}
            <span>Last overflow <strong>{formatTimestamp(stats.lastOverflowAt)}</strong></span>
          </div>
        )}
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <select
          aria-label="Overflow stats window"
          className="h-8 px-2 rounded-lg border cursor-pointer"
          style={inputStyle}
          value={windowMinutes}
          onChange={e => onWindowChange(Number(e.target.value))}>
          {OVERFLOW_WINDOWS.map(option => (
            <option key={option.value} value={option.value}>{option.label}</option>
          ))}
        </select>
        <button type="button" onClick={onRefresh} disabled={loading}
          className="inline-flex items-center gap-1.5 h-8 px-2.5 rounded-lg font-medium cursor-pointer disabled:opacity-50"
          style={{ background: 'var(--color-bg-secondary)', color: 'var(--color-text)', border: '1px solid var(--color-border)' }}>
          <RefreshCw size={13} className={loading ? 'animate-spin' : ''} />
          Refresh
        </button>
        {hasOverflow && (
          <button type="button" onClick={onDisableOverflow} disabled={busy || !stats.overflowEnabled}
            className="inline-flex items-center gap-1.5 h-8 px-3 rounded-lg font-medium text-white cursor-pointer disabled:opacity-50"
            style={{ background: 'var(--color-error)' }}>
            <ShieldAlert size={13} />
            {disabling ? 'Disabling...' : stats.overflowEnabled ? 'Disable overflow' : 'Overflow disabled'}
          </button>
        )}
      </div>
    </div>
  );
}

type PreviewState = {
  request: { policy: GatewayRoutingPolicy; models: GatewayModel[] };
  result?: GatewayRoutePreview;
  error?: string;
};

export function GatewayTrafficRouting({
  policy,
  savedPolicy,
  saving,
  providers,
  models,
  onPolicyChange,
  onPreviewRoute,
}: {
  policy: GatewayRoutingPolicy;
  savedPolicy: GatewayRoutingPolicy;
  saving: boolean;
  providers: GatewayProvider[];
  models: GatewayModel[];
  onPolicyChange: (policy: GatewayRoutingPolicy) => void;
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
  const [preview, setPreview] = useState<PreviewState | null>(null);
  const current = preview?.request.policy === savedPolicy && preview.request.models === models ? preview : null;
  const previewResult = current?.result;
  const previewError = current?.error;
  const previewLoading = !!current && !previewResult && !previewError;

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

  const unpooledProviders = savedPolicy.unpooledProviders ?? [];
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
    const request = { policy: savedPolicy, models };
    setPreview({ request });
    try {
      const result = await onPreviewRoute({
        plane: previewPlane,
        model,
        endpoint: previewEndpoint,
        overflowAllowed: previewPlane !== 'agent' && previewOverflowAllowed,
      });
      setPreview(state => state?.request === request ? { request, result } : state);
    } catch (err) {
      const error = err instanceof Error && err.message ? err.message : 'Failed to preview route';
      setPreview(state => state?.request === request ? { request, error } : state);
    }
  };

  const breakerInvalid =
    policy.overflowCircuitBreaker.consecutiveQuotaFailures <= 0
    || policy.overflowCircuitBreaker.openMinutes <= 0
    || !Number.isFinite(policy.overflowCircuitBreaker.consecutiveQuotaFailures)
    || !Number.isFinite(policy.overflowCircuitBreaker.openMinutes);

  return (
    <div className="gateway-routing">
      <datalist id="gateway-routing-pools">
        {knownPools.map(pool => <option key={pool} value={pool} />)}
      </datalist>
      <datalist id="gateway-routing-models">
        {modelIds.map(id => <option key={id} value={id} />)}
      </datalist>

      <section className="gateway-section space-y-3">
        <div>
          <h2>Route Preview</h2>
          <p className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
            Preview the provider order for the saved policy. Retries depend on the error and whether output has started.
          </p>
        </div>

        <form onSubmit={submitPreview} onChange={() => setPreview(null)} className="gateway-preview">
          <label className="block">
            <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Traffic source</span>
            <select
              aria-label="Preview plane"
              className={inputClass}
              style={inputStyle}
              value={previewPlane}
              onChange={e => setPreviewPlane(e.target.value as 'external' | 'agent')}>
              <option value="external">External</option>
              <option value="agent">Agent</option>
            </select>
          </label>

          <label className="block">
            <span className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Model</span>
            <input
              aria-label="Preview model"
              list="gateway-routing-models"
              className={inputClass}
              style={inputStyle}
              placeholder="Select or enter a model ID"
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

          <label className="inline-flex items-center gap-2 h-9 text-sm cursor-pointer has-disabled:opacity-60"
            title={previewPlane === 'agent' ? 'Agent traffic uses primary pools only.' : undefined}>
            <input
              type="checkbox"
              disabled={previewPlane === 'agent'}
              checked={previewPlane !== 'agent' && previewOverflowAllowed}
              onChange={e => setPreviewOverflowAllowed(e.target.checked)}
            />
            <span>Allow overflow</span>
          </label>

          <button
            type="submit"
            disabled={previewLoading || !previewModel.trim()}
            className="inline-flex items-center justify-center gap-2 h-9 px-3 rounded-lg text-sm font-medium cursor-pointer disabled:opacity-60"
            style={{ background: 'var(--color-primary-bg)', color: 'var(--page-accent)' }}>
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
          <div aria-live="polite" className="space-y-3 pt-3 border-t" style={{ borderColor: 'var(--color-border)' }}>
            <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-xs">
              <span
                className="px-2 py-0.5 rounded font-medium"
                style={previewResult.policyActive
                  ? healthyBadge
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

            {previewResult.plane === 'external' && previewResult.overflowSuppressed && (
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
                    <span
                      title={attempt.stage}
                      className="px-2 py-0.5 rounded text-xs font-medium"
                      style={stageBadgeStyle(attempt.stage, attempt.crossPoolOverflow)}>
                      {stageLabels[attempt.stage] ?? attempt.stage}
                      {attempt.crossPoolOverflow && attempt.stage !== 'CROSS_POOL_OVERFLOW' && ' · Cross-pool overflow'}
                    </span>
                  </li>
                ))}
              </ol>
            )}
          </div>
        )}
      </section>

      <fieldset disabled={saving} className="min-w-0 space-y-4">
        <section className="gateway-section space-y-4">
          <div className="gateway-policy">
            <label className="inline-flex items-center gap-2.5 cursor-pointer">
              <input
                className="gateway-switch"
                type="checkbox"
                aria-label="Enable routing policy"
                checked={policy.enabled}
                onChange={e => onPolicyChange({ ...policy, enabled: e.target.checked })}
              />
              <span className="font-semibold text-[15px]">Routing Policy</span>
            </label>
            <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
              <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Scoped endpoints</span>
              {SCOPED_ENDPOINTS.map(endpoint => (
                <label key={endpoint.value} className="inline-flex items-center gap-2 min-h-8 cursor-pointer">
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
          {unpooledProviders.length > 0 && (
            <div
              className="rounded-lg px-3 py-2 text-xs"
              style={{ background: 'var(--color-warning-bg)', color: 'var(--color-text)' }}>
              Assign a routing pool in the Providers tab before enabling the policy. Unassigned enabled providers serving the scoped endpoints:{' '}
              <span className="font-medium">{unpooledProviders.join(', ')}</span>.
            </div>
          )}
          <div className="gateway-columns gateway-planes">
            <PlaneRuleCard
              title="External (CLI / Desktop / developer traffic)"
              rule={externalRule}
              onChange={updater => updatePlaneRule('external', updater)}
            />
            <PlaneRuleCard
              title="Agent (server-side agents)"
              rule={agentRule}
              onChange={updater => updatePlaneRule('agent', updater)}
            />
          </div>
          <div className="border-t pt-4 space-y-3">
            <label className="inline-flex items-center gap-2.5 text-sm font-semibold cursor-pointer">
              <input
                type="checkbox"
                className="gateway-switch"
                aria-label="external overflow enabled"
                checked={externalRule.overflowEnabled}
                onChange={e => updatePlaneRule('external', rule => ({ ...rule, overflowEnabled: e.target.checked }))}
              />
              Cross-pool overflow for external traffic
            </label>
            <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              Agent traffic uses only the configured primary pools. Overflow pools are unavailable for agents.
            </p>
            <div className="gateway-columns gap-5">
              <div>
                <PoolListEditor
                  label="Overflow Pools"
                  inputLabel="external overflow pool"
                  pools={externalRule.overflowPools}
                  onChange={overflowPools => updatePlaneRule('external', rule => ({ ...rule, overflowPools }))}
                />
                {externalRule.overflowEnabled && externalRule.overflowPools.length === 0 && (
                  <p className="text-xs mt-2" style={{ color: 'var(--color-warning)' }}>
                    Add at least one overflow pool before saving.
                  </p>
                )}
              </div>
              <label>
                <span className="block text-xs font-medium mb-2" style={{ color: 'var(--color-text-secondary)' }}>
                  Overflow Trigger
                </span>
                <select
                  aria-label="external overflow trigger"
                  className={inputClass}
                  style={inputStyle}
                  value={externalRule.overflowTrigger}
                  onChange={e => updatePlaneRule('external', rule => ({
                    ...rule,
                    overflowTrigger: e.target.value as GatewayPlaneRule['overflowTrigger'],
                  }))}>
                  <option value="QUOTA_ONLY">Quota errors only</option>
                  <option value="QUOTA_AND_OUTAGE">Quota errors and outages</option>
                </select>
              </label>
            </div>
          </div>
        </section>

        <section className="gateway-section space-y-4">
          <div>
            <h2>Overflow Detection &amp; Circuit Breaker</h2>
            <p className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
              These settings apply to both traffic sources. Each server pod tracks its own failures.
            </p>
          </div>

          <div className="gateway-columns gap-5">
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
      </fieldset>
    </div>
  );
}

function PlaneRuleCard({
  title,
  rule,
  onChange,
}: {
  title: string;
  rule: GatewayPlaneRule;
  onChange: (updater: (current: GatewayPlaneRule) => GatewayPlaneRule) => void;
}) {
  return (
    <section aria-label={title} className="min-w-0 space-y-4">
      <div className="flex items-center gap-2">
        {rule.plane === 'agent' ? <Bot size={17} /> : <SquareTerminal size={17} />}
        <h3 className="text-sm font-semibold">{title}</h3>
      </div>

      <PoolListEditor
        label="Primary Pools"
        inputLabel={`${rule.plane} primary pool`}
        pools={rule.primaryPools}
        onChange={primaryPools => onChange(current => ({ ...current, primaryPools }))}
      />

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

      <div className="gateway-model-defaults grid gap-3">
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
  onChange,
}: {
  label: string;
  inputLabel: string;
  pools: string[];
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
        <ol className="flex flex-wrap gap-2">
          {pools.map((pool, index) => {
            const invalid = !POOL_NAME_REGEX.test(pool);
            return (
              <li
                key={pool}
                className="flex items-center justify-between gap-2 px-2 py-1 rounded-lg text-xs"
                style={{
                  background: invalid ? 'var(--color-error-bg)' : 'var(--color-bg-tertiary)',
                  color: invalid ? 'var(--color-error)' : 'var(--color-text)',
                }}>
                <span className="font-mono">
                  {index + 1}. {pool}
                </span>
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
          disabled={!input.trim()}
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
