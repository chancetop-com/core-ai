import { useEffect, useRef, useState } from 'react';
import { NavLink } from 'react-router-dom';
import { ArrowUpRight, Bell, ChevronsUpDown, LogOut, MonitorDown, Moon, Settings, ShieldCheck, Snowflake, Sun, User } from 'lucide-react';
import { useAuth } from '../api/auth';
import { hasPermission } from '../api/permissions';
import './sidebar-footer.css';

interface SidebarFooterProps {
  collapsed: boolean;
  canSeeAdmin: boolean;
  dark: boolean;
  onToggleTheme: () => void;
  christmas?: boolean;
  onToggleChristmas?: () => void;
}

export default function SidebarFooter({ collapsed, canSeeAdmin, dark, onToggleTheme, christmas = false, onToggleChristmas }: SidebarFooterProps) {
  const { user, logout } = useAuth();
  const name = user?.name?.trim() || user?.userId;
  const [open, setOpen] = useState(false);
  const account = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);

  function close() {
    setOpen(false);
    trigger.current?.focus();
  }

  useEffect(() => {
    if (!open) return;
    function dismiss(event: Event) {
      if (!account.current?.contains(event.target as Node)) setOpen(false);
    }
    function handleKey(event: KeyboardEvent) {
      if (event.key === 'Escape') close();
    }
    document.addEventListener('pointerdown', dismiss);
    document.addEventListener('focusin', dismiss);
    document.addEventListener('keydown', handleKey);
    return () => {
      document.removeEventListener('pointerdown', dismiss);
      document.removeEventListener('focusin', dismiss);
      document.removeEventListener('keydown', handleKey);
    };
  }, [open]);

  const notifications = hasPermission(user?.permissions, 'notification.view') && (
    <NavLink to="/notifications" title="Notifications" aria-label="Notifications">
      <Bell size={18} aria-hidden="true" />
    </NavLink>
  );

  return (
    <footer className="sidebar-footer" data-collapsed={collapsed}>
      <NavLink to="/settings" aria-label="Settings" title={collapsed ? 'Settings' : undefined}>
        <Settings size={18} aria-hidden="true" />
        {!collapsed && 'Settings'}
      </NavLink>
      {canSeeAdmin && (
        <NavLink to="/admin" aria-label="Admin" title={collapsed ? 'Admin' : undefined}>
          <ShieldCheck size={18} aria-hidden="true" />
          {!collapsed && 'Admin'}
        </NavLink>
      )}
      <a href="/downloads/desktop" target="_blank" rel="noopener noreferrer"
        aria-label="Download core-ai-desktop" title="Download core-ai-desktop (Windows x64 / macOS Apple Silicon)">
        <MonitorDown size={18} aria-hidden="true" />
        {!collapsed && <>Download Desktop<ArrowUpRight size={14} className="ml-auto" aria-hidden="true" /></>}
      </a>
      {collapsed && notifications}
      <div className="sidebar-profile">
        <div ref={account} className="sidebar-account">
          <button type="button" ref={trigger} aria-expanded={open} aria-controls={open ? 'account-actions' : undefined}
            aria-label={name ? `Account: ${name}` : 'Account'} title={name || 'Account'} onClick={() => setOpen(!open)}>
            <span className="sidebar-avatar" aria-hidden="true">
              {name ? Array.from(name)[0].toUpperCase() : <User size={16} />}
            </span>
            {!collapsed && (
              <>
                <span className="truncate">{name || 'Account'}</span>
                <ChevronsUpDown size={15} className="shrink-0 text-(--color-text-secondary)" aria-hidden="true" />
              </>
            )}
          </button>
          {open && (
            <div id="account-actions" role="group" aria-label="Account actions" className="sidebar-account-actions">
              {collapsed && name && <div className="truncate px-3 py-2 text-sm font-medium">{name}</div>}
              <button type="button" onClick={() => { onToggleTheme(); close(); }}>
                {dark ? <Sun size={16} /> : <Moon size={16} />}
                {dark ? 'Light Mode' : 'Dark Mode'}
              </button>
              {onToggleChristmas && (
                <button type="button" onClick={() => { onToggleChristmas(); close(); }}>
                  <Snowflake size={16} style={christmas ? { color: 'var(--christmas-red)' } : undefined} />
                  {christmas ? 'Christmas Mode: On' : 'Christmas Mode: Off'}
                </button>
              )}
              <button type="button" onClick={() => { setOpen(false); logout(); }}>
                <LogOut size={16} />
                Sign Out
              </button>
            </div>
          )}
        </div>
        {!collapsed && notifications}
      </div>
    </footer>
  );
}
