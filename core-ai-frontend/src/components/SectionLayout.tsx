import type { ComponentType } from 'react';
import { NavLink, Outlet } from 'react-router-dom';
import { PanelLeftClose, PanelLeftOpen } from 'lucide-react';

export interface SectionNavItem {
  label: string;
  to?: string;
  icon?: ComponentType<{ size: number; className?: string }>;
  show: boolean;
  end?: boolean;
  children?: SectionNavItem[];
}

interface SectionLayoutProps {
  title: string;
  subtitle?: string;
  items: SectionNavItem[];
  collapsed?: boolean;
  onToggleCollapse?: () => void;
}

function visibleItems(items: SectionNavItem[]): SectionNavItem[] {
  return items
    .filter(item => item.show)
    .map(item => ({ ...item, children: item.children ? visibleItems(item.children) : undefined }))
    .filter(item => item.to || (item.children && item.children.length > 0));
}

export default function SectionLayout({ title, subtitle, items, collapsed = false, onToggleCollapse }: SectionLayoutProps) {
  const navItems = visibleItems(items);

  return (
    <div className="flex h-full">
      <div
        data-testid="section-sidebar"
        data-collapsed={collapsed ? 'true' : 'false'}
        className={`${collapsed ? 'w-[52px]' : 'w-56'} shrink-0 border-r flex flex-col transition-all duration-200`}
        style={{ borderColor: 'var(--color-border)' }}>
        <div className={`${collapsed ? 'px-2 py-3 justify-center' : 'p-4 justify-between'} border-b flex items-center gap-2`} style={{ borderColor: 'var(--color-border)' }}>
          {!collapsed && (
            <div className="min-w-0">
              <h2 className="font-semibold text-lg truncate">{title}</h2>
              {subtitle && <div className="text-xs mt-0.5 truncate" style={{ color: 'var(--color-text-secondary)' }}>{subtitle}</div>}
            </div>
          )}
          {onToggleCollapse && (
            <button
              type="button"
              onClick={onToggleCollapse}
              title={collapsed ? `Expand ${title}` : `Collapse ${title}`}
              aria-label={collapsed ? `Expand ${title}` : `Collapse ${title}`}
              className="w-7 h-7 rounded-md flex items-center justify-center shrink-0 cursor-pointer transition-colors hover:opacity-80"
              style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
              {collapsed ? <PanelLeftOpen size={15} /> : <PanelLeftClose size={15} />}
            </button>
          )}
        </div>
        <nav className="flex-1 p-2 flex flex-col gap-1 overflow-y-auto">
          {navItems.map(item => {
            const Icon = item.icon;
            const children = (item.children ?? []).filter((child): child is SectionNavItem & { to: string } => Boolean(child.to));

            if (collapsed) {
              const target = item.to ?? children[0]?.to;
              if (!target) return null;
              return (
                <NavLink key={target} to={target} end={item.end} title={item.label} aria-label={item.label}
                  className="flex items-center justify-center py-2 rounded-lg text-sm transition-colors"
                  style={({ isActive }) => ({
                    background: isActive ? 'var(--color-primary-bg)' : 'transparent',
                    color: isActive ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                  })}>
                  {Icon ? <Icon size={17} /> : <span className="text-xs font-medium">{item.label.slice(0, 1)}</span>}
                </NavLink>
              );
            }

            return (
              <div key={item.to ?? item.label}>
                {item.to ? (
                  <NavLink to={item.to} end={item.end}
                    className="flex items-center gap-3 px-3 py-2 rounded-lg text-sm transition-colors"
                    style={({ isActive }) => ({
                      background: isActive ? 'var(--color-primary-bg)' : 'transparent',
                      color: isActive ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                      fontWeight: isActive ? 500 : 400,
                    })}>
                    {Icon && <Icon size={16} />}
                    {item.label}
                  </NavLink>
                ) : (
                  <div className="flex items-center gap-3 px-3 pt-3 pb-1 text-xs font-medium"
                    style={{ color: 'var(--color-text-secondary)' }}>
                    {Icon && <Icon size={14} className="opacity-70" />}
                    {item.label}
                  </div>
                )}
                {children.length > 0 && (
                  <div className="ml-4 flex flex-col gap-0.5">
                    {children.map(child => {
                      const ChildIcon = child.icon;
                      return (
                        <NavLink key={child.to} to={child.to} end={child.end}
                          className="flex items-center gap-2 px-3 py-1.5 rounded-lg text-sm transition-colors"
                          style={({ isActive }) => ({
                            background: isActive ? 'var(--color-primary-bg)' : 'transparent',
                            color: isActive ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                            fontWeight: isActive ? 500 : 400,
                          })}>
                          {ChildIcon && <ChildIcon size={14} className="opacity-70" />}
                          {child.label}
                        </NavLink>
                      );
                    })}
                  </div>
                )}
              </div>
            );
          })}
        </nav>
      </div>
      <div className="flex-1 min-w-0 overflow-auto">
        <Outlet />
      </div>
    </div>
  );
}
