import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { api, type Trace } from '../../api/client';
import { AuthContext, type AuthUser } from '../../api/auth';
import StopRunButton from './StopRunButton';

const ADMIN: AuthUser = { apiKey: 'k', userId: 'admin-1', name: 'Admin', role: 'admin', permissions: ['*'] };
const USER: AuthUser = { apiKey: 'k', userId: 'user-1', name: 'User', role: 'user', permissions: ['trace.view'] };

const RUNNING_TRACE = {
  id: 'trace-row-1',
  traceId: 'trace-1',
  name: 'Issue Solver',
  type: 'agent',
  source: 'api',
  sessionId: 'run:run-1',
  agentRunId: 'run-1',
  agentRunStatus: 'RUNNING',
  userId: 'owner',
  status: 'RUNNING',
  metadata: {},
  inputTokens: 0,
  outputTokens: 0,
  totalTokens: 0,
  durationMs: 0,
  startedAt: '2026-12-21T10:09:33Z',
  completedAt: '',
  createdAt: '2026-12-21T10:09:33Z',
} as Trace;

function renderButton(trace: Trace, user: AuthUser | null, onStopped = vi.fn()) {
  render(
    <AuthContext.Provider value={{ user, login: vi.fn(), logout: vi.fn() }}>
      <StopRunButton trace={trace} onStopped={onStopped} />
    </AuthContext.Provider>,
  );
  return onStopped;
}

describe('StopRunButton', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('stops the agent run behind the trace for an admin after confirmation', async () => {
    const stop = vi.spyOn(api.traces, 'stop').mockResolvedValue(undefined);
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    const onStopped = renderButton(RUNNING_TRACE, ADMIN);

    fireEvent.click(screen.getByRole('button', { name: /stop/i }));

    await waitFor(() => expect(onStopped).toHaveBeenCalled());
    expect(stop).toHaveBeenCalledWith('trace-1');
  });

  it('leaves the run alone when the confirmation is dismissed', () => {
    const stop = vi.spyOn(api.traces, 'stop').mockResolvedValue(undefined);
    vi.spyOn(window, 'confirm').mockReturnValue(false);
    const onStopped = renderButton(RUNNING_TRACE, ADMIN);

    fireEvent.click(screen.getByRole('button', { name: /stop/i }));

    expect(stop).not.toHaveBeenCalled();
    expect(onStopped).not.toHaveBeenCalled();
  });

  it('reports a failed stop without claiming the run stopped', async () => {
    vi.spyOn(api.traces, 'stop').mockRejectedValue(new Error('admin required'));
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    const alert = vi.spyOn(window, 'alert').mockImplementation(() => {});
    const onStopped = renderButton(RUNNING_TRACE, ADMIN);

    fireEvent.click(screen.getByRole('button', { name: /stop/i }));

    await waitFor(() => expect(alert).toHaveBeenCalledWith(expect.stringContaining('admin required')));
    expect(onStopped).not.toHaveBeenCalled();
  });

  it('is hidden from non-admins', () => {
    renderButton(RUNNING_TRACE, USER);
    expect(screen.queryByRole('button', { name: /stop/i })).toBeNull();
  });

  it('is hidden once the agent run is terminal', () => {
    renderButton({ ...RUNNING_TRACE, agentRunStatus: 'CANCELLED' } as Trace, ADMIN);
    expect(screen.queryByRole('button', { name: /stop/i })).toBeNull();
  });
});
