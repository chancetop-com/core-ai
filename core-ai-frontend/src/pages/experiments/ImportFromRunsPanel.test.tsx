import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthContext, type AuthUser } from '../../api/auth';
import { api, type AgentRun } from '../../api/client';
import {
  evaluationApi,
  type EvalImportFromRunsResponse,
  type Evaluation,
} from '../../api/evaluation';
import EvaluationDetail from './EvaluationDetail';
import ImportFromRunsPanel from './ImportFromRunsPanel';

function makeRun(overrides: Partial<AgentRun> = {}): AgentRun {
  return {
    id: 'run-completed-1',
    agent_id: 'agent-1',
    user_id: 'user-1',
    triggered_by: 'api',
    status: 'COMPLETED',
    input: 'Summarize quarterly revenue trends',
    output: 'Revenue grew 12% QoQ.',
    error: '',
    token_usage: { input: 100, output: 50 },
    started_at: '2026-12-22T05:00:00Z',
    completed_at: '2026-12-22T05:00:10Z',
    ...overrides,
  };
}

const EVAL_MANAGER: AuthUser = {
  apiKey: 'k',
  userId: 'user-1',
  name: 'Evaluator',
  role: 'user',
  permissions: ['evaluation.manage'],
};

const EVAL_VIEWER: AuthUser = {
  apiKey: 'k',
  userId: 'user-2',
  name: 'Viewer',
  role: 'user',
  permissions: ['evaluation.view'],
};

const SAMPLE_EVALUATION: Evaluation = {
  id: 'eval-1',
  owner_id: 'user-1',
  agent_id: 'agent-1',
  name: 'Support Agent Eval',
  baseline_generation: 1,
  created_at: '2026-12-20T00:00:00Z',
  updated_at: '2026-12-22T00:00:00Z',
};

