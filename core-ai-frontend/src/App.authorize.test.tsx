import { render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import App from './App';
import { storeUser } from './api/auth';
import { authApi } from './api/client';
import * as capabilities from './api/capabilities';

vi.mock('./pages/for-you/ForYou', () => ({ default: () => <div>Personal dashboard</div> }));

const ONE_TIME_CALLBACK = 'http://127.0.0.1:54321/callback/q3Zk-9_xR7bTn0VwYcE1sLfHgJ2uMpA8dKoXiN5rQvU';
const UNSAFE_CALLBACKS = ['https://attacker.example/callback', 'javascript:alert(document.domain)//'];

function open(path: string, callback: string) {
  window.history.replaceState({}, '', `${path}?callback=${encodeURIComponent(callback)}`);
  render(<App />);
}

function signIn() {
  storeUser('test-key', 'test-user', 'Test User', 'user', ['dashboard.view']);
}

describe('Sign-in callback routes', () => {
  beforeEach(() => {
    const storage = new Map<string, string>([['theme', 'light']]);
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => storage.get(key) ?? null,
      setItem: (key: string, value: string) => storage.set(key, value),
      removeItem: (key: string) => storage.delete(key),
    });
    vi.spyOn(capabilities, 'fetchCapabilities').mockResolvedValue({ ...capabilities.defaultCapabilities, authRequired: true });
    vi.spyOn(authApi, 'me').mockResolvedValue({
      user_id: 'test-user', name: 'Test User', role: 'user', permissions: ['dashboard.view'],
    });
  });

  it.each(UNSAFE_CALLBACKS.flatMap(callback => ['/login', '/authorize'].map(path => ({ path, callback }))))(
    'offers a signed-in user no way to send the key to $callback from $path', async ({ path, callback }) => {
      signIn();
      open(path, callback);

      expect((await screen.findByRole('alert')).textContent).toContain('Invalid callback address');
      expect(window.location.pathname).toBe('/authorize');
      expect(screen.queryByRole('button')).toBeNull();
    });

  it.each(UNSAFE_CALLBACKS)('blocks %s before asking a signed-out user for a password', async callback => {
    open('/login', callback);

    expect((await screen.findByRole('alert')).textContent).toContain('Invalid callback address');
    expect(screen.queryByPlaceholderText('Enter your password')).toBeNull();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('takes a signed-in user from the login link to the authorize page of a local callback', async () => {
    signIn();
    open('/login', ONE_TIME_CALLBACK);

    expect(await screen.findByRole('button', { name: 'Authorize' })).toBeTruthy();
    expect(screen.getByText('127.0.0.1:54321')).toBeTruthy();
    expect(new URLSearchParams(window.location.search).get('callback')).toBe(ONE_TIME_CALLBACK);
  });
});
