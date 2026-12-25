import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { approvalsApi, type ToolApprovalView } from '../../api/approvals';
import PendingApprovalsPage from './PendingApprovalsPage';

const SAMPLE_ITEM: ToolApprovalView = {
  approval_id: 'apr_inbox_1',
  host_type: 'SESSION',
  host_id: 'sess_42',
  session_id: 'sess_42',
  agent_id: 'agt_ops',
  initiator_user_id: 'u_1',
  expected_approver_id: 'u_1',
  call_id: 'call_42',
  tool_name: 'mcp_deploy_prod',
  tool_source_type: 'mcp',
  tool_namespace: 'deploy-server',
  canonical_args_json: '{"env":"prod"}',
  args_sha256: 'sha256_42',
  status: 'PENDING',
  execution_state: 'NOT_STARTED',
  approval_page_url: '/approvals/apr_inbox_1',
  can_decide: true,
  created_at: '2026-12-25T10:00:00Z',
  updated_at: '2026-12-25T10:00:00Z',
};

describe('PendingApprovalsPage', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('lists pending approvals and navigates to the detail page on row click', async () => {
    const user = userEvent.setup();
    const listSpy = vi.spyOn(approvalsApi, 'list').mockResolvedValue({ approvals: [SAMPLE_ITEM] });

    render(
      <MemoryRouter initialEntries={['/approvals']}>
        <Routes>
          <Route path="/approvals" element={<PendingApprovalsPage />} />
          <Route path="/approvals/:approvalId" element={<div data-testid="approval-detail">Detail View</div>} />
        </Routes>
      </MemoryRouter>,
    );

    expect(await screen.findByText('mcp_deploy_prod')).toBeTruthy();
    expect(screen.getByText('SESSION')).toBeTruthy();
    expect(screen.getByText('sess_42')).toBeTruthy();
    expect(listSpy).toHaveBeenCalledWith({ status: 'PENDING', limit: 50, offset: 0 });

    await user.click(screen.getByText('mcp_deploy_prod'));
    await waitFor(() => expect(screen.getByTestId('approval-detail')).toBeTruthy());
  });

  it('switches status filter and supports manual refresh', async () => {
    const user = userEvent.setup();
    const listSpy = vi.spyOn(approvalsApi, 'list').mockResolvedValue({ approvals: [] });

    render(
      <MemoryRouter initialEntries={['/approvals']}>
        <Routes>
          <Route path="/approvals" element={<PendingApprovalsPage />} />
        </Routes>
      </MemoryRouter>,
    );

    await screen.findByText(/No pending tool approvals/i);
    await user.click(screen.getByRole('button', { name: 'Approved' }));
    await waitFor(() => expect(listSpy).toHaveBeenCalledWith({ status: 'APPROVED', limit: 50, offset: 0 }));

    await user.click(screen.getByRole('button', { name: /Refresh/i }));
    await waitFor(() => expect(listSpy).toHaveBeenCalledTimes(3));
  });
});
