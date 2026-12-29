import { Flower, Moon, Sun } from 'lucide-react';
import { useNewYearTheme } from './useNewYearTheme';

/** Lets somebody who has not signed in yet turn off the theme, or choose light or dark. */
export default function NewYearAuthControls({ dark, onToggleDark }: { dark: boolean; onToggleDark: () => void }) {
  const { on, offered, toggle } = useNewYearTheme();
  if (!offered) return null;

  return (
    <div className="new-year-auth-controls fixed top-6 right-5 z-40 flex items-center gap-2">
      <button
        type="button"
        onClick={toggle}
        aria-pressed={on}
        className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full border text-xs font-medium cursor-pointer transition-colors"
        style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
        title={on ? 'Switch off New Year theme' : 'Turn on New Year theme'}
      >
        <Flower size={14} aria-hidden="true" />
        <span>New Year {on ? 'On' : 'Off'}</span>
      </button>
      <button
        type="button"
        onClick={onToggleDark}
        aria-label={dark ? 'Switch to light mode' : 'Switch to dark mode'}
        className="w-8 h-8 rounded-full border flex items-center justify-center cursor-pointer transition-colors"
        style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
      >
        {dark ? <Sun size={14} aria-hidden="true" /> : <Moon size={14} aria-hidden="true" />}
      </button>
    </div>
  );
}
