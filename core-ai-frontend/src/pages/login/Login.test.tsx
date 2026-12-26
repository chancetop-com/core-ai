import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthContext } from '../../api/auth';
import { authApi } from '../../api/client';
import Login from './Login';

const login = vi.fn();

function CurrentLocation() {
  const { pathname, search } = useLocation();
  return <div data-testid="location">{`${pathname}${search}`}</div>;
}

function renderLogin(search: string) {
  return render(
    <AuthContext.Provider value={{ user: null, login, logout: vi.fn() }}>
      <MemoryRouter initialEntries={[`/login${search}`]}>
        <Routes>
          <Route path="/login" element={<Login />} />
          <Route path="*" element={<CurrentLocation />} />
        </Routes>
      </MemoryRouter>
    </AuthContext.Provider>,
  );
}

async function signIn() {
  fireEvent.change(screen.getByPlaceholderText('you@example.com'), { target: { value: 'test@example.com' } });
  fireEvent.change(screen.getByPlaceholderText('Enter your password'), { target: { value: 'test-password' } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign In' }));
  return (await screen.findByTestId('location')).textContent;
}

describe('Login', () => {
  beforeEach(() => {
    login.mockReset();
    // A stored theme keeps useTheme away from matchMedia, which jsdom does not provide.
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => (key === 'theme' ? 'light' : null), setItem: vi.fn(), removeItem: vi.fn(),
    });
    vi.spyOn(authApi, 'login').mockResolvedValue({
      api_key: 'coreai_test-key', user_id: 'u1', name: 'Test User', role: 'user', permissions: [],
    });
  });

  it.each([
    'http://127.0.0.1:54321/callback',
    'http://localhost:54321/callback',
    'http://[::1]:54321/callback',
  ])('continues to the authorize page with %s', async callback => {
    renderLogin(`?callback=${encodeURIComponent(callback)}`);

    expect(await signIn()).toBe(`/authorize?callback=${encodeURIComponent(callback)}`);
    expect(login).toHaveBeenCalledOnce();
  });

  it.each([
    'https://evil.example/x',
    'https://127.0.0.1:54321/callback',
    'javascript:alert(1)',
    'http://127.0.0.1.evil.example/callback',
    'http://user@127.0.0.1:54321/callback',
    'http://127.0.0.1\\@evil.example/callback',
    'http://127.0.0.1\t:54321/callback',
  ])('shows an error instead of the form for %j', callback => {
    renderLogin(`?callback=${encodeURIComponent(callback)}`);

    expect(screen.getByRole('alert').textContent).toContain('Invalid callback address');
    expect(screen.queryByRole('button', { name: 'Sign In' })).toBeNull();
    expect(screen.queryByPlaceholderText('Enter your password')).toBeNull();
    expect(screen.getByRole('link').getAttribute('href')).toBe('/');
  });

  it('signs in normally without a callback', async () => {
    renderLogin('?returnTo=%2Fchat');

    expect(screen.queryByRole('alert')).toBeNull();
    expect(await signIn()).toBe('/chat');
  });
});
