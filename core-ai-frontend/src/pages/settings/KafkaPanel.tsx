import { useCallback, useEffect, useRef, useState } from 'react';
import {
  CheckCircle2,
  CircleAlert,
  PlugZap,
  RefreshCw,
  RotateCcw,
  Save,
  ShieldAlert,
  Trash2,
} from 'lucide-react';
import {
  adminKafkaApi,
  AdminKafkaApiError,
  type AdminKafkaConfig,
  type AdminKafkaPasswordAction,
  type AdminKafkaStatus,
  type BlockedOutboxItem,
  type QuarantinedInboxItem,
  type TestAdminKafkaResponse,
} from '../../api/adminKafka';

const PROTOCOLS = ['PLAINTEXT', 'SSL', 'SASL_PLAINTEXT', 'SASL_SSL'] as const;
const MECHANISMS = ['PLAIN', 'SCRAM-SHA-256', 'SCRAM-SHA-512'] as const;

function phaseColor(phase: string): string {
  switch (phase) {
    case 'RUNNING':
      return '#22c55e';
    case 'DEGRADED':
      return '#ef4444';
    case 'STARTING':
    case 'DRAINING':
      return '#f59e0b';
    default:
      return 'var(--color-text-secondary)';
  }
}

export default function KafkaPanel() {
  const [config, setConfig] = useState<AdminKafkaConfig | null>(null);
  const [status, setStatus] = useState<AdminKafkaStatus | null>(null);
  const [blocked, setBlocked] = useState<BlockedOutboxItem[]>([]);
  const [quarantined, setQuarantined] = useState<QuarantinedInboxItem[]>([]);

  const [enabled, setEnabled] = useState(false);
  const [inboundEnabled, setInboundEnabled] = useState(false);
  const [outboundEnabled, setOutboundEnabled] = useState(true);
  const [bootstrapServers, setBootstrapServers] = useState('');
  const [securityProtocol, setSecurityProtocol] = useState('PLAINTEXT');
  const [saslMechanism, setSaslMechanism] = useState('PLAIN');
  const [saslUsername, setSaslUsername] = useState('');
  const [saslPassword, setSaslPassword] = useState('');
  const [clearPassword, setClearPassword] = useState(false);
  const [requestTopic, setRequestTopic] = useState('');
  const [resultTopic, setResultTopic] = useState('');
  const [maxPending, setMaxPending] = useState('200');
  const [maxInflight, setMaxInflight] = useState('10');

  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);
  const [testing, setTesting] = useState(false);
  const [redriving, setRedriving] = useState(false);
  const [error, setError] = useState('');
  const [testResult, setTestResult] = useState<TestAdminKafkaResponse | null>(null);
  const savedTimer = useRef<number | null>(null);

  const hydrateForm = (cfg: AdminKafkaConfig) => {
    setConfig(cfg);
    setEnabled(cfg.enabled);
    setInboundEnabled(cfg.inbound_enabled);
    setOutboundEnabled(cfg.outbound_enabled);
    setBootstrapServers(cfg.bootstrap_servers || '');
    setSecurityProtocol(cfg.security_protocol || 'PLAINTEXT');
    setSaslMechanism(cfg.sasl_mechanism || 'PLAIN');
    setSaslUsername(cfg.sasl_username || '');
    setSaslPassword('');
    setClearPassword(false);
    setRequestTopic(cfg.request_topic || '');
    setResultTopic(cfg.result_topic || '');
    setMaxPending(String(cfg.default_max_pending_per_biz ?? 200));
    setMaxInflight(String(cfg.default_max_inflight_per_biz ?? 10));
  };

  const loadAll = useCallback(async () => {
    try {
      const [cfg, st, blk, quar] = await Promise.all([
        adminKafkaApi.getConfig(),
        adminKafkaApi.status(),
        adminKafkaApi.listBlockedOutbox(50),
        adminKafkaApi.listQuarantinedInbox(50),
      ]);
      hydrateForm(cfg);
      setStatus(st);
      setBlocked(blk.items);
      setQuarantined(quar.items);
      setError('');
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to load Kafka configuration');
    } finally {
      setLoading(false);
    }
  }, []);

  const refreshStatus = useCallback(async () => {
    try {
      const [st, blk, quar] = await Promise.all([
        adminKafkaApi.status(),
        adminKafkaApi.listBlockedOutbox(50),
        adminKafkaApi.listQuarantinedInbox(50),
      ]);
      setStatus(st);
      setBlocked(blk.items);
      setQuarantined(quar.items);
    } catch {
      // Keep last known status visible during transient poll failures.
    }
  }, []);

  useEffect(() => {
    void loadAll();
  }, [loadAll]);

  useEffect(() => {
    const id = window.setInterval(() => {
      void refreshStatus();
    }, 5000);
    return () => window.clearInterval(id);
  }, [refreshStatus]);

  const isSasl = securityProtocol.startsWith('SASL_');

  const handleTest = async () => {
    setTesting(true);
    setError('');
    setTestResult(null);
    try {
      const res = await adminKafkaApi.testConnection({
        bootstrap_servers: bootstrapServers.trim() || null,
        security_protocol: securityProtocol,
        sasl_mechanism: isSasl ? saslMechanism : null,
        sasl_username: isSasl ? saslUsername.trim() || null : null,
        sasl_password: isSasl && saslPassword ? saslPassword : null,
        use_stored_password: isSasl && !saslPassword && !clearPassword && Boolean(config?.has_sasl_password),
        request_topic: requestTopic.trim() || null,
        result_topic: resultTopic.trim() || null,
      });
      setTestResult(res);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Connection test failed');
    } finally {
      setTesting(false);
    }
  };

  const handleSave = async () => {
    if (!config) return;
    if (config.enabled && !enabled) {
      const pending = status?.outbox_pending_count ?? 0;
      const queued = status?.queued_invocation_count ?? 0;
      const ok = window.confirm(
        `Disable global Kafka transport?\n\nIn-flight tasks (${queued} queued) will still complete and stay queryable via HTTP. Unsent outbox notifications (${pending} pending) will pause in PostgreSQL until re-enabled.`,
      );
      if (!ok) return;
    }

    setSaving(true);
    setError('');
    try {
      let passwordAction: AdminKafkaPasswordAction = 'KEEP';
      if (clearPassword) {
        passwordAction = 'CLEAR';
      } else if (saslPassword.length > 0) {
        passwordAction = 'REPLACE';
      }
      const updated = await adminKafkaApi.updateConfig({
        expected_revision: config.revision,
        enabled,
        inbound_enabled: inboundEnabled,
        outbound_enabled: outboundEnabled,
        bootstrap_servers: bootstrapServers.trim() || null,
        security_protocol: securityProtocol,
        sasl_mechanism: isSasl ? saslMechanism : null,
        sasl_username: isSasl ? saslUsername.trim() || null : null,
        password_action: passwordAction,
        sasl_password: passwordAction === 'REPLACE' ? saslPassword : null,
        request_topic: requestTopic.trim() || null,
        result_topic: resultTopic.trim() || null,
        default_max_pending_per_biz: Number(maxPending) || 200,
        default_max_inflight_per_biz: Number(maxInflight) || 10,
      });
      hydrateForm(updated);
      setSaved(true);
      if (savedTimer.current) window.clearTimeout(savedTimer.current);
      savedTimer.current = window.setTimeout(() => setSaved(false), 2500);
      await refreshStatus();
    } catch (e) {
      if (e instanceof AdminKafkaApiError && e.status === 409) {
        setError('Configuration was updated by another administrator (revision conflict). Click Refresh to reload.');
      } else {
        setError(e instanceof Error ? e.message : 'Failed to save Kafka configuration');
      }
    } finally {
      setSaving(false);
    }
  };

  const handleRedrive = async (eventIds?: string[]) => {
    setRedriving(true);
    setError('');
    try {
      await adminKafkaApi.redriveOutbox(eventIds ? { event_ids: eventIds } : { limit: 100 });
      await refreshStatus();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to redrive outbox events');
    } finally {
      setRedriving(false);
    }
  };

  if (loading) {
    return <p className="text-sm mt-6" style={{ color: 'var(--color-text-secondary)' }}>Loading Kafka configuration…</p>;
  }

  const pods = status?.pods ?? [];
  const desiredRev = status?.desired_revision ?? config?.revision ?? 0;
  const syncedPods = pods.filter(p => p.applied_revision === desiredRev).length;
  const inputStyle = {
    background: 'var(--color-bg-tertiary)',
    borderColor: 'var(--color-border)',
    color: 'var(--color-text)',
  };

  return (
    <div className="space-y-6 mt-6">
      {error && (
        <div className="rounded-lg border px-4 py-3 text-sm flex items-start gap-2"
          style={{ borderColor: '#ef4444', background: 'rgba(239,68,68,0.08)', color: '#ef4444' }}>
          <CircleAlert size={16} className="mt-0.5 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      {/* Cluster Convergence & Queue Summary */}
      <section className="rounded-xl border" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
        <div className="p-5 border-b flex items-center justify-between gap-4" style={{ borderColor: 'var(--color-border)' }}>
          <div>
            <h2 className="font-semibold">Cluster Convergence &amp; Queue Health</h2>
            <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
              Desired revision <span className="font-mono">v{desiredRev}</span> · {syncedPods}/{pods.length} pod(s) synced
              {config?.cluster_id ? <> · cluster <span className="font-mono">{config.cluster_id}</span></> : null}
            </p>
          </div>
          <button
            onClick={() => void loadAll()}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium border cursor-pointer"
            style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)' }}>
            <RefreshCw size={13} /> Refresh
          </button>
        </div>

        <div className="p-5 grid grid-cols-2 sm:grid-cols-5 gap-3">
          <MetricCard label="Queued Runs" value={status?.queued_invocation_count ?? 0} />
          <MetricCard label="Active Runs" value={status?.running_invocation_count ?? 0} />
          <MetricCard label="Outbox Pending" value={status?.outbox_pending_count ?? 0} />
          <MetricCard label="Outbox Blocked" value={status?.outbox_blocked_count ?? 0} warn={(status?.outbox_blocked_count ?? 0) > 0} />
          <MetricCard label="Inbox Quarantined" value={status?.inbox_quarantined_count ?? 0} warn={(status?.inbox_quarantined_count ?? 0) > 0} />
        </div>

        {pods.length > 0 && (
          <div className="px-5 pb-5">
            <div className="rounded-lg border overflow-hidden" style={{ borderColor: 'var(--color-border)' }}>
              <table className="w-full text-xs">
                <thead>
                  <tr style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                    <th className="text-left px-3 py-2 font-medium">Pod</th>
                    <th className="text-left px-3 py-2 font-medium">Revision</th>
                    <th className="text-left px-3 py-2 font-medium">Inbound</th>
                    <th className="text-left px-3 py-2 font-medium">Outbound</th>
                    <th className="text-left px-3 py-2 font-medium">Error</th>
                  </tr>
                </thead>
                <tbody>
                  {pods.map(pod => (
                    <tr key={pod.pod_instance} className="border-t" style={{ borderColor: 'var(--color-border)' }}>
                      <td className="px-3 py-2 font-mono">{pod.pod_instance}</td>
                      <td className="px-3 py-2 font-mono">v{pod.applied_revision} / v{pod.desired_revision}</td>
                      <td className="px-3 py-2 font-medium" style={{ color: phaseColor(pod.inbound_phase) }}>{pod.inbound_phase}</td>
                      <td className="px-3 py-2 font-medium" style={{ color: phaseColor(pod.outbound_phase) }}>{pod.outbound_phase}</td>
                      <td className="px-3 py-2 font-mono" style={{ color: pod.safe_error_code ? '#ef4444' : 'var(--color-text-secondary)' }}>
                        {pod.safe_error_code || '—'}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        )}
      </section>

      {/* Global Switches & Connection Form */}
      <section className="rounded-xl border" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
        <div className="p-5 border-b" style={{ borderColor: 'var(--color-border)' }}>
          <h2 className="font-semibold">Async Agent Kafka Transport</h2>
          <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Hot-toggleable across all pods within ~5s without pod restarts. When disabled, zero broker connections are opened and HTTP async runs remain fully available.
          </p>
        </div>

        <div className="p-5 space-y-5">
          <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
            <ToggleRow
              label="Enable Kafka (Global)"
              hint="Master switch for Kafka transport and Agent API Usage Kafka tab"
              checked={enabled}
              onChange={setEnabled}
            />
            <ToggleRow
              label="Outbound Results (Mode A)"
              hint="Deliver terminal events to global result topic with business/target headers"
              checked={outboundEnabled}
              onChange={setOutboundEnabled}
            />
            <ToggleRow
              label="Inbound Requests (Mode B)"
              hint="Consume SUBMIT / CANCEL messages from global request topic"
              checked={inboundEnabled}
              onChange={setInboundEnabled}
            />
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <label className="block">
              <span className="block text-sm font-medium mb-1.5">Bootstrap Servers</span>
              <input
                type="text"
                value={bootstrapServers}
                onChange={e => setBootstrapServers(e.target.value)}
                placeholder="kafka-0:9092,kafka-1:9092"
                className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none font-mono"
                style={inputStyle}
              />
            </label>

            <label className="block">
              <span className="block text-sm font-medium mb-1.5">Security Protocol</span>
              <select
                value={securityProtocol}
                onChange={e => setSecurityProtocol(e.target.value)}
                className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                style={inputStyle}>
                {PROTOCOLS.map(p => <option key={p} value={p}>{p}</option>)}
              </select>
            </label>
          </div>

          {isSasl && (
            <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
              <label className="block">
                <span className="block text-sm font-medium mb-1.5">SASL Mechanism</span>
                <select
                  value={saslMechanism}
                  onChange={e => setSaslMechanism(e.target.value)}
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none"
                  style={inputStyle}>
                  {MECHANISMS.map(m => <option key={m} value={m}>{m}</option>)}
                </select>
              </label>

              <label className="block">
                <span className="block text-sm font-medium mb-1.5">SASL Username</span>
                <input
                  type="text"
                  value={saslUsername}
                  onChange={e => setSaslUsername(e.target.value)}
                  placeholder="username or $ConnectionString"
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none font-mono"
                  style={inputStyle}
                />
              </label>

              <div className="block">
                <div className="flex items-center justify-between mb-1.5">
                  <span className="text-sm font-medium">SASL Password</span>
                  {config?.has_sasl_password && !clearPassword && (
                    <button
                      type="button"
                      onClick={() => { setClearPassword(true); setSaslPassword(''); }}
                      className="inline-flex items-center gap-1 text-xs cursor-pointer"
                      style={{ color: '#ef4444' }}>
                      <Trash2 size={11} /> Clear
                    </button>
                  )}
                  {clearPassword && (
                    <button
                      type="button"
                      onClick={() => setClearPassword(false)}
                      className="text-xs cursor-pointer"
                      style={{ color: 'var(--color-primary)' }}>
                      Undo clear
                    </button>
                  )}
                </div>
                <input
                  type="password"
                  value={saslPassword}
                  disabled={clearPassword}
                  onChange={e => setSaslPassword(e.target.value)}
                  placeholder={clearPassword ? 'Will be cleared on save' : (config?.has_sasl_password ? 'Already configured (leave blank to keep)' : 'Enter SASL password')}
                  className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none font-mono disabled:opacity-50"
                  style={inputStyle}
                />
              </div>
            </div>
          )}

          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <label className="block">
              <span className="block text-sm font-medium mb-1.5">Global Request Topic</span>
              <input
                type="text"
                value={requestTopic}
                onChange={e => setRequestTopic(e.target.value)}
                placeholder="core-ai.dev.async.requests"
                className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none font-mono"
                style={inputStyle}
              />
            </label>

            <label className="block">
              <span className="block text-sm font-medium mb-1.5">Global Result Topic</span>
              <input
                type="text"
                value={resultTopic}
                onChange={e => setResultTopic(e.target.value)}
                placeholder="core-ai.dev.async.results"
                className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none font-mono"
                style={inputStyle}
              />
            </label>
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
            <label className="block">
              <span className="block text-sm font-medium mb-1.5">Consumer Group ID (fixed)</span>
              <input
                type="text"
                value={config?.consumer_group_id || 'core-ai-server-async-v1'}
                readOnly
                className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none font-mono opacity-75"
                style={inputStyle}
              />
            </label>
            <label className="block">
              <span className="block text-sm font-medium mb-1.5">Default Max Pending / Business</span>
              <input
                type="number"
                min={1}
                value={maxPending}
                onChange={e => setMaxPending(e.target.value)}
                className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none font-mono"
                style={inputStyle}
              />
            </label>
            <label className="block">
              <span className="block text-sm font-medium mb-1.5">Default Max In-flight / Business</span>
              <input
                type="number"
                min={1}
                value={maxInflight}
                onChange={e => setMaxInflight(e.target.value)}
                className="w-full h-10 px-3 py-2 rounded-lg text-sm border outline-none font-mono"
                style={inputStyle}
              />
            </label>
          </div>

          {testResult && (
            <div className="rounded-lg border p-4 space-y-2 text-xs"
              style={{
                borderColor: testResult.ok ? '#22c55e' : '#ef4444',
                background: testResult.ok ? 'rgba(34,197,94,0.06)' : 'rgba(239,68,68,0.06)',
              }}>
              <div className="font-medium flex items-center gap-1.5" style={{ color: testResult.ok ? '#22c55e' : '#ef4444' }}>
                {testResult.ok ? <CheckCircle2 size={14} /> : <CircleAlert size={14} />}
                <span>{testResult.ok ? 'Connection preflight passed' : (testResult.error_message || 'Connection preflight failed')}</span>
              </div>
              <ul className="space-y-1">
                {testResult.checks.map(chk => (
                  <li key={chk.name} className="flex items-center gap-2">
                    <span style={{ color: chk.ok ? '#22c55e' : '#ef4444' }}>{chk.ok ? '✓' : '✗'}</span>
                    <span className="font-mono font-medium">{chk.name}:</span>
                    <span style={{ color: 'var(--color-text-secondary)' }}>{chk.detail}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}

          <div className="flex items-center justify-end gap-3 pt-2">
            <button
              type="button"
              onClick={() => void handleTest()}
              disabled={testing || !bootstrapServers.trim()}
              className="inline-flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium border cursor-pointer disabled:opacity-50"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)' }}>
              <PlugZap size={15} />
              {testing ? 'Testing…' : 'Test Connection'}
            </button>
            <button
              type="button"
              onClick={() => void handleSave()}
              disabled={saving || !config}
              className="inline-flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50"
              style={{ background: saved ? '#22c55e' : 'var(--color-primary)' }}>
              {saved ? <CheckCircle2 size={15} /> : <Save size={15} />}
              {saving ? 'Saving…' : saved ? 'Saved' : 'Save Kafka Settings'}
            </button>
          </div>
        </div>
      </section>

      {/* Blocked Outbox Dead Letters */}
      <section className="rounded-xl border" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
        <div className="p-5 border-b flex items-center justify-between gap-4" style={{ borderColor: 'var(--color-border)' }}>
          <div>
            <h2 className="font-semibold">Blocked Outbox Events (Dead Letters)</h2>
            <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
              Redriving resets events to PENDING with the same <span className="font-mono">event_id</span> and never re-executes the Agent.
            </p>
          </div>
          <button
            type="button"
            disabled={redriving || blocked.length === 0}
            onClick={() => void handleRedrive()}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium border cursor-pointer disabled:opacity-50"
            style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)' }}>
            <RotateCcw size={13} /> Redrive All ({blocked.length})
          </button>
        </div>
        <div className="p-5">
          {blocked.length === 0 ? (
            <p className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>No blocked outbox events.</p>
          ) : (
            <div className="rounded-lg border overflow-x-auto" style={{ borderColor: 'var(--color-border)' }}>
              <table className="w-full text-xs">
                <thead>
                  <tr style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                    <th className="text-left px-3 py-2">Event ID</th>
                    <th className="text-left px-3 py-2">Business</th>
                    <th className="text-left px-3 py-2">Target</th>
                    <th className="text-left px-3 py-2">Topic</th>
                    <th className="text-left px-3 py-2">Error</th>
                    <th className="text-right px-3 py-2">Action</th>
                  </tr>
                </thead>
                <tbody>
                  {blocked.map(item => (
                    <tr key={item.event_id} className="border-t" style={{ borderColor: 'var(--color-border)' }}>
                      <td className="px-3 py-2 font-mono">{item.event_id.slice(0, 8)}</td>
                      <td className="px-3 py-2 font-mono">{item.business_user_id}</td>
                      <td className="px-3 py-2 font-mono">{item.target_type}:{item.target_id}</td>
                      <td className="px-3 py-2 font-mono">{item.destination}</td>
                      <td className="px-3 py-2 font-mono" style={{ color: '#ef4444' }}>{item.safe_error_code || 'UNKNOWN'}</td>
                      <td className="px-3 py-2 text-right">
                        <button
                          type="button"
                          disabled={redriving}
                          onClick={() => void handleRedrive([item.event_id])}
                          className="text-xs px-2 py-1 rounded border cursor-pointer"
                          style={{ borderColor: 'var(--color-border)' }}>
                          Redrive
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </section>

      {/* Quarantined Poison Pills */}
      <section className="rounded-xl border" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
        <div className="p-5 border-b flex items-center gap-2" style={{ borderColor: 'var(--color-border)' }}>
          <ShieldAlert size={16} style={{ color: 'var(--color-text-secondary)' }} />
          <div>
            <h2 className="font-semibold">Quarantined Inbound Messages</h2>
            <p className="text-sm mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
              Malformed or unroutable Kafka request records isolated so they do not stall partition consumption.
            </p>
          </div>
        </div>
        <div className="p-5">
          {quarantined.length === 0 ? (
            <p className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>No quarantined inbound messages.</p>
          ) : (
            <div className="rounded-lg border overflow-x-auto" style={{ borderColor: 'var(--color-border)' }}>
              <table className="w-full text-xs">
                <thead>
                  <tr style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                    <th className="text-left px-3 py-2">Topic / Partition / Offset</th>
                    <th className="text-left px-3 py-2">Error Code</th>
                    <th className="text-left px-3 py-2">Preview</th>
                  </tr>
                </thead>
                <tbody>
                  {quarantined.map(item => (
                    <tr key={`${item.cluster_id}:${item.topic_name}:${item.partition_no}:${item.record_offset}`}
                      className="border-t" style={{ borderColor: 'var(--color-border)' }}>
                      <td className="px-3 py-2 font-mono">{item.topic_name}[{item.partition_no}]@{item.record_offset}</td>
                      <td className="px-3 py-2 font-mono" style={{ color: '#ef4444' }}>{item.safe_error_code || 'MALFORMED'}</td>
                      <td className="px-3 py-2 font-mono truncate max-w-md">{item.payload_preview || '—'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </section>
    </div>
  );
}

function MetricCard({ label, value, warn = false }: { label: string; value: number; warn?: boolean }) {
  return (
    <div className="rounded-lg p-3" style={{ background: 'var(--color-bg-tertiary)' }}>
      <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>{label}</div>
      <div className="mt-1 text-lg font-semibold font-mono" style={{ color: warn ? '#ef4444' : 'var(--color-text)' }}>
        {value}
      </div>
    </div>
  );
}

function ToggleRow({ label, hint, checked, onChange }: {
  label: string;
  hint: string;
  checked: boolean;
  onChange: (value: boolean) => void;
}) {
  return (
    <label className="flex items-start gap-3 p-3 rounded-lg border cursor-pointer"
      style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)' }}>
      <input
        type="checkbox"
        checked={checked}
        onChange={e => onChange(e.target.checked)}
        className="mt-1 h-4 w-4 accent-[var(--color-primary)] cursor-pointer"
      />
      <div>
        <div className="text-sm font-medium">{label}</div>
        <div className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>{hint}</div>
      </div>
    </label>
  );
}
