import type { KeyboardEvent, ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';
import './tabbed-page.css';

interface TabbedPageProps<T extends string> {
  id: string;
  title: string;
  tabs: readonly { key: T; label: string; icon: LucideIcon }[];
  value: T;
  onChange: (value: T) => void;
  action?: ReactNode;
  children: ReactNode;
}

export default function TabbedPage<T extends string>({
  id, title, tabs, value, onChange, action, children,
}: TabbedPageProps<T>) {
  function navigate(event: KeyboardEvent<HTMLButtonElement>, index: number) {
    let next: number;
    switch (event.key) {
      case 'ArrowLeft': next = (index + tabs.length - 1) % tabs.length; break;
      case 'ArrowRight': next = (index + 1) % tabs.length; break;
      case 'Home': next = 0; break;
      case 'End': next = tabs.length - 1; break;
      default: return;
    }
    event.preventDefault();
    onChange(tabs[next].key);
    event.currentTarget.parentElement?.querySelectorAll('button')[next].focus();
  }

  return (
    <div className="tabbed-page">
      <header className="tabbed-page-header">
        <h1>{title}</h1>
        <div role="tablist" aria-label={`${title} view`}>
          {tabs.map(({ key, label, icon: Icon }, index) => (
            <button key={key} type="button" role="tab" id={`${id}-${key}`}
              aria-controls={`${id}-panel`} aria-selected={value === key} tabIndex={value === key ? 0 : -1}
              onKeyDown={event => navigate(event, index)} onClick={() => onChange(key)}>
              <Icon size={16} aria-hidden="true" />
              {label}
            </button>
          ))}
        </div>
        {action && <div className="tabbed-page-action">{action}</div>}
      </header>
      <div role="tabpanel" id={`${id}-panel`} aria-labelledby={`${id}-${value}`}>
        {children}
      </div>
    </div>
  );
}
