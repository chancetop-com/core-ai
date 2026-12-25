import { useEffect, useState } from 'react';
import { useParams, useNavigate, Link as RouterLink } from 'react-router-dom';
import { ArrowLeft, Bot, User, Wrench, Settings, Zap, Clock, Copy, Check, Link, Database, ShieldCheck, ShieldAlert, ExternalLink } from 'lucide-react';
import { useAuth } from '../../api/auth';
import { api } from '../../api/client';
import type { AgentRunDetail, AgentDefinition, ToolRef } from '../../api/client';
import type { PendingApprovalView } from '../../api/approvals';
import {
  evaluationApi,
  newRequestKey,
  type EvalImportFromRunsResponse,
  type Evaluation,
} from '../../api/evaluation';
import { hasPermission } from '../../api/permissions';
import StatusBadge from '../../components/StatusBadge';
import { OutcomeEvaluationCard, OutcomeGuardBadge } from './OutcomeEvaluationCard';

export default function RunDetail() {
  const { id: runId } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const { user } = useAuth();
  const canManageEvaluation = hasPermission(user?.permissions, 'evaluation.manage');

  const [run, setRun] = useState<AgentRunDetail | null>(null);
  const [agent, setAgent] = useState<AgentDefinition | null>(null);
  const [loading, setLoading] = useState(true);
  const [copied, setCopied] = useState('');

  useEffect(() => {
    if (!runId) return;
    api.agents.getRun(runId).then(r => {
      setRun(r);
      if (r.agent_id) {
        api.agents.get(r.agent_id).then(setAgent).catch(console.error);
      }
    }).catch(console.error).finally(() => setLoading(false));
  }, [runId]);

  if (loading) return <div className="p-6" style={{ color: 'var(--color-text-secondary)' }}>Loading...</div>;
  if (!run) return <div className="p-6">Run not found</div>;

  const duration = run.started_at && run.completed_at
    ? new Date(run.completed_at).getTime() - new Date(run.started_at).getTime()
    : null;

  const inputTokens = run.token_usage?.input || 0;
  const outputTokens = run.token_usage?.output || 0;

  const handleCopy = (text: string, key: string) => {
    navigator.clipboard.writeText(text);
    setCopied(key);
    setTimeout(() => setCopied(''), 2000);
  };

  const roleIcon = (role: string) => {
    switch (role) {
      case 'system': return <Settings size={16} style={{ color: '#8b5cf6' }} />;
      case 'user': return <User size={16} style={{ color: '#3b82f6' }} />;
      case 'assistant': return <Bot size={16} style={{ color: '#22c55e' }} />;
      case 'tool': return <Wrench size={16} style={{ color: '#f59e0b' }} />;
      case 'grader': return <ShieldCheck size={16} style={{ color: '#6366f1' }} />;
      default: return <Bot size={16} style={{ color: 'var(--color-text-secondary)' }} />;
    }
  };

  const roleColor = (role: string) => {
    switch (role) {
      case 'system': return '#8b5cf6';
      case 'user': return '#3b82f6';
      case 'assistant': return '#22c55e';
      case 'tool': return '#f59e0b';
      case 'grader': return '#6366f1';
      default: return 'var(--color-text-secondary)';
    }
  };

  return (
    <div className="p-6">
      <button onClick={() => agent ? navigate(`/agents/${agent.id}`) : navigate('/agents')}
        className="flex items-center gap-1 text-sm mb-4 cursor-pointer"
        style={{ color: 'var(--color-primary)' }}>
        <ArrowLeft size={16} /> Back to Agent
      </button>

      {/* Run Header */}
      <div className="rounded-xl border p-5 mb-6"
        style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        <div className="flex items-center justify-between mb-3">
          <div className="flex items-center gap-3">
            <h1 className="text-xl font-semibold">Run Detail</h1>
            <StatusBadge status={run.status} />
            <OutcomeGuardBadge
              evaluation={run.outcome_evaluation}
              gradeMs={run.stage_latencies_ms?.outcome_grade_ms}
            />
            <span className="px-2 py-0.5 rounded text-xs"
              style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
              {run.triggered_by}
            </span>
          </div>
          <span className="text-xs font-mono" style={{ color: 'var(--color-text-secondary)' }}>{run.id}</span>
        </div>

        <div className="flex gap-6 text-sm flex-wrap" style={{ color: 'var(--color-text-secondary)' }}>
          {duration !== null && (
            <span className="flex items-center gap-1">
              <Clock size={14} /> {duration < 1000 ? `${duration}ms` : `${(duration / 1000).toFixed(2)}s`}
            </span>
          )}
          <span className="flex items-center gap-1">
            <Zap size={14} />
            {inputTokens + outputTokens} tokens
            <span className="text-xs ml-1">({inputTokens} in / {outputTokens} out)</span>
          </span>
          {run.trace_id && (
            <a href={`/traces/${encodeURIComponent(run.trace_id)}`} target="_blank" rel="noopener noreferrer"
              className="inline-flex items-center gap-1 font-mono hover:underline"
              style={{ color: 'var(--color-primary)' }}>
              <Link size={14} /> {run.trace_id.slice(0, 8)}
            </a>
          )}
          {run.started_at && <span>Started: {new Date(run.started_at).toLocaleString()}</span>}
        </div>
        {run.error && (
          <div className="mt-2 p-2 rounded-lg text-sm" style={{ background: 'var(--color-error)', color: 'white', opacity: 0.9 }}>
            Error: {run.error}
          </div>
        )}
        {run.error_stack && (
          <div className="mt-3">
            <div className="text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Stack trace</div>
            <pre className="text-xs whitespace-pre-wrap p-3 rounded-lg overflow-auto max-h-80"
              style={{ background: 'var(--color-bg-tertiary)' }}>{run.error_stack}</pre>
          </div>
        )}
      </div>

      {run.status === 'WAITING_APPROVAL' && run.pending_approval && (
        <RunPendingApprovalCard pending={run.pending_approval} />
      )}

      <div className="grid grid-cols-3 gap-6">
        {/* Left: Transcript */}
        <div className="col-span-2">
          <div className="rounded-xl border overflow-hidden"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <div className="px-4 py-3 border-b font-medium text-sm" style={{ borderColor: 'var(--color-border)' }}>
              Transcript ({run.transcript?.length || 0} messages)
            </div>
            <div className="divide-y" style={{ borderColor: 'var(--color-border)' }}>
              {run.transcript?.map((entry, i) => (
                <div key={i} className="p-4">
                  <div className="flex items-center gap-2 mb-2">
                    {roleIcon(entry.role)}
                    <span className="text-sm font-medium" style={{ color: roleColor(entry.role) }}>
                      {entry.role}
                    </span>
                    {entry.name && (
                      <span className="text-xs font-mono px-2 py-0.5 rounded"
                        style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                        {entry.name}
                      </span>
                    )}
                    {entry.ts && (
                      <span className="text-xs ml-auto" style={{ color: 'var(--color-text-secondary)' }}>
                        {new Date(entry.ts).toLocaleTimeString()}
                      </span>
                    )}
                  </div>

                  {entry.content && (
                    <pre className="text-sm whitespace-pre-wrap p-3 rounded-lg"
                      style={{ background: 'var(--color-bg-tertiary)' }}>
                      {entry.content}
                    </pre>
                  )}

                  {entry.args && (
                    <div className="mt-2">
                      <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Arguments:</span>
                      <pre className="text-xs whitespace-pre-wrap p-2 rounded-lg mt-1 overflow-auto max-h-40"
                        style={{ background: 'var(--color-bg-tertiary)' }}>
                        {tryFormatJson(entry.args)}
                      </pre>
                    </div>
                  )}

                  {entry.result && (
                    <div className="mt-2">
                      <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Result:</span>
                      <pre className="text-xs whitespace-pre-wrap p-2 rounded-lg mt-1 overflow-auto max-h-40"
                        style={{ background: 'var(--color-bg-tertiary)' }}>
                        {tryFormatJson(entry.result)}
                      </pre>
                    </div>
                  )}

                  {entry.status && (entry.role === 'tool' || entry.role === 'grader') && (
                    <span className="inline-block mt-1 text-xs px-2 py-0.5 rounded"
                      style={{
                        background: entry.status === 'success' || entry.status === 'SATISFIED' || entry.status === 'COMPLETED'
                          ? 'rgba(34,197,94,0.1)'
                          : entry.status === 'NEEDS_REVISION'
                            || entry.status === 'MAX_ITERATIONS_REACHED'
                            || entry.status === 'WAIT_USER_APPROVAL'
                            || entry.status === 'wait_user_approval'
                            ? 'rgba(245,158,11,0.12)'
                            : 'rgba(239,68,68,0.1)',
                        color: entry.status === 'success' || entry.status === 'SATISFIED' || entry.status === 'COMPLETED'
                          ? 'var(--color-success)'
                          : entry.status === 'NEEDS_REVISION'
                            || entry.status === 'MAX_ITERATIONS_REACHED'
                            || entry.status === 'WAIT_USER_APPROVAL'
                            || entry.status === 'wait_user_approval'
                            ? '#f59e0b'
                            : 'var(--color-error)',
                      }}>
                      {entry.status}
                    </span>
                  )}
                </div>
              )) || (
                <div className="p-8 text-center text-sm" style={{ color: 'var(--color-text-secondary)' }}>
                  No transcript available
                </div>
              )}
            </div>
          </div>
        </div>

        {/* Right: Outcome Guard & Agent Info */}
        <div className="space-y-4">
          <OutcomeEvaluationCard
            evaluation={run.outcome_evaluation}
            latencies={run.stage_latencies_ms}
            costUsd={run.cost_usd}
            budgetExhausted={run.budget_exhausted}
          />

          {agent && (
            <div className="rounded-xl border p-4"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <h3 className="font-medium text-sm mb-3">Agent Config</h3>
              <dl className="text-xs space-y-2" style={{ color: 'var(--color-text-secondary)' }}>
                <div className="flex justify-between"><dt>Name</dt><dd className="font-medium" style={{ color: 'var(--color-text)' }}>{agent.name}</dd></div>
                <div className="flex justify-between"><dt>Type</dt><dd>{agent.type}</dd></div>
                <div className="flex justify-between"><dt>Model</dt><dd className="font-mono">{agent.model || 'default'}</dd></div>
                <div className="flex justify-between"><dt>Temperature</dt><dd>{agent.temperature ?? 'default'}</dd></div>
                <div className="flex justify-between"><dt>Max Turns</dt><dd>{agent.max_turns || '-'}</dd></div>
                <div className="flex justify-between"><dt>Timeout</dt><dd>{agent.timeout_seconds || 600}s</dd></div>
                <div className="flex justify-between"><dt>Status</dt><dd>{agent.status}</dd></div>
              </dl>
            </div>
          )}

          {canManageEvaluation && run.status === 'COMPLETED' && (
            <ImportRunToEvalCard key={run.id} run={run} />
          )}

          {agent?.tools && agent.tools.length > 0 && (
            <div className="rounded-xl border p-4"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <h3 className="font-medium text-sm mb-3">Tools ({agent.tools.length})</h3>
              <div className="space-y-1">
                {agent.tools.map((t: ToolRef) => (
                  <div key={t.id} className="flex items-center gap-2 text-xs">
                    <Wrench size={12} style={{ color: '#f59e0b' }} />
                    <span className="font-mono">{t.id}</span>
                    {t.type && (
                      <span className="text-[10px] px-1 rounded"
                        style={{ background: t.type === 'MCP' ? '#8b5cf615' : '#f59e0b15',
                          color: t.type === 'MCP' ? '#8b5cf6' : '#f59e0b' }}>
                        {t.type}
                      </span>
                    )}
                  </div>
                ))}
              </div>
            </div>
          )}

          {agent?.system_prompt && (
            <div className="rounded-xl border p-4"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <h3 className="font-medium text-sm mb-3">System Prompt</h3>
              <pre className="text-xs whitespace-pre-wrap p-3 rounded-lg overflow-auto max-h-48"
                style={{ background: 'var(--color-bg-tertiary)' }}>
                {agent.system_prompt}
              </pre>
            </div>
          )}

          {/* Input / Output summary */}
          <div className="rounded-xl border p-4"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <h3 className="font-medium text-sm mb-3">I/O Summary</h3>
            {run.input && (
              <div className="mb-3">
                <div className="flex items-center justify-between mb-1">
                  <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Input</span>
                  <button onClick={() => handleCopy(run.input, 'input')}
                    className="flex items-center gap-1 text-xs px-1.5 py-0.5 rounded cursor-pointer"
                    style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}>
                    {copied === 'input' ? <><Check size={10} style={{ color: 'var(--color-success)' }} /> Copied</> : <><Copy size={10} /> Copy</>}
                  </button>
                </div>
                <pre className="text-xs whitespace-pre-wrap p-2 rounded-lg overflow-auto max-h-32"
                  style={{ background: 'var(--color-bg-tertiary)' }}>
                  {run.input}
                </pre>
              </div>
            )}
            {run.output && (
              <div>
                <div className="flex items-center justify-between mb-1">
                  <span className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Output</span>
                  <button onClick={() => handleCopy(run.output, 'output')}
                    className="flex items-center gap-1 text-xs px-1.5 py-0.5 rounded cursor-pointer"
                    style={{ color: 'var(--color-text-secondary)', background: 'var(--color-bg-tertiary)' }}>
                    {copied === 'output' ? <><Check size={10} style={{ color: 'var(--color-success)' }} /> Copied</> : <><Copy size={10} /> Copy</>}
                  </button>
                </div>
                <pre className="text-xs whitespace-pre-wrap p-2 rounded-lg overflow-auto max-h-32"
                  style={{ background: 'var(--color-bg-tertiary)' }}>
                  {run.output}
                </pre>
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

function ImportRunToEvalCard({ run }: { run: AgentRunDetail }) {
  const [evaluations, setEvaluations] = useState<Evaluation[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [selectedEvaluationId, setSelectedEvaluationId] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [importError, setImportError] = useState<string | null>(null);
  const [importResult, setImportResult] = useState<{
    evaluationId: string;
    response: EvalImportFromRunsResponse;
  } | null>(null);

  useEffect(() => {
    if (!run.agent_id) return;
    let cancelled = false;
    evaluationApi.list(run.agent_id, 0, 100)
      .then(res => {
        if (cancelled) return;
        const list = res.evaluations ?? [];
        setEvaluations(list);
        setSelectedEvaluationId(list[0]?.id ?? '');
        setLoadError(null);
      })
      .catch(e => {
        if (cancelled) return;
        setLoadError(e instanceof Error ? e.message : String(e));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [run.agent_id]);

  const handleImport = async () => {
    if (!selectedEvaluationId || submitting) return;
    setSubmitting(true);
    setImportError(null);
    const targetEvalId = selectedEvaluationId;
    try {
      const response = await evaluationApi.importFromRuns(targetEvalId, {
        request_key: newRequestKey(),
        agent_run_ids: [run.id],
      });
      setImportResult({ evaluationId: targetEvalId, response });
    } catch (e) {
      setImportError(e instanceof Error ? e.message : String(e));
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="rounded-xl border p-4"
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <h3 className="font-medium text-sm mb-1 flex items-center gap-1.5">
        <Database size={14} /> Import to Evaluation
      </h3>
      <p className="text-xs mb-3" style={{ color: 'var(--color-text-secondary)' }}>
        Defaults: DEV split, SUBSET arg match, trajectory on, mock responses off. For more options, open the Evaluation page.
      </p>

      {loading ? (
        <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Loading evaluations...</div>
      ) : loadError ? (
        <div className="rounded-lg border px-2.5 py-2 text-xs"
          style={{ borderColor: 'rgba(239,68,68,0.4)', color: '#ef4444', background: 'rgba(239,68,68,0.06)' }}>
          {loadError}
        </div>
      ) : evaluations.length === 0 ? (
        <div className="text-xs space-y-1.5" style={{ color: 'var(--color-text-secondary)' }}>
          <div>No evaluations for this agent yet.</div>
          <RouterLink
            to="/experiments/evaluations"
            className="inline-block hover:underline"
            style={{ color: 'var(--color-primary)' }}
          >
            Go to Evaluations
          </RouterLink>
        </div>
      ) : (
        <div className="space-y-2.5">
          <label className="block text-xs">
            <span style={{ color: 'var(--color-text-secondary)' }}>Target evaluation</span>
            <select
              value={selectedEvaluationId}
              onChange={e => setSelectedEvaluationId(e.target.value)}
              className="w-full mt-1 px-2.5 py-1.5 rounded-lg border text-xs cursor-pointer"
              style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
            >
              {evaluations.map(ev => (
                <option key={ev.id} value={ev.id}>{ev.name}</option>
              ))}
            </select>
          </label>
          <button
            type="button"
            onClick={handleImport}
            disabled={!selectedEvaluationId || submitting}
            className="w-full px-3 py-1.5 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-40 disabled:cursor-not-allowed"
            style={{ background: 'var(--color-primary)' }}
          >
            {submitting ? 'Importing...' : 'Import this run'}
          </button>
        </div>
      )}

      {importError && (
        <div className="mt-2.5 rounded-lg border px-2.5 py-2 text-xs"
          style={{ borderColor: 'rgba(239,68,68,0.4)', color: '#ef4444', background: 'rgba(239,68,68,0.06)' }}>
          {importError}
        </div>
      )}

      {importResult && (
        <div className="mt-2.5 rounded-lg border px-2.5 py-2 text-xs space-y-1"
          style={{ borderColor: 'rgba(34,197,94,0.4)', background: 'rgba(34,197,94,0.06)' }}>
          <div style={{ color: '#22c55e' }} className="font-medium">
            Imported into dataset v{importResult.response.dataset.revision} (
            {importResult.response.dataset.case_count}{' '}
            {importResult.response.dataset.case_count === 1 ? 'case' : 'cases'})
          </div>
          <RouterLink
            to={`/experiments/evaluations/${importResult.evaluationId}`}
            className="inline-block hover:underline"
            style={{ color: 'var(--color-primary)' }}
          >
            Open evaluation
          </RouterLink>
          {importResult.response.warnings && importResult.response.warnings.length > 0 && (
            <ul className="list-disc pl-4 space-y-0.5" style={{ color: '#eab308' }}>
              {importResult.response.warnings.map((warning, idx) => (
                <li key={idx}>{warning}</li>
              ))}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}

function resolveRunApprovalTarget(pending: PendingApprovalView): { inAppPath?: string; externalUrl?: string } {
  const url = pending.approval_page_url?.trim();
  if (url) {
    if (url.startsWith('/approvals/')) {
      return { inAppPath: url };
    }
    try {
      const parsed = new URL(url);
      if (parsed.protocol === 'https:' || parsed.protocol === 'http:') {
        if (typeof window !== 'undefined' && parsed.origin === window.location.origin && parsed.pathname.startsWith('/approvals/')) {
          return { inAppPath: `${parsed.pathname}${parsed.search}` };
        }
        return { externalUrl: url };
      }
    } catch {
      // fall through
    }
  }
  if (pending.approval_id) {
    return { inAppPath: `/approvals/${encodeURIComponent(pending.approval_id)}` };
  }
  return {};
}

function isSafeHttpsUrl(url?: string | null): boolean {
  if (!url) return false;
  try {
    return new URL(url).protocol === 'https:';
  } catch {
    return false;
  }
}

function RunPendingApprovalCard({ pending }: { pending: PendingApprovalView }) {
  const target = resolveRunApprovalTarget(pending);
  return (
    <div
      data-testid="run-pending-approval-card"
      className="rounded-xl border p-5 mb-6"
      style={{ background: 'var(--color-bg-secondary)', borderColor: '#f59e0b' }}>
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <div className="flex items-center gap-2">
            <ShieldAlert size={18} style={{ color: '#f59e0b' }} />
            <h2 className="text-base font-semibold" style={{ color: 'var(--color-text)' }}>
              Pending Tool Approval
            </h2>
            {pending.tool_source_type && (
              <span
                className="text-xs px-2 py-0.5 rounded font-medium"
                style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                {pending.tool_source_type}
              </span>
            )}
          </div>
          <div className="text-sm font-mono font-medium" style={{ color: 'var(--color-text)' }}>
            {pending.tool_name}
          </div>
          <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
            {pending.wait_expires_at
              ? `Wait expires: ${new Date(pending.wait_expires_at).toLocaleString()}`
              : 'Wait timeout: No automatic expiration'}
          </div>
        </div>

        <div className="flex items-center gap-2">
          {target.inAppPath && (
            <RouterLink
              to={target.inAppPath}
              className="inline-flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs font-medium"
              style={{ background: 'var(--color-primary)', color: 'white' }}>
              <ExternalLink size={14} /> Open Approval Page
            </RouterLink>
          )}
          {!target.inAppPath && target.externalUrl && (
            <a
              href={target.externalUrl}
              target="_blank"
              rel="noopener noreferrer"
              className="inline-flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs font-medium"
              style={{ background: 'var(--color-primary)', color: 'white' }}>
              <ExternalLink size={14} /> Open Approval Page
            </a>
          )}
          {isSafeHttpsUrl(pending.business_guide_url) && (
            <a
              href={pending.business_guide_url!}
              target="_blank"
              rel="noopener noreferrer"
              className="inline-flex items-center gap-1.5 rounded-lg border px-3 py-2 text-xs font-medium"
              style={{ borderColor: 'var(--color-border)', color: 'var(--color-text)' }}>
              <ExternalLink size={14} /> Business Guide
            </a>
          )}
        </div>
      </div>

      {pending.canonical_args_json && (
        <div className="mt-3">
          <div className="text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Frozen Arguments
          </div>
          <pre
            className="text-xs whitespace-pre-wrap p-3 rounded-lg overflow-auto max-h-48 font-mono"
            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
            {tryFormatJson(pending.canonical_args_json)}
          </pre>
        </div>
      )}

      {pending.args_sha256 && (
        <div className="mt-2 text-[11px] font-mono" style={{ color: 'var(--color-text-muted)' }}>
          args_sha256: {pending.args_sha256}
        </div>
      )}
    </div>
  );
}

function tryFormatJson(str: string): string {
  try {
    return JSON.stringify(JSON.parse(str), null, 2);
  } catch {
    return str;
  }
}
