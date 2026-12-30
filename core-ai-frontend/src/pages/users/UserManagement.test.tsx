import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { adminApi, api, type DimensionItem, type UserStatus } from '../../api/client';
import UserManagement from './UserManagement';

function user(id: string, quota: Partial<UserStatus> = {}): UserStatus {
  return {
    email: id, user_id: id, name: id.split('@')[0], role: 'user', status: 'active',
    created_at: '2026-12-01T00:00:00Z', has_api_key: false, api_key_created_at: '', api_key: '', ...quota,
  };
}

function costs(byUser: Record<string, number>) {
  const items = Object.entries(byUser).map(([key, costUsd]) => ({ key, costUsd }) as DimensionItem);
  return { items } as Awaited<ReturnType<typeof api.adminAnalytics.byUser>>;
}

function row(name: string) {
  return screen.getByText(name).closest('tr')!;
}

function names() {
  return screen.getAllByRole('row').slice(1).map(r => within(r).getAllByRole('cell')[0].textContent);
}

beforeEach(() => {
  vi.restoreAllMocks();
  vi.spyOn(adminApi, 'listUsers').mockResolvedValue({
    users: [
      user('ben@example.com', {
        input_token_quota: 5_000_000, quota_consumed_input_tokens: 2_050_000,
        output_token_quota: 1_000_000, quota_consumed_output_tokens: 100_000,
      }),
      user('priya@example.com', {
        input_token_quota: 5_000_000, quota_consumed_input_tokens: 3_400_000,
        output_token_quota: 1_000_000, quota_consumed_output_tokens: 1_200_000,
      }),
      user('marco@example.com'),
      user('alice@example.com'),
    ],
  });
  vi.spyOn(api.adminAnalytics, 'byUser').mockResolvedValue(
    costs({ 'ben@example.com': 3.12, 'priya@example.com': 12.4, 'alice@example.com': 38.64 }));
});

describe('Today column', () => {
  it('shows the cost of today and the quota closest to its limit', async () => {
    render(<UserManagement />);
    await screen.findByText('$3.12');

    expect(api.adminAnalytics.byUser).toHaveBeenCalledWith({ mode: 'realtime' });
    expect(within(row('ben')).getByText('41% of input quota')).toBeTruthy();
    expect(within(row('ben')).getByRole('progressbar').getAttribute('aria-valuenow')).toBe('41');
    expect(within(row('ben')).getByTitle('Input 2.05M / 5M tokens, Output 100K / 1M tokens')).toBeTruthy();
    expect(within(row('priya')).getByText('Output quota reached')).toBeTruthy();
    expect(within(row('priya')).getByRole('progressbar').getAttribute('aria-valuenow')).toBe('100');
    expect(within(row('alice')).getByText('$38.64')).toBeTruthy();
    expect(within(row('alice')).queryByRole('progressbar')).toBeNull();
    expect(within(row('marco')).getByText('–')).toBeTruthy();
  });

  it('sorts by cost and returns to the original order', async () => {
    render(<UserManagement />);
    await screen.findByText('$3.12');
    const header = screen.getByRole('columnheader', { name: 'Today' });
    const button = within(header).getByRole('button');
    expect(names()).toEqual(['ben', 'priya', 'marco', 'alice']);

    fireEvent.click(button);
    expect(names()).toEqual(['alice', 'priya', 'ben', 'marco']);
    expect(header.getAttribute('aria-sort')).toBe('descending');
    fireEvent.click(button);
    expect(names()).toEqual(['marco', 'ben', 'priya', 'alice']);
    fireEvent.click(button);
    expect(names()).toEqual(['ben', 'priya', 'marco', 'alice']);
    expect(header.getAttribute('aria-sort')).toBe('none');
  });

  it('empties the progress of a user whose daily usage is reset but keeps the cost', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    const reset = vi.spyOn(adminApi, 'resetUserQuota').mockResolvedValue(undefined);
    render(<UserManagement />);
    await screen.findByText('$12.40');
    const { users } = await adminApi.listUsers();
    vi.spyOn(adminApi, 'listUsers').mockResolvedValue({
      users: users.map(u => u.name === 'priya'
        ? { ...u, quota_consumed_input_tokens: 0, quota_consumed_output_tokens: 0 } : u),
    });

    fireEvent.click(row('priya'));
    fireEvent.click(await screen.findByRole('button', { name: 'Reset Daily Usage' }));

    expect(await screen.findByText('0% of input quota')).toBeTruthy();
    expect(reset).toHaveBeenCalledExactlyOnceWith('priya@example.com');
    expect(screen.getByText('$12.40')).toBeTruthy();
    expect(screen.getByText('41% of input quota')).toBeTruthy();
  });

  it('keeps the list and the quotas when the analytics fail', async () => {
    vi.spyOn(api.adminAnalytics, 'byUser').mockRejectedValue(new Error('trace database is down'));
    render(<UserManagement />);

    await waitFor(() => expect(screen.getAllByText('Unavailable')).toHaveLength(4));
    expect(within(row('ben')).getByText('41% of input quota')).toBeTruthy();
    expect(screen.queryByText('trace database is down')).toBeNull();
  });
});
