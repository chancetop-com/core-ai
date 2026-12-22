import { useEffect, useMemo, useState } from 'react';
import { Database, RefreshCw } from 'lucide-react';
import { api, type AgentRun } from '../../api/client';
import {
  evaluationApi,
  newRequestKey,
  type EvalArgMatchMode,
  type EvalDatasetSplit,
  type EvalImportFromRunsRequest,
  type EvalImportFromRunsResponse,
} from '../../api/evaluation';

export interface ImportFromRunsPanelProps {
  evaluationId: string;
  agentId: string;
  onImported?: () => void | Promise<void>;
}

const SPLITS: EvalDatasetSplit[] = ['DEV', 'VALIDATION', 'HOLDOUT'];
const ARG_MATCH_MODES: EvalArgMatchMode[] = ['SUBSET', 'EXACT', 'IGNORE'];

function formatTime(value?: string) {
  return value ? new Date(value).toLocaleString() : '-';
}

function summarizeInput(input?: string, maxLength = 120): string {
  if (!input || !input.trim()) return '(empty input)';
  const singleLine = input.replace(/\s+/g, ' ').trim();
  return singleLine.length > maxLength ? `${singleLine.slice(0, maxLength)}...` : singleLine;
}

export default function ImportFromRunsPanel({ evaluationId, agentId, onImported }: ImportFromRunsPanelProps) {
  const [runs, setRuns] = useState<AgentRun[]>([]);
  const [loadingRuns, setLoadingRuns] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [refreshTick, setRefreshTick] = useState(0);

  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [name, setName] = useState('');
  const [split, setSplit] = useState<EvalDatasetSplit>('DEV');
  const [argMatchMode, setArgMatchMode] = useState<EvalArgMatchMode>('SUBSET');
  const [includeTrajectory, setIncludeTrajectory] = useState(true);
  const [includeMockResponses, setIncludeMockResponses] = useState(false);
  const [tagsInput, setTagsInput] = useState('');

  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [result, setResult] = useState<EvalImportFromRunsResponse | null>(null);

  useEffect(() => {
    let cancelled = false;
    api.agents.runs(agentId, { status: 'COMPLETED', limit: 50 })
      .then(res => {
        if (cancelled) return;
        const completed = (res.runs ?? []).filter(run => run.status === 'COMPLETED');
        setRuns(completed);
        setSelectedIds(prev => {
          const valid = new Set(completed.map(run => run.id));
          return prev.filter(id => valid.has(id));
        });
        setLoadError(null);
      })
      .catch(e => {
        if (cancelled) return;
        setLoadError(e instanceof Error ? e.message : String(e));
      })
      .finally(() => {
        if (!cancelled) setLoadingRuns(false);
      });
    return () => {
      cancelled = true;
    };
  }, [agentId, refreshTick]);

  const selectedSet = useMemo(() => new Set(selectedIds), [selectedIds]);
  const orderedSelectedIds = useMemo(
    () => runs.filter(run => selectedSet.has(run.id)).map(run => run.id),
    [runs, selectedSet],
  );

  const toggleRun = (runId: string) => {
    setSelectedIds(prev => (prev.includes(runId) ? prev.filter(id => id !== runId) : [...prev, runId]));
  };

  const handleRefresh = () => {
    setLoadingRuns(true);
    setLoadError(null);
    setRefreshTick(tick => tick + 1);
  };

  const handleImport = async () => {
    if (orderedSelectedIds.length === 0 || submitting) return;
    setSubmitting(true);
    setSubmitError(null);
    try {
      const trimmedName = name.trim();
      const parsedTags = tagsInput
        .split(',')
        .map(tag => tag.trim())
        .filter(Boolean);

      const payload: EvalImportFromRunsRequest = {
        request_key: newRequestKey(),
        agent_run_ids: orderedSelectedIds,
        split,
        default_arg_match_mode: argMatchMode,
        include_trajectory: includeTrajectory,
        include_mock_responses: includeMockResponses,
        ...(trimmedName ? { name: trimmedName } : {}),
        ...(parsedTags.length > 0 ? { tags: parsedTags } : {}),
      };

      const response = await evaluationApi.importFromRuns(evaluationId, payload);
      setResult(response);
      setSelectedIds([]);
      await onImported?.();
    } catch (e) {
      setSubmitError(e instanceof Error ? e.message : String(e));
    } finally {
      setSubmitting(false);
    }
  };

  const selectedCount = orderedSelectedIds.length;
  const submitLabel = submitting
    ? 'Importing...'
    : `Import ${selectedCount} selected ${selectedCount === 1 ? 'run' : 'runs'}`;

  return (
    <div className="rounded-xl border p-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <div className="flex items-start justify-between gap-4 mb-3">
        <div>
          <h2 className="font-medium flex items-center gap-2">
            <Database size={16} /> Import from runs
          </h2>
          <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Convert completed production runs for this agent into an immutable dataset revision. Each selected run becomes one case.
          </p>
        </div>
        <button
          type="button"
          onClick={handleRefresh}
          disabled={loadingRuns}
          className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg border text-xs cursor-pointer disabled:opacity-50"
          style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
        >
          <RefreshCw size={13} className={loadingRuns ? 'animate-spin' : ''} /> Refresh
        </button>
      </div>

      {loadError && (
        <div className="mb-3 rounded-lg border px-3 py-2 text-xs"
          style={{ borderColor: 'rgba(239,68,68,0.4)', color: '#ef4444', background: 'rgba(239,68,68,0.06)' }}>
          {loadError}
        </div>
      )}

      <div className="rounded-lg border overflow-hidden mb-4" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
        {loadingRuns ? (
          <div className="px-4 py-6 text-center text-sm" style={{ color: 'var(--color-text-secondary)' }}>
            Loading completed runs...
          </div>
        ) : runs.length === 0 ? (
          <div className="px-4 py-6 text-center text-sm" style={{ color: 'var(--color-text-secondary)' }}>
            No completed runs for this agent yet.
          </div>
        ) : (
          <div className="max-h-60 overflow-auto divide-y" style={{ borderColor: 'var(--color-border)' }}>
            {runs.map(run => {
              const checked = selectedSet.has(run.id);
              return (
                <label
                  key={run.id}
                  className="flex items-center gap-3 px-3 py-2 text-sm cursor-pointer"
                  style={{ borderColor: 'var(--color-border)' }}
                >
                  <input
                    type="checkbox"
                    aria-label={`Select run ${run.id}`}
                    checked={checked}
                    onChange={() => toggleRun(run.id)}
                    className="cursor-pointer shrink-0"
                  />
                  <span className="font-mono text-xs shrink-0 w-28 truncate" title={run.id}>
                    {run.id.slice(0, 12)}
                  </span>
                  <span className="text-xs shrink-0 w-40 truncate" style={{ color: 'var(--color-text-secondary)' }}>
                    {formatTime(run.started_at)}
                  </span>
                  <span className="text-xs truncate flex-1" title={run.input || ''}>
                    {summarizeInput(run.input)}
                  </span>
                </label>
              );
            })}
          </div>
        )}
      </div>

      <div className="grid grid-cols-2 gap-3 mb-3">
        <label className="text-xs">
          <span style={{ color: 'var(--color-text-secondary)' }}>Dataset name (optional)</span>
          <input
            type="text"
            value={name}
            onChange={e => setName(e.target.value)}
            placeholder="Default: from-runs-<timestamp>"
            className="w-full mt-1 px-3 py-2 rounded-lg border text-sm outline-none"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
          />
        </label>
        <label className="text-xs">
          <span style={{ color: 'var(--color-text-secondary)' }}>Tags (comma-separated, optional)</span>
          <input
            type="text"
            value={tagsInput}
            onChange={e => setTagsInput(e.target.value)}
            placeholder="e.g. prod, regression"
            className="w-full mt-1 px-3 py-2 rounded-lg border text-sm outline-none"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
          />
        </label>
        <label className="text-xs">
          <span style={{ color: 'var(--color-text-secondary)' }}>Split</span>
          <select
            value={split}
            onChange={e => setSplit(e.target.value as EvalDatasetSplit)}
            className="w-full mt-1 px-3 py-2 rounded-lg border text-sm cursor-pointer"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
          >
            {SPLITS.map(item => <option key={item} value={item}>{item}</option>)}
          </select>
        </label>
        <label className="text-xs">
          <span style={{ color: 'var(--color-text-secondary)' }}>Default arg match mode</span>
          <select
            value={argMatchMode}
            onChange={e => setArgMatchMode(e.target.value as EvalArgMatchMode)}
            className="w-full mt-1 px-3 py-2 rounded-lg border text-sm cursor-pointer"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
          >
            {ARG_MATCH_MODES.map(item => <option key={item} value={item}>{item}</option>)}
          </select>
        </label>
      </div>

      <div className="flex flex-wrap items-center gap-5 mb-4 text-sm">
        <label className="flex items-center gap-2 cursor-pointer">
          <input
            type="checkbox"
            checked={includeTrajectory}
            onChange={e => setIncludeTrajectory(e.target.checked)}
            className="cursor-pointer"
          />
          <span>Include trajectory</span>
        </label>
        <label className="flex items-center gap-2 cursor-pointer">
          <input
            type="checkbox"
            checked={includeMockResponses}
            onChange={e => setIncludeMockResponses(e.target.checked)}
            className="cursor-pointer"
          />
          <span>Include mock responses</span>
        </label>
      </div>

      <div className="flex items-center gap-3">
        <button
          type="button"
          onClick={handleImport}
          disabled={selectedCount === 0 || submitting}
          className="px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-40 disabled:cursor-not-allowed"
          style={{ background: 'var(--color-primary)' }}
        >
          {submitLabel}
        </button>
      </div>

      {submitError && (
        <div className="mt-3 rounded-lg border px-3 py-2 text-sm"
          style={{ borderColor: 'rgba(239,68,68,0.4)', color: '#ef4444', background: 'rgba(239,68,68,0.06)' }}>
          {submitError}
        </div>
      )}

      {result && (
        <div className="mt-3 rounded-lg border px-3 py-2.5 text-sm space-y-1.5"
          style={{ borderColor: 'rgba(34,197,94,0.4)', background: 'rgba(34,197,94,0.06)' }}>
          <div style={{ color: '#22c55e' }} className="font-medium">
            Imported {result.imported_count} {result.imported_count === 1 ? 'run' : 'runs'} into dataset v{result.dataset.revision}
          </div>
          {result.skipped_duplicate_run_ids && result.skipped_duplicate_run_ids.length > 0 && (
            <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              Skipped duplicate runs: <span className="font-mono">{result.skipped_duplicate_run_ids.join(', ')}</span>
            </div>
          )}
          {result.already_in_previous_revision_run_ids && result.already_in_previous_revision_run_ids.length > 0 && (
            <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              Already in previous revision: <span className="font-mono">{result.already_in_previous_revision_run_ids.join(', ')}</span>
            </div>
          )}
          {result.warnings && result.warnings.length > 0 && (
            <ul className="list-disc pl-5 text-xs space-y-0.5" style={{ color: '#eab308' }}>
              {result.warnings.map((warning, idx) => (
                <li key={idx}>{warning}</li>
              ))}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}
