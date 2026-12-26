import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthContext } from '../../api/auth';
import Authorize from './Authorize';

const user = { apiKey: 'coreai_test-key', userId: 'u1', name: 'Test User' };
const assign = vi.fn();

function renderAuthorize(callback?: string) {
  const search = callback === undefined ? '' : `?callback=${encodeURIComponent(callback)}`;
  return render(
    <AuthContext.Provider value={{ user, login: vi.fn(), logout: vi.fn() }}>
      <MemoryRouter initialEntries={[`/authorize${search}`]}>
        <Authorize />
      </MemoryRouter>
    </AuthContext.Provider>,
  );
}

describe('Authorize', () => {
  beforeEach(() => {
    assign.mockReset();
    vi.stubGlobal('location', { assign });
    vi.stubGlobal('localStorage', { getItem: (key: string) => (key === 'apiKey' ? user.apiKey : null) });
  });

  it.each([
    ['http://127.0.0.1:54321/callback', '127.0.0.1:54321'],
    ['http://127.0.0.1:54321/callback/q3Zk-9_xR7bTn0VwYcE1sLfHgJ2uMpA8dKoXiN5rQvU', '127.0.0.1:54321'],
    ['http://localhost:54321/callback', 'localhost:54321'],
    ['http://[::1]:54321/callback', '[::1]:54321'],
  ])('shows the target host and sends the key to %s', async (callback, host) => {
    renderAuthorize(callback);

    expect(screen.getByText(host)).toBeTruthy();
    expect(assign).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: 'Authorize' }));
    expect(assign.mock.calls).toEqual([[`${callback}?api_key=${user.apiKey}`]]);
  });

  it('reports a denial to a valid callback without the key', async () => {
    renderAuthorize('http://127.0.0.1:54321/callback');

    await userEvent.click(screen.getByRole('button', { name: 'Deny' }));
    expect(assign.mock.calls).toEqual([['http://127.0.0.1:54321/callback?error=denied']]);
  });

  it('keeps the query and fragment of the callback', async () => {
    renderAuthorize('http://127.0.0.1:54321/callback?state=abc#done');

    await userEvent.click(screen.getByRole('button', { name: 'Authorize' }));
    expect(assign.mock.calls).toEqual([[`http://127.0.0.1:54321/callback?state=abc&api_key=${user.apiKey}#done`]]);
  });

  it.each([
    'https://evil.example/x',
    'https://127.0.0.1:54321/callback',
    'javascript:alert(1)',
    'http://127.0.0.1.evil.example/callback',
    'http://user@127.0.0.1:54321/callback',
    'http://127.0.0.1\\@evil.example/callback',
    'http://127.0.0.1\t:54321/callback',
  ])('shows an error and offers no action for %j', callback => {
    renderAuthorize(callback);

    expect(screen.getByRole('alert').textContent).toContain('Invalid callback address');
    expect(screen.queryByRole('button')).toBeNull();
    expect(screen.getByRole('link').getAttribute('href')).toBe('/');
    expect(assign).not.toHaveBeenCalled();
  });

  it('reports a missing callback', () => {
    renderAuthorize();

    expect(screen.getByText('Missing callback parameter.')).toBeTruthy();
    expect(screen.queryByRole('button')).toBeNull();
  });
});
