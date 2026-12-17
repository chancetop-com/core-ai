import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { AuthContext } from '../api/auth';
import { useTheme } from '../hooks/useTheme';
import Layout from './Layout';

vi.mock('../hooks/useTheme', () => ({ useTheme: vi.fn() }));
vi.mock('./QuickActionDialog', () => ({ default: () => null }));

function renderLayout({ permissions = ['*'], dark = false } = {}) {
  const user = { apiKey: 'test-key', userId: 'test-user', name: 'Test User', permissions };
  const logout = vi.fn();
  const toggle = vi.fn();
  vi.mocked(useTheme).mockReturnValue({ dark, toggle });
  render(
    <AuthContext.Provider value={{ user, login: vi.fn(), logout }}>
      <MemoryRouter initialEntries={['/for-you']}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="/for-you" element={<div>Personal dashboard</div>} />
          </Route>
        </Routes>
      </MemoryRouter>
    </AuthContext.Provider>,
  );
  return { logout, toggle };
}

describe('Layout desktop download entry', () => {
  it('links to the desktop download route and opens it outside the console', () => {
    renderLayout();

    const link = screen.getByRole('link', { name: 'Download core-ai-desktop' });
    expect(link.getAttribute('href')).toBe('/downloads/desktop');
    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('rel')).toBe('noopener noreferrer');
    expect(screen.getByText('Download Desktop')).toBeTruthy();
  });

  it('keeps the download entry reachable when the sidebar is collapsed', async () => {
    renderLayout();

    await userEvent.click(screen.getByTitle('Collapse'));

    expect(screen.queryByText('Download Desktop')).toBeNull();
    expect(screen.getByRole('link', { name: 'Download core-ai-desktop' })).toBeTruthy();
  });
});

describe('Layout navigation', () => {
  it('keeps the sidebar compact on small screens until expanded and allows dismissal', async () => {
    vi.stubGlobal('matchMedia', () => ({ matches: true, addEventListener: vi.fn(), removeEventListener: vi.fn() }));
    renderLayout();
    expect(screen.queryByText('Download Desktop')).toBeNull();
    await userEvent.click(screen.getByTitle('Expand'));
    expect(screen.getByText('Download Desktop')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: 'Dismiss menu' }));
    expect(screen.getByTitle('Expand')).toBeTruthy();
  });

  it('keeps the top level short and moves registries and admin out of it', () => {
    renderLayout();

    for (const label of ['For You', 'Chat', 'Projects', 'Observation', 'Registry', 'Experiment', 'Gateway']) {
      expect(screen.getByRole('link', { name: label })).toBeTruthy();
    }
    for (const label of ['Agents', 'Workflows', 'System Prompts', 'Triggers', 'Tools', 'Skills', 'Plugins', 'Datasets']) {
      expect(screen.queryByRole('link', { name: label })).toBeNull();
    }
    expect(screen.getByRole('link', { name: 'Registry' }).getAttribute('href')).toBe('/registry');
    expect(screen.getByRole('link', { name: 'Gateway' }).getAttribute('href')).toBe('/gateway');
  });

  it('links directly to Settings, Admin and Notifications', () => {
    renderLayout();

    expect(screen.getByText('Settings')).toBeTruthy();
    expect(screen.getByText('Admin')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Settings' }).getAttribute('href')).toBe('/settings');
    expect(screen.getByRole('link', { name: 'Admin' }).getAttribute('href')).toBe('/admin');
    expect(screen.getByRole('link', { name: 'Notifications' }).getAttribute('href')).toBe('/notifications');
    expect(screen.queryByRole('link', { name: 'Documentation' })).toBeNull();
  });

  it('keeps personal settings available without admin permissions', () => {
    renderLayout({ permissions: ['dashboard.view'] });

    expect(screen.getByRole('link', { name: 'Settings' })).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Admin' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Notifications' })).toBeNull();
  });

  it('uses notification access independently of admin access', async () => {
    renderLayout({ permissions: ['notification.view'] });

    expect(screen.queryByRole('link', { name: 'Admin' })).toBeNull();
    expect(screen.getByRole('link', { name: 'Notifications' })).toBeTruthy();
    await userEvent.click(screen.getByTitle('Collapse'));
    expect(screen.getByRole('link', { name: 'Notifications' })).toBeTruthy();
  });
});

describe('Layout account menu', () => {
  it('hides account actions until opened and restores focus on Escape', async () => {
    const user = userEvent.setup();
    renderLayout();
    const account = screen.getByRole('button', { name: 'Account: Test User' });
    expect(account.getAttribute('aria-expanded')).toBe('false');
    expect(screen.queryByRole('button', { name: 'Sign Out' })).toBeNull();

    await user.click(account);
    expect(account.getAttribute('aria-expanded')).toBe('true');
    expect(screen.getByRole('button', { name: 'Sign Out' })).toBeTruthy();
    screen.getByRole('button', { name: 'Dark Mode' }).focus();
    await user.keyboard('{Escape}');

    expect(account.getAttribute('aria-expanded')).toBe('false');
    expect(screen.queryByRole('button', { name: 'Sign Out' })).toBeNull();
    expect(document.activeElement).toBe(account);
  });

  it('dismisses the menu on an outside click without signing out', async () => {
    const user = userEvent.setup();
    const { logout } = renderLayout();
    await user.click(screen.getByRole('button', { name: 'Account: Test User' }));
    expect(screen.getByRole('button', { name: 'Sign Out' })).toBeTruthy();

    await user.click(screen.getByText('Personal dashboard'));
    expect(screen.queryByRole('button', { name: 'Sign Out' })).toBeNull();
    expect(logout).not.toHaveBeenCalled();
  });

  it.each([
    { dark: false, name: 'Dark Mode' },
    { dark: true, name: 'Light Mode' },
  ])('offers $name from the account menu', async ({ dark, name }) => {
    const user = userEvent.setup();
    const { toggle } = renderLayout({ dark });
    await user.click(screen.getByRole('button', { name: 'Account: Test User' }));
    await user.click(screen.getByRole('button', { name }));
    expect(toggle).toHaveBeenCalledTimes(1);
  });

  it('keeps footer links and sign out accessible when collapsed', async () => {
    const user = userEvent.setup();
    const { logout } = renderLayout();
    await user.click(screen.getByTitle('Collapse'));

    for (const name of ['Settings', 'Admin', 'Notifications']) {
      expect(screen.getByRole('link', { name })).toBeTruthy();
    }
    await user.click(screen.getByRole('button', { name: 'Account: Test User' }));
    await user.click(screen.getByRole('button', { name: 'Sign Out' }));
    expect(logout).toHaveBeenCalledTimes(1);
  });
});