describe('ImportFromRunsPanel', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('loads COMPLETED runs for the agent and filters out non-COMPLETED runs defensively', async () => {
    const runsSpy = vi.spyOn(api.agents, 'runs').mockResolvedValue({
      runs: [
        makeRun({ id: 'run-ok-1', status: 'COMPLETED', input: 'First completed input' }),
        makeRun({ id: 'run-bad-1', status: 'RUNNING', input: 'Still running input' }),
        makeRun({ id: 'run-fail-1', status: 'FAILED', input: 'Failed run input' }),
      ],
      total: 3,
    });

    render(<ImportFromRunsPanel evaluationId="eval-1" agentId="agent-1" />);

    expect(await screen.findByText('First completed input')).toBeTruthy();
    expect(runsSpy).toHaveBeenCalledWith('agent-1', { status: 'COMPLETED', limit: 50 });
    expect(screen.queryByText('Still running input')).toBeNull();
    expect(screen.queryByText('Failed run input')).toBeNull();
    expect(screen.getByRole('button', { name: /import 0 selected runs/i })).toHaveProperty('disabled', true);
  });

  it('shows an empty state when no completed runs exist', async () => {
    vi.spyOn(api.agents, 'runs').mockResolvedValue({ runs: [], total: 0 });

    render(<ImportFromRunsPanel evaluationId="eval-1" agentId="agent-1" />);

    expect(await screen.findByText(/no completed runs for this agent yet/i)).toBeTruthy();
  });

  it('submits selected runs and form options, displays result, and triggers onImported', async () => {
    vi.spyOn(api.agents, 'runs').mockResolvedValue({
      runs: [
        makeRun({ id: 'run-1', input: 'Question one' }),
        makeRun({ id: 'run-2', input: 'Question two' }),
      ],
      total: 2,
    });

    const response: EvalImportFromRunsResponse = {
      dataset: {
        id: 'ds-3',
        evaluation_id: 'eval-1',
        revision: 4,
        status: 'READY',
        case_count: 2,
        content_hash: 'deadbeef1234',
        manifest_json: '{}',
        created_by: 'user-1',
        created_at: '2026-12-22T06:00:00Z',
      },
      imported_count: 2,
      skipped_duplicate_run_ids: ['run-dup'],
      already_in_previous_revision_run_ids: ['run-prev'],
      warnings: ['Tool trace truncated on run-2'],
    };

    const importSpy = vi.spyOn(evaluationApi, 'importFromRuns').mockResolvedValue(response);
    const onImported = vi.fn();

    render(<ImportFromRunsPanel evaluationId="eval-1" agentId="agent-1" onImported={onImported} />);

    const user = userEvent.setup();
    const cb1 = await screen.findByLabelText('Select run run-1');
    const cb2 = screen.getByLabelText('Select run run-2');

    await user.click(cb1);
    await user.click(cb2);

    await user.type(screen.getByLabelText(/dataset name/i), '  dec-prod-set  ');
    await user.selectOptions(screen.getByLabelText(/^split$/i), 'HOLDOUT');
    await user.selectOptions(screen.getByLabelText(/arg match mode/i), 'EXACT');
    await user.click(screen.getByLabelText(/include trajectory/i));
    await user.click(screen.getByLabelText(/include mock responses/i));
    await user.type(screen.getByLabelText(/tags/i), ' prod , , regression ');

    const submitBtn = screen.getByRole('button', { name: /import 2 selected runs/i });
    expect(submitBtn).toHaveProperty('disabled', false);
    await user.click(submitBtn);

    await waitFor(() => expect(importSpy).toHaveBeenCalledTimes(1));
    const [evalId, body] = importSpy.mock.calls[0];
    expect(evalId).toBe('eval-1');
    expect(body.request_key).toEqual(expect.any(String));
    expect(body.request_key.length).toBeGreaterThan(0);
    expect(body.agent_run_ids).toEqual(['run-1', 'run-2']);
    expect(body.name).toBe('dec-prod-set');
    expect(body.split).toBe('HOLDOUT');
    expect(body.default_arg_match_mode).toBe('EXACT');
    expect(body.include_trajectory).toBe(false);
    expect(body.include_mock_responses).toBe(true);
    expect(body.tags).toEqual(['prod', 'regression']);

    expect(await screen.findByText(/imported 2 runs into dataset v4/i)).toBeTruthy();
    expect(screen.getByText('Tool trace truncated on run-2')).toBeTruthy();
    expect(screen.getByText(/run-dup/)).toBeTruthy();
    expect(screen.getByText(/run-prev/)).toBeTruthy();
    expect(onImported).toHaveBeenCalledTimes(1);
    expect((cb1 as HTMLInputElement).checked).toBe(false);
    expect((cb2 as HTMLInputElement).checked).toBe(false);
  });

  it('displays server error message when import fails', async () => {
    vi.spyOn(api.agents, 'runs').mockResolvedValue({
      runs: [makeRun({ id: 'r1', input: 'Failing run' })],
      total: 1,
    });
    vi.spyOn(evaluationApi, 'importFromRuns').mockRejectedValue(
      new Error('run r1 must be COMPLETED, actual status=RUNNING'),
    );
    const onImported = vi.fn();

    render(<ImportFromRunsPanel evaluationId="eval-1" agentId="agent-1" onImported={onImported} />);

    const user = userEvent.setup();
    await user.click(await screen.findByLabelText('Select run r1'));
    await user.click(screen.getByRole('button', { name: /import 1 selected run/i }));

    expect(await screen.findByText('run r1 must be COMPLETED, actual status=RUNNING')).toBeTruthy();
    expect(onImported).not.toHaveBeenCalled();
  });
});

