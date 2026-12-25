import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthContext, type AuthUser } from '../../api/auth';
import { api, type AgentDefinition, type AgentRunDetail } from '../../api/client';
import {
  evaluationApi,
  type EvalImportFromRunsResponse,
  type Evaluation,
} from '../../api/evaluation';
import RunDetail from './RunDetail';

const ADMIN_USER: AuthUser = {
  apiKey: 'k',
  userId: 'admin-1',
  name: 'Admin',
  role: 'admin',
  permissions: ['*'],
};

const EVAL_MANAGER_USER: AuthUser = {
  apiKey: 'k',
  userId: 'eval-1',
  name: 'Eval Manager',
  role: 'user',
  permissions: ['agent.view', 'evaluation.manage'],
};

const AGENT_VIEWER_USER: AuthUser = {
  apiKey: 'k',
  userId: 'viewer-1',
  name: 'Viewer',
  role: 'user',
  permissions: ['agent.view'],
};

function makeRunDetail(overrides: Partial<AgentRunDetail> = {}): AgentRunDetail {
  return {
    id: 'run-123',
    agent_id: 'agent-1',
    user_id: 'user-1',
    triggered_by: 'api',
    status: 'COMPLETED',
    input: 'What is the refund policy?',
    output: 'Refunds are available within 30 days.',
    error: '',
    token_usage: { input: 50, output: 20 },
    started_at: '2026-12-22T05:00:00Z',
    completed_at: '2026-12-22T05:00:05Z',
    transcript: [],
    ...overrides,
  };
}

const SAMPLE_AGENT = {
  id: 'agent-1',
  name: 'Refund Assistant',
  type: 'AGENT',
  model: 'gpt-5',
  status: 'PUBLISHED',
} as AgentDefinition;

const SAMPLE_EVALUATIONS: Evaluation[] = [
  {
    id: 'eval-1',
    owner_id: 'admin-1',
    agent_id: 'agent-1',
    name: 'Refund Eval A',
    baseline_generation: 1,
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-21T00:00:00Z',
  },
  {
    id: 'eval-2',
    owner_id: 'admin-1',
    agent_id: 'agent-1',
    name: 'Refund Eval B',
    baseline_generation: 1,
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-22T00:00:00Z',
  },
];

function renderRunDetail(user: AuthUser) {
  render(
    <AuthContext.Provider value={{ user, login: vi.fn(), logout: vi.fn() }}>
      <MemoryRouter initialEntries={['/runs/run-123']}>
        <Routes>
          <Route path="/runs/:id" element={<RunDetail />} />
          <Route path="/experiments/evaluations/:id" element={<div>Evaluation Page</div>} />
          <Route path="/experiments/evaluations" element={<div>Evaluations List</div>} />
        </Routes>
      </MemoryRouter>
    </AuthContext.Provider>,
  );
}

