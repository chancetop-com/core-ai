import { useState } from 'react';
import { ShieldCheck, ShieldAlert, ShieldX, Shield, ChevronDown, ChevronRight, Clock, AlertTriangle } from 'lucide-react';
import type {
  AgentBudgetConfig,
  AgentDoomLoopConfig,
  AgentOutcomeGuardConfig,
  OutcomeEvaluation,
  StageLatencies,
} from '../../api/client';

function statusStyle(status?: string | null): { bg: string; fg: string; label: string } {
  switch (status) {
    case 'SATISFIED':
      return { bg: 'rgba(34,197,94,0.12)', fg: '#22c55e', label: 'SATISFIED' };
    case 'NEEDS_REVISION':
    case 'MAX_ITERATIONS_REACHED':
      return { bg: 'rgba(245,158,11,0.14)', fg: '#f59e0b', label: status };
    case 'GRADER_ERROR':
      return { bg: 'rgba(239,68,68,0.14)', fg: '#ef4444', label: 'GRADER_ERROR' };
    default:
      return { bg: 'var(--color-bg-tertiary)', fg: 'var(--color-text-secondary)', label: status || 'NOT_EVALUATED' };
  }
}

function StatusIcon({ status, size = 13 }: { status?: string | null; size?: number }) {
  const { fg } = statusStyle(status);
  if (status === 'SATISFIED') return <ShieldCheck size={size} style={{ color: fg }} />;
  if (status === 'GRADER_ERROR') return <ShieldX size={size} style={{ color: fg }} />;
  if (status === 'MAX_ITERATIONS_REACHED' || status === 'NEEDS_REVISION') return <ShieldAlert size={size} style={{ color: fg }} />;
  return <Shield size={size} style={{ color: fg }} />;
}

function formatMs(ms?: number | null): string {
  if (ms == null) return '-';
  return ms < 1000 ? `${ms}ms` : `${(ms / 1000).toFixed(2)}s`;
}

export function OutcomeGuardBadge({
  evaluation,
  gradeMs,
}: {
  evaluation?: OutcomeEvaluation | null;
  gradeMs?: number | null;
}) {
  if (!evaluation) return null;
  const style = statusStyle(evaluation.status);
  return (
    <span
      className="inline-flex items-center gap-1 px-2 py-0.5 rounded text-[11px] font-medium"
      style={{ background: style.bg, color: style.fg }}
      title={evaluation.error_message || `Grader ${style.label}`}
    >
      <StatusIcon status={evaluation.status} size={11} />
      <span>Guard: {style.label}</span>
      {evaluation.iterations_used != null && evaluation.iterations_used > 0 && (
        <span className="opacity-80">({evaluation.iterations_used}x)</span>
      )}
      {gradeMs != null && gradeMs > 0 && (
        <span className="opacity-75 font-mono">{formatMs(gradeMs)}</span>
      )}
    </span>
  );
}