describe('EvaluationDetail Import from runs permission gating', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  function mockEvaluationDetailApis() {
    vi.spyOn(evaluationApi, 'get').mockResolvedValue(SAMPLE_EVALUATION);
    vi.spyOn(evaluationApi, 'listDatasets').mockResolvedValue({ datasets: [] });
    vi.spyOn(evaluationApi, 'listSuites').mockResolvedValue({ suites: [] });
    vi.spyOn(evaluationApi, 'listSpecs').mockResolvedValue({ specs: [] });
    vi.spyOn(evaluationApi, 'listRuns').mockResolvedValue({ runs: [], total: 0 });
  }

  function renderDetail(user: AuthUser) {
    render(
      <AuthContext.Provider value={{ user, login: vi.fn(), logout: vi.fn() }}>
        <MemoryRouter initialEntries={['/experiments/evaluations/eval-1']}>
          <Routes>
            <Route path="/experiments/evaluations/:id" element={<EvaluationDetail />} />
          </Routes>
        </MemoryRouter>
      </AuthContext.Provider>,
    );
  }

  it('hides Import from runs when user lacks evaluation.manage permission', async () => {
    mockEvaluationDetailApis();
    const runsSpy = vi.spyOn(api.agents, 'runs').mockResolvedValue({ runs: [], total: 0 });

    renderDetail(EVAL_VIEWER);

    expect(await screen.findByText('Import dataset')).toBeTruthy();
    expect(screen.queryByText('Import from runs')).toBeNull();
    expect(runsSpy).not.toHaveBeenCalled();
  });

  it('shows Import from runs when user has evaluation.manage permission', async () => {
    mockEvaluationDetailApis();
    vi.spyOn(api.agents, 'runs').mockResolvedValue({
      runs: [makeRun({ id: 'run-1', input: 'Visible completed run' })],
      total: 1,
    });

    renderDetail(EVAL_MANAGER);

    expect(await screen.findByText('Import from runs')).toBeTruthy();
    expect(await screen.findByText('Visible completed run')).toBeTruthy();
  });

  it('keeps Import from runs result and warnings visible after refreshing datasets', async () => {
    const newRevision = {
      id: 'ds-1',
      evaluation_id: 'eval-1',
      revision: 1,
      status: 'READY',
      case_count: 1,
      content_hash: 'abcdef1234567890',
      manifest_json: '{}',
      created_by: 'user-1',
      created_at: '2026-12-22T07:00:00Z',
    };

    let resolveRefresh!: (value: { datasets: (typeof newRevision)[] }) => void;
    const refreshPromise = new Promise<{ datasets: (typeof newRevision)[] }>(resolve => {
      resolveRefresh = resolve;
    });

    vi.spyOn(evaluationApi, 'get').mockResolvedValue(SAMPLE_EVALUATION);
    const listDatasetsSpy = vi.spyOn(evaluationApi, 'listDatasets')
      .mockResolvedValueOnce({ datasets: [] })
      .mockImplementationOnce(() => refreshPromise);
    vi.spyOn(evaluationApi, 'listSuites').mockResolvedValue({ suites: [] });
    vi.spyOn(evaluationApi, 'listSpecs').mockResolvedValue({ specs: [] });
    vi.spyOn(evaluationApi, 'listRuns').mockResolvedValue({ runs: [], total: 0 });
    const runsSpy = vi.spyOn(api.agents, 'runs').mockResolvedValue({
      runs: [makeRun({ id: 'run-1', input: 'Production checkout query' })],
      total: 1,
    });
    vi.spyOn(evaluationApi, 'importFromRuns').mockResolvedValue({
      dataset: newRevision,
      imported_count: 1,
      skipped_duplicate_run_ids: [],
      already_in_previous_revision_run_ids: [],
      warnings: ['No tool calls recorded in run-1'],
    });

    renderDetail(EVAL_MANAGER);

    const user = userEvent.setup();
    const checkbox = await screen.findByLabelText('Select run run-1');
    await user.click(checkbox);
    await user.click(screen.getByRole('button', { name: /import 1 selected run/i }));

    await waitFor(() => expect(listDatasetsSpy.mock.calls.length).toBeGreaterThanOrEqual(2));
    resolveRefresh({ datasets: [newRevision] });

    expect(await screen.findByText('v1')).toBeTruthy();
    expect(screen.getByText(/imported 1 run into dataset v1/i)).toBeTruthy();
    expect(screen.getByText('No tool calls recorded in run-1')).toBeTruthy();
    expect(screen.getByText('Production checkout query')).toBeTruthy();
    expect((screen.getByLabelText('Select run run-1') as HTMLInputElement).checked).toBe(false);
    expect(runsSpy).toHaveBeenCalledTimes(1);
  });
});
