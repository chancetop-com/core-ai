import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api } from './client';
import {
  evaluationApi,
  newRequestKey,
  type EvalImportFromRunsRequest,
  type EvalImportFromRunsResponse,
} from './evaluation';

describe('evaluationApi.importFromRuns', () => {
  beforeEach(() => {
    vi.stubGlobal('localStorage', { getItem: () => null });
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('posts snake_case payload to from-runs endpoint and parses response', async () => {
    const responsePayload: EvalImportFromRunsResponse = {
      dataset: {
        id: 'ds-2',
        evaluation_id: 'eval-1',
        revision: 3,
        status: 'READY',
        case_count: 2,
        content_hash: 'abc123def456',
        manifest_json: '{}',
        created_by: 'user-1',
        created_at: '2026-12-22T06:00:00Z',
      },
      imported_count: 2,
      skipped_duplicate_run_ids: [],
      already_in_previous_revision_run_ids: ['run-0'],
      warnings: ['run-2 had empty tool output'],
    };

    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify(responsePayload), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    const payload: EvalImportFromRunsRequest = {
      request_key: 'req-key-1',
      agent_run_ids: ['run-1', 'run-2'],
      name: 'prod-batch',
      split: 'VALIDATION',
      default_arg_match_mode: 'EXACT',
      include_trajectory: true,
      include_mock_responses: true,
      tags: ['prod', 'regression'],
    };

    const result = await evaluationApi.importFromRuns('eval-1', payload);

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/evaluations/eval-1/dataset-imports/from-runs');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({
      request_key: 'req-key-1',
      agent_run_ids: ['run-1', 'run-2'],
      name: 'prod-batch',
      split: 'VALIDATION',
      default_arg_match_mode: 'EXACT',
      include_trajectory: true,
      include_mock_responses: true,
      tags: ['prod', 'regression'],
    });

    expect(result.dataset.revision).toBe(3);
    expect(result.imported_count).toBe(2);
    expect(result.warnings).toEqual(['run-2 had empty tool output']);
    expect(result.already_in_previous_revision_run_ids).toEqual(['run-0']);
  });

  it('throws server error message on non-2xx response', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ message: 'run r1 must be COMPLETED, actual status=RUNNING' }), {
        status: 400,
        statusText: 'Bad Request',
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await expect(
      evaluationApi.importFromRuns('eval-1', {
        request_key: 'req-key-2',
        agent_run_ids: ['r1'],
      }),
    ).rejects.toThrow('run r1 must be COMPLETED, actual status=RUNNING');
  });

  it('generates non-empty request keys', () => {
    const k1 = newRequestKey();
    const k2 = newRequestKey();
    expect(k1.length).toBeGreaterThan(0);
    expect(k2.length).toBeGreaterThan(0);
    expect(k1).not.toBe(k2);
  });
});

describe('api.agents.runs', () => {
  beforeEach(() => {
    vi.stubGlobal('localStorage', { getItem: () => null });
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('keeps URL unchanged when called without options', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ runs: [], total: 0 }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await api.agents.runs('agent-1');

    const [url] = fetchMock.mock.calls[0] as [string];
    expect(url).toBe('/api/runs/agent/agent-1/list');
  });

  it('appends status and limit query params when provided', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ runs: [], total: 0 }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await api.agents.runs('agent-1', { status: 'COMPLETED', limit: 50 });

    const [url] = fetchMock.mock.calls[0] as [string];
    expect(url).toBe('/api/runs/agent/agent-1/list?status=COMPLETED&limit=50');
  });
});