export function OutcomeEvaluationCard({
  evaluation,
  latencies,
  costUsd,
  budgetExhausted,
  compact = false,
}: {
  evaluation?: OutcomeEvaluation | null;
  latencies?: StageLatencies | null;
  costUsd?: number | null;
  budgetExhausted?: boolean | null;
  compact?: boolean;
}) {
  const hasLatencies = latencies && Object.values(latencies).some(v => v != null && v > 0);
  if (!evaluation && !hasLatencies && costUsd == null && !budgetExhausted) {
    return null;
  }

  const style = statusStyle(evaluation?.status);
  const probeEntries = Object.entries(evaluation?.probe_scores || {});
  const failedCriteria = evaluation?.failed_criteria || [];

  return (
    <div
      className={`rounded-xl border ${compact ? 'p-3' : 'p-4'}`}
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
    >
      <div className="flex items-center justify-between gap-2 mb-3">
        <h3 className="font-medium text-sm flex items-center gap-1.5">
          <StatusIcon status={evaluation?.status} size={15} />
          Outcome Guard / Grader
        </h3>
        {evaluation ? (
          <span
            className="text-xs font-medium px-2 py-0.5 rounded"
            style={{ background: style.bg, color: style.fg }}
          >
            {style.label}
          </span>
        ) : (
          <span
            className="text-xs px-2 py-0.5 rounded"
            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}
          >
            Not called
          </span>
        )}
      </div>

      {evaluation && (
        <dl className="text-xs space-y-1.5 mb-3" style={{ color: 'var(--color-text-secondary)' }}>
          <div className="flex justify-between gap-2">
            <dt>Grader Mode</dt>
            <dd className="font-mono" style={{ color: 'var(--color-text)' }}>
              {evaluation.grader_mode || 'DEFAULT'}
            </dd>
          </div>
          <div className="flex justify-between gap-2">
            <dt>Iterations Used</dt>
            <dd className="font-mono" style={{ color: 'var(--color-text)' }}>
              {evaluation.iterations_used ?? 0}
            </dd>
          </div>
          <div className="flex justify-between gap-2">
            <dt>Schema Valid</dt>
            <dd style={{ color: evaluation.schema_valid === false ? '#ef4444' : evaluation.schema_valid === true ? '#22c55e' : 'var(--color-text)' }}>
              {evaluation.schema_valid == null ? '-' : evaluation.schema_valid ? 'Yes' : 'No'}
            </dd>
          </div>
          {evaluation.evidence_truncated && (
            <div className="flex justify-between gap-2">
              <dt>Evidence Truncated</dt>
              <dd style={{ color: '#f59e0b' }}>Yes</dd>
            </div>
          )}
          {evaluation.grader_degraded && (
            <div className="flex justify-between gap-2">
              <dt>Grader Degraded</dt>
              <dd style={{ color: '#f59e0b' }}>Yes (Fail-Open)</dd>
            </div>
          )}
          {costUsd != null && (
            <div className="flex justify-between gap-2">
              <dt>Run Cost</dt>
              <dd className="font-mono" style={{ color: 'var(--color-text)' }}>
                ${costUsd.toFixed(4)}
                {budgetExhausted ? ' (Budget Exhausted)' : ''}
              </dd>
            </div>
          )}
        </dl>
      )}

      {evaluation?.error_message && (
        <div
          className="mb-3 rounded-lg border px-2.5 py-2 text-xs flex items-start gap-1.5"
          style={{ borderColor: 'rgba(239,68,68,0.4)', background: 'rgba(239,68,68,0.08)', color: '#ef4444' }}
        >
          <AlertTriangle size={13} className="shrink-0 mt-0.5" />
          <span>{evaluation.error_message}</span>
        </div>
      )}

      {failedCriteria.length > 0 && (
        <div className="mb-3">
          <div className="text-[11px] font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Failed Criteria ({failedCriteria.length})
          </div>
          <div className="flex flex-wrap gap-1">
            {failedCriteria.map((criterion, idx) => (
              <span
                key={`${criterion}-${idx}`}
                className="text-[11px] font-mono px-1.5 py-0.5 rounded"
                style={{ background: 'rgba(239,68,68,0.12)', color: '#ef4444' }}
              >
                {criterion}
              </span>
            ))}
          </div>
        </div>
      )}

      {probeEntries.length > 0 && (
        <div className="mb-3">
          <div className="text-[11px] font-medium mb-1.5" style={{ color: 'var(--color-text-secondary)' }}>
            Decision Probe Scores ({probeEntries.length})
          </div>
          <div className="space-y-1.5">
            {probeEntries.map(([name, score]) => {
              const clamped = Math.max(0, Math.min(1, Number(score) || 0));
              const barColor = clamped >= 0.65 ? '#ef4444' : clamped >= 0.25 ? '#f59e0b' : '#22c55e';
              return (
                <div key={name} className="text-[11px]">
                  <div className="flex items-center justify-between gap-2 mb-0.5">
                    <span className="font-mono truncate" style={{ color: 'var(--color-text)' }} title={name}>
                      {name}
                    </span>
                    <span className="font-mono shrink-0" style={{ color: barColor }}>
                      {score.toFixed(3)}
                    </span>
                  </div>
                  <div className="w-full h-1.5 rounded-full overflow-hidden" style={{ background: 'var(--color-bg-tertiary)' }}>
                    <div
                      className="h-full rounded-full"
                      style={{ width: `${Math.max(3, Math.round(clamped * 100))}%`, background: barColor }}
                    />
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      )}

      {hasLatencies && latencies && (
        <div>
          <div className="text-[11px] font-medium mb-1.5 flex items-center gap-1" style={{ color: 'var(--color-text-secondary)' }}>
            <Clock size={11} /> Stage Latencies
          </div>
          <div className="grid grid-cols-2 gap-1.5 text-[11px]">
            {[
              ['Grader', latencies.outcome_grade_ms],
              ['Decision', latencies.decision_ms],
              ['LLM', latencies.llm_ms],
              ['MCP', latencies.mcp_ms],
              ['Queue', latencies.queue_wait_ms],
              ['Total', latencies.total_ms],
            ]
              .filter(([, val]) => val != null)
              .map(([label, val]) => (
                <div
                  key={String(label)}
                  className="flex items-center justify-between px-2 py-1 rounded"
                  style={{ background: 'var(--color-bg-tertiary)' }}
                >
                  <span style={{ color: 'var(--color-text-secondary)' }}>{label}</span>
                  <span className="font-mono" style={{ color: 'var(--color-text)' }}>
                    {formatMs(val as number)}
                  </span>
                </div>
              ))}
          </div>
        </div>
      )}
    </div>
  );
}

export function OutcomeGuardConfigCard({
  guard,
  budget,
  doomLoop,
  responseSchemaStrict,
  decideFailClosed,
}: {
  guard?: AgentOutcomeGuardConfig | null;
  budget?: AgentBudgetConfig | null;
  doomLoop?: AgentDoomLoopConfig | null;
  responseSchemaStrict?: boolean | null;
  decideFailClosed?: boolean | null;
}) {
  const [expanded, setExpanded] = useState(Boolean(guard?.enabled));
  if (!guard && !budget && !doomLoop && responseSchemaStrict == null && decideFailClosed == null) {
    return null;
  }
  const probes = guard?.probes || [];

  return (
    <div
      id="agent-section-outcome-guard"
      className="rounded-xl border p-4"
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
    >
      <button
        type="button"
        onClick={() => setExpanded(prev => !prev)}
        className="w-full flex items-center justify-between gap-2 cursor-pointer text-left"
      >
        <div className="flex items-center gap-2">
          {expanded ? <ChevronDown size={15} /> : <ChevronRight size={15} />}
          <ShieldCheck size={16} style={{ color: guard?.enabled ? '#22c55e' : 'var(--color-text-secondary)' }} />
          <h3 className="font-medium text-sm">Outcome Guard & Harness</h3>
          <span
            className="text-[10px] px-1.5 py-0.5 rounded-full font-medium"
            style={{
              background: guard?.enabled ? 'rgba(34,197,94,0.12)' : 'var(--color-bg-tertiary)',
              color: guard?.enabled ? '#22c55e' : 'var(--color-text-secondary)',
            }}
          >
            {guard?.enabled ? `Enabled · ${probes.length} probes` : 'Configured'}
          </span>
        </div>
        {guard?.grader_mode && (
          <span className="text-[11px] font-mono" style={{ color: 'var(--color-text-secondary)' }}>
            {guard.grader_mode}
          </span>
        )}
      </button>

      {expanded && (
        <div className="mt-3 pt-3 border-t space-y-3 text-xs" style={{ borderColor: 'var(--color-border)' }}>
          {guard && (
            <div className="grid grid-cols-2 gap-2">
              <div className="p-2 rounded-lg" style={{ background: 'var(--color-bg-tertiary)' }}>
                <div className="text-[10px] uppercase" style={{ color: 'var(--color-text-secondary)' }}>Rubric Ref</div>
                <div className="font-mono break-all mt-0.5">{guard.rubric_ref || '(inline rubric)'}</div>
              </div>
              <div className="p-2 rounded-lg" style={{ background: 'var(--color-bg-tertiary)' }}>
                <div className="text-[10px] uppercase" style={{ color: 'var(--color-text-secondary)' }}>LLM Grader / Iterations</div>
                <div className="font-mono mt-0.5">
                  {guard.llm_grader_model || 'default'} · max {guard.max_iterations ?? 2}x · {guard.on_grader_error || 'FAIL_CLOSED'}
                </div>
              </div>
              <div className="p-2 rounded-lg" style={{ background: 'var(--color-bg-tertiary)' }}>
                <div className="text-[10px] uppercase" style={{ color: 'var(--color-text-secondary)' }}>Required Evidence Tools</div>
                <div className="font-mono mt-0.5">{(guard.required_evidence_tools || []).join(', ') || '-'}</div>
              </div>
              <div className="p-2 rounded-lg" style={{ background: 'var(--color-bg-tertiary)' }}>
                <div className="text-[10px] uppercase" style={{ color: 'var(--color-text-secondary)' }}>Escalation Paths / Gray Zone</div>
                <div className="font-mono mt-0.5">
                  {(guard.escalation_trigger_json_paths || []).join(', ') || '-'} · [{guard.gray_zone_low ?? 0.25}, {guard.gray_zone_high ?? 0.65}]
                </div>
              </div>
            </div>
          )}

          {probes.length > 0 && (
            <div>
              <div className="text-[11px] font-medium mb-1.5" style={{ color: 'var(--color-text-secondary)' }}>
                Probes ({probes.length})
              </div>
              <div className="space-y-1.5 max-h-60 overflow-y-auto">
                {probes.map(probe => (
                  <div
                    key={probe.name}
                    className="p-2 rounded-lg border"
                    style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <span className="font-mono font-medium">{probe.name}</span>
                      <span className="font-mono text-[10px]" style={{ color: 'var(--color-text-secondary)' }}>
                        {probe.type} · fail={probe.fail_when ?? 'true'} &gt;= {probe.fail_threshold ?? 0.65}
                      </span>
                    </div>
                    {probe.instructions && (
                      <p className="mt-1 text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>
                        {probe.instructions}
                      </p>
                    )}
                  </div>
                ))}
              </div>
            </div>
          )}

          {(budget || doomLoop || responseSchemaStrict != null || decideFailClosed != null) && (
            <div className="flex flex-wrap gap-2 pt-1 text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>
              {responseSchemaStrict != null && (
                <span className="px-2 py-0.5 rounded" style={{ background: 'var(--color-bg-tertiary)' }}>
                  Strict Schema: {responseSchemaStrict ? 'On' : 'Off'}
                </span>
              )}
              {decideFailClosed != null && (
                <span className="px-2 py-0.5 rounded" style={{ background: 'var(--color-bg-tertiary)' }}>
                  Decide Fail-Closed: {decideFailClosed ? 'On' : 'Off'}
                </span>
              )}
              {budget && (
                <span className="px-2 py-0.5 rounded font-mono" style={{ background: 'var(--color-bg-tertiary)' }}>
                  Budget: {budget.max_tokens ?? '-'} tok / ${budget.max_cost_usd ?? '-'} / {budget.max_time_seconds ?? '-'}s
                </span>
              )}
              {doomLoop && (
                <span className="px-2 py-0.5 rounded font-mono" style={{ background: 'var(--color-bg-tertiary)' }}>
                  DoomLoop: {doomLoop.enabled === false ? 'Off' : `w=${doomLoop.window_size ?? 6}, t=${doomLoop.threshold ?? 3}`}
                </span>
              )}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