describe('RunDetail import to evaluation quick entry', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('hides the import entry when user lacks evaluation.manage permission', async () => {
    vi.spyOn(api.agents, 'getRun').mockResolvedValue(makeRunDetail());
    vi.spyOn(api.agents, 'get').mockResolvedValue(SAMPLE_AGENT);
    const listSpy = vi.spyOn(evaluationApi, 'list').mockResolvedValue({
      evaluations: SAMPLE_EVALUATIONS,
      total: 2,
    });

    renderRunDetail(AGENT_VIEWER_USER);

    expect(await screen.findByText('Run Detail')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /import this run/i })).toBeNull();
    expect(listSpy).not.toHaveBeenCalled();
  });

  it('hides the import entry when run status is not COMPLETED', async () => {
    vi.spyOn(api.agents, 'getRun').mockResolvedValue(makeRunDetail({ status: 'FAILED' }));
    vi.spyOn(api.agents, 'get').mockResolvedValue(SAMPLE_AGENT);
    const listSpy = vi.spyOn(evaluationApi, 'list').mockResolvedValue({
      evaluations: SAMPLE_EVALUATIONS,
      total: 2,
    });

    renderRunDetail(ADMIN_USER);

    expect(await screen.findByText('Run Detail')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /import this run/i })).toBeNull();
    expect(listSpy).not.toHaveBeenCalled();
  });

  it('imports the completed run into the selected evaluation and links to it', async () => {
    vi.spyOn(api.agents, 'getRun').mockResolvedValue(makeRunDetail());
    vi.spyOn(api.agents, 'get').mockResolvedValue(SAMPLE_AGENT);
    const listSpy = vi.spyOn(evaluationApi, 'list').mockResolvedValue({
      evaluations: SAMPLE_EVALUATIONS,
      total: 2,
    });

    const response: EvalImportFromRunsResponse = {
      dataset: {
        id: 'ds-9',
        evaluation_id: 'eval-2',
        revision: 7,
        status: 'READY',
        case_count: 1,
        content_hash: 'hash9999',
        manifest_json: '{}',
        created_by: 'eval-1',
        created_at: '2026-12-22T06:00:00Z',
      },
      imported_count: 1,
      skipped_duplicate_run_ids: [],
      already_in_previous_revision_run_ids: [],
      warnings: ['No tool calls recorded'],
    };
    const importSpy = vi.spyOn(evaluationApi, 'importFromRuns').mockResolvedValue(response);

    renderRunDetail(EVAL_MANAGER_USER);

    const user = userEvent.setup();
    const select = await screen.findByLabelText(/target evaluation/i);
    expect(listSpy).toHaveBeenCalledWith('agent-1', 0, 100);

    await user.selectOptions(select, 'eval-2');
    await user.click(screen.getByRole('button', { name: /import this run/i }));

    await waitFor(() => expect(importSpy).toHaveBeenCalledTimes(1));
    const [evalId, body] = importSpy.mock.calls[0];
    expect(evalId).toBe('eval-2');
    expect(body.agent_run_ids).toEqual(['run-123']);
    expect(body.request_key).toEqual(expect.any(String));
    expect(body.request_key.length).toBeGreaterThan(0);

    expect(await screen.findByText(/imported into dataset v7/i)).toBeTruthy();
    expect(screen.getByText('No tool calls recorded')).toBeTruthy();
    const link = screen.getByRole('link', { name: /open evaluation/i });
    expect(link.getAttribute('href')).toBe('/experiments/evaluations/eval-2');
  });

  it('shows a link to Evaluations when the agent has no evaluations yet', async () => {
    vi.spyOn(api.agents, 'getRun').mockResolvedValue(makeRunDetail());
    vi.spyOn(api.agents, 'get').mockResolvedValue(SAMPLE_AGENT);
    vi.spyOn(evaluationApi, 'list').mockResolvedValue({ evaluations: [], total: 0 });

    renderRunDetail(ADMIN_USER);

    const link = await screen.findByRole('link', { name: /evaluations/i });
    expect(link.getAttribute('href')).toBe('/experiments/evaluations');
  });

  it('displays error message when import fails', async () => {
    vi.spyOn(api.agents, 'getRun').mockResolvedValue(makeRunDetail());
    vi.spyOn(api.agents, 'get').mockResolvedValue(SAMPLE_AGENT);
    vi.spyOn(evaluationApi, 'list').mockResolvedValue({
      evaluations: SAMPLE_EVALUATIONS,
      total: 2,
    });
    vi.spyOn(evaluationApi, 'importFromRuns').mockRejectedValue(
      new Error('agent run run-123 has blank input'),
    );

    renderRunDetail(ADMIN_USER);

    const user = userEvent.setup();
    await screen.findByLabelText(/target evaluation/i);
    await user.click(screen.getByRole('button', { name: /import this run/i }));

    expect(await screen.findByText('agent run run-123 has blank input')).toBeTruthy();
  });

  it('renders outcome guard evaluation, probe scores, latencies, and grader transcript entry', async () => {
    vi.spyOn(api.agents, 'getRun').mockResolvedValue(
      makeRunDetail({
        outcome_evaluation: {
          status: 'SATISFIED',
          schema_valid: true,
          iterations_used: 2,
          grader_mode: 'DECISION_WITH_LLM_FALLBACK',
          probe_scores: {
            implies_booking_confirmed: 0.04,
            contains_unsupported_fact: 0.31,
          },
          failed_criteria: [],
        },
        stage_latencies_ms: {
          llm_ms: 1850,
          mcp_ms: 210,
          decision_ms: 320,
          outcome_grade_ms: 1450,
          total_ms: 3600,
        },
        cost_usd: 0.0123,
        transcript: [
          {
            ts: '2026-12-22T05:00:04Z',
            role: 'grader',
            name: 'outcome_rubric_guard (iter 1)',
            status: 'NEEDS_REVISION',
            content: 'Remove unverified massage claim.',
            args: '',
            result: '{"status":"NEEDS_REVISION","iteration":1}',
          },
        ],
      }),
    );
    vi.spyOn(api.agents, 'get').mockResolvedValue(SAMPLE_AGENT);
    vi.spyOn(evaluationApi, 'list').mockResolvedValue({ evaluations: [], total: 0 });

    renderRunDetail(AGENT_VIEWER_USER);

    expect(await screen.findByText('Outcome Guard / Grader')).toBeTruthy();
    expect(screen.getByText('DECISION_WITH_LLM_FALLBACK')).toBeTruthy();
    expect(screen.getByText('implies_booking_confirmed')).toBeTruthy();
    expect(screen.getByText('0.040')).toBeTruthy();
    expect(screen.getByText('contains_unsupported_fact')).toBeTruthy();
    expect(screen.getAllByText('1.45s').length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText('outcome_rubric_guard (iter 1)')).toBeTruthy();
    expect(screen.getByText('Remove unverified massage claim.')).toBeTruthy();
  });

  it('renders WAITING_APPROVAL status, pending_approval card without auth_url, and WAIT_USER_APPROVAL transcript entry', async () => {
    vi.spyOn(api.agents, 'getRun').mockResolvedValue(
      makeRunDetail({
        status: 'WAITING_APPROVAL',
        completed_at: '',
        output: '',
        pending_approval: {
          approval_id: 'appr-run-1',
          host_type: 'AGENT_RUN',
          host_id: 'run-123',
          call_id: 'call-refund-1',
          tool_name: 'billing__refund_order',
          tool_source_type: 'API',
          canonical_args_json: '{"order_id":"ord-42","amount":199}',
          args_sha256: 'deadbeef1234',
          approval_page_url: '/approvals/appr-run-1',
          auth_url: 'https://example.com/approvals/appr-run-1#t=cap_should_never_render',
          wait_expires_at: '2026-12-30T12:00:00Z',
          created_at: '2026-12-25T10:00:00Z',
        },
        transcript: [
          {
            ts: '2026-12-25T10:00:00Z',
            role: 'tool',
            name: 'billing__refund_order',
            status: 'WAIT_USER_APPROVAL',
            content: '',
            args: '{"order_id":"ord-42","amount":199}',
            result: '',
          },
        ],
      }),
    );
    vi.spyOn(api.agents, 'get').mockResolvedValue(SAMPLE_AGENT);
    vi.spyOn(evaluationApi, 'list').mockResolvedValue({ evaluations: [], total: 0 });

    renderRunDetail(AGENT_VIEWER_USER);

    expect(await screen.findByText('WAITING_APPROVAL')).toBeTruthy();
    const card = screen.getByTestId('run-pending-approval-card');
    expect(card.textContent).toContain('billing__refund_order');
    expect(card.textContent).toContain('ord-42');
    expect(card.textContent).toContain('deadbeef1234');
    expect(card.textContent).not.toContain('cap_should_never_render');

    const link = screen.getByRole('link', { name: /Open Approval Page/i });
    expect(link.getAttribute('href')).toBe('/approvals/appr-run-1');

    expect(screen.getByText('WAIT_USER_APPROVAL')).toBeTruthy();
  });
});
