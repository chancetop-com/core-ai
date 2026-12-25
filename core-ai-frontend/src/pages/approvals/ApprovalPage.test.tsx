import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { approvalsApi, type ToolApprovalView } from '../../api/approvals';
import { ApiRequestError } from '../../api/client';
import ApprovalPage from './ApprovalPage';

function makeApproval(overrides: Partial<ToolApprovalView> = {}): ToolApprovalView {
  return {
    approval_id: 'apr_123',
    host_type: 'AGENT_RUN',
    host_id: 'run_99',
    run_id: 'run_99',
    agent_id: 'agent_billing',
    initiator_user_id: 'owner-1',
    expected_approver_id: 'owner-1',
    call_id: 'call_1',
    tool_name: 'billing_RefundService_issueRefund',
    tool_source_type: 'api',
    tool_namespace: 'billing/RefundService',
    canonical_args_json: '{"amount":50,"order_id":"ORD-1"}',
    args_sha256: 'sha256_frozen_digest',
    status: 'PENDING',
    execution_state: 'NOT_STARTED',
    approval_page_url: 'https://app.example.com/approvals/apr_123',
    business_guide_url: 'https://docs.example.com/refund-guide',
    can_decide: true,
    created_at: '2026-12-25T10:00:00Z',
    updated_at: '2026-12-25T10:00:00Z',
    ...overrides,
  };
}

function renderApprovalRoute(initialUrl: string) {
  return render(
    <MemoryRouter initialEntries={[initialUrl]}>
      <Routes>
        <Route path="/approvals/:approvalId" element={<ApprovalPage />} />
        <Route path="/login" element={<div data-testid="login-page">Login Page</div>} />
        <Route path="/runs/:id" element={<div>Run Detail Page</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ApprovalPage', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('extracts #t= token, strips it from browser URL, previews with token, and approves with token', async () => {
    const user = userEvent.setup();
    const replaceSpy = vi.spyOn(window.history, 'replaceState');
    const previewSpy = vi.spyOn(approvalsApi, 'preview').mockResolvedValue(makeApproval());
    const decideSpy = vi.spyOn(approvalsApi, 'decide').mockResolvedValue({
      approval_id: 'apr_123',
      status: 'APPROVED',
      execution_state: 'NOT_STARTED',
      decided_at: '2026-12-25T10:01:00Z',
    });

    renderApprovalRoute('/approvals/apr_123#t=cap_secret_xyz');

    expect(await screen.findByText('billing_RefundService_issueRefund')).toBeTruthy();
    expect(replaceSpy).toHaveBeenCalledWith(null, '', '/approvals/apr_123');
    expect(previewSpy).toHaveBeenCalledWith('apr_123', { token: 'cap_secret_xyz' });
    expect(screen.queryByText(/cap_secret_xyz/)).toBeNull();
    expect(screen.getByText(/sha256_frozen_digest/)).toBeTruthy();

    await user.type(screen.getByLabelText('Decision reason'), 'Verified customer refund');
    await user.click(screen.getByRole('button', { name: /^Approve$/i }));

    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith('apr_123', {
      decision: 'APPROVE',
      reason: 'Verified customer refund',
      token: 'cap_secret_xyz',
      expected_args_sha256: 'sha256_frozen_digest',
    }));
    expect(await screen.findByText(/Approved\. The agent has been triggered/i)).toBeTruthy();
  });

  it('falls back to signed-in session preview without token on 410 TOKEN_EXPIRED and allows approval', async () => {
    const user = userEvent.setup();
    const previewSpy = vi.spyOn(approvalsApi, 'preview')
      .mockRejectedValueOnce(new ApiRequestError('Capability token expired', 410, 'TOKEN_EXPIRED'))
      .mockResolvedValueOnce(makeApproval());
    const decideSpy = vi.spyOn(approvalsApi, 'decide').mockResolvedValue({
      approval_id: 'apr_123',
      status: 'APPROVED',
      execution_state: 'NOT_STARTED',
    });

    renderApprovalRoute('/approvals/apr_123#t=cap_old_expired');

    expect(await screen.findByText(/approval link has expired/i)).toBeTruthy();
    expect(await screen.findByText('billing_RefundService_issueRefund')).toBeTruthy();
    expect(previewSpy).toHaveBeenNthCalledWith(1, 'apr_123', { token: 'cap_old_expired' });
    expect(previewSpy).toHaveBeenNthCalledWith(2, 'apr_123');

    await user.click(screen.getByRole('button', { name: /^Approve$/i }));
    await waitFor(() => expect(decideSpy).toHaveBeenCalledWith('apr_123', {
      decision: 'APPROVE',
      reason: undefined,
      token: undefined,
      expected_args_sha256: 'sha256_frozen_digest',
    }));
  });

  it('shows access denied banner on 403 for non-owner', async () => {
    vi.spyOn(approvalsApi, 'preview').mockRejectedValue(
      new ApiRequestError('Approver mismatch', 403, 'APPROVER_MISMATCH'),
    );

    renderApprovalRoute('/approvals/apr_123');

    expect(await screen.findByText(/Access Denied — Not the Approver/i)).toBeTruthy();
    expect(screen.queryByRole('button', { name: /^Approve$/i })).toBeNull();
  });

  it('renders read-only view when admin has can_decide=false', async () => {
    vi.spyOn(approvalsApi, 'preview').mockResolvedValue(makeApproval({ can_decide: false }));

    renderApprovalRoute('/approvals/apr_123');

    expect(await screen.findByText(/Read-only access/i)).toBeTruthy();
    expect(screen.queryByRole('button', { name: /^Approve$/i })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Reject$/i })).toBeNull();
  });

  it('redirects to login on 401', async () => {
    vi.spyOn(approvalsApi, 'preview').mockRejectedValue(new ApiRequestError('Unauthorized', 401));

    renderApprovalRoute('/approvals/apr_123#t=cap_abc');

    expect(await screen.findByTestId('login-page')).toBeTruthy();
  });
});
