import { useRef } from 'react';
import { Moon, Snowflake, Sparkles, Sun, TreePine, X } from 'lucide-react';
import { triggerChristmasBurst, useChristmasTheme } from '../../hooks/useChristmasTheme';

export function ChristmasLogo({
  dark,
  className = 'h-9',
  enableEasterEgg = false,
}: {
  dark: boolean;
  className?: string;
  enableEasterEgg?: boolean;
}) {
  const { enabled } = useChristmasTheme();
  const clicksRef = useRef<number[]>([]);

  const src = enabled
    ? (dark ? '/logo-lockup-dark-christmas.svg' : '/logo-lockup-christmas.svg')
    : (dark ? '/logo-lockup-dark.svg' : '/logo-lockup.svg');

  const handleClick = () => {
    if (!enabled || !enableEasterEgg) return;
    const now = Date.now();
    const recent = clicksRef.current.filter(t => now - t < 1500);
    recent.push(now);
    clicksRef.current = recent;
    if (recent.length >= 3) {
      clicksRef.current = [];
      triggerChristmasBurst('Ho ho ho! You found the Santa hat easter egg!');
    }
  };

  return (
    <img
      src={src}
      alt="core-ai"
      className={className}
      onClick={handleClick}
    />
  );
}

export function ChristmasSidebarCard({ collapsed }: { collapsed: boolean }) {
  const { enabled, setEnabled } = useChristmasTheme();
  if (!enabled) return null;

  if (collapsed) {
    return (
      <div className="px-2 pb-1 flex flex-col items-center gap-1">
        <button
          type="button"
          onClick={() => triggerChristmasBurst()}
          aria-label="Celebrate Christmas"
          title="Merry Christmas! Click for snow & sparkles"
          className="christmas-ornament-btn w-9 h-9 rounded-lg flex items-center justify-center border cursor-pointer"
          style={{
            background: 'var(--christmas-banner-bg)',
            borderColor: 'color-mix(in srgb, var(--christmas-gold) 45%, var(--color-border))',
            color: 'var(--christmas-red)',
          }}
        >
          <TreePine size={17} aria-hidden="true" />
        </button>
        <button
          type="button"
          onClick={() => setEnabled(false)}
          aria-label="Use normal theme"
          title="Turn off Christmas theme"
          className="w-9 h-6 rounded-md flex items-center justify-center border cursor-pointer transition-colors hover:opacity-90"
          style={{
            background: 'var(--color-bg-tertiary)',
            borderColor: 'var(--color-border)',
            color: 'var(--color-text-secondary)',
          }}
        >
          <X size={12} aria-hidden="true" />
        </button>
      </div>
    );
  }

  return (
    <div className="px-2 pb-1">
      <div className="christmas-banner-card w-full rounded-xl border px-2.5 py-2 flex items-center gap-2">
        <button
          type="button"
          onClick={() => triggerChristmasBurst()}
          aria-label="Celebrate Christmas"
          title="Click for holiday snow"
          className="flex items-center gap-2 min-w-0 flex-1 text-left cursor-pointer"
        >
          <span
            className="w-7 h-7 rounded-lg flex items-center justify-center shrink-0"
            style={{ background: 'var(--color-primary)', color: '#ffffff' }}
            aria-hidden="true"
          >
            <TreePine size={15} />
          </span>
          <span className="min-w-0 flex-1">
            <span className="flex items-center gap-1 text-xs font-semibold truncate" style={{ color: 'var(--color-text)' }}>
              <span className="truncate">Merry Christmas</span>
              <Sparkles size={11} className="shrink-0" style={{ color: 'var(--christmas-gold)' }} aria-hidden="true" />
            </span>
            <span className="block text-[11px] truncate" style={{ color: 'var(--color-text-secondary)' }}>
              Click for snow
            </span>
          </span>
        </button>
        <button
          type="button"
          onClick={() => setEnabled(false)}
          aria-label="Use normal theme"
          title="Turn off Christmas theme and use normal theme"
          className="shrink-0 inline-flex items-center gap-0.5 px-2 py-1 rounded-md border text-[11px] font-medium cursor-pointer transition-colors hover:opacity-90"
          style={{
            background: 'var(--color-bg-secondary)',
            borderColor: 'var(--color-border)',
            color: 'var(--color-text-secondary)',
          }}
        >
          <X size={11} aria-hidden="true" />
          <span>Off</span>
        </button>
      </div>
    </div>
  );
}

export function SantaHatBadge({ size = 'sm' }: { size?: 'sm' | 'lg' }) {
  const { enabled } = useChristmasTheme();
  if (!enabled) return null;

  const isLarge = size === 'lg';
  return (
    <svg
      aria-hidden="true"
      viewBox="0 0 40 32"
      className="pointer-events-none absolute"
      style={
        isLarge
          ? { width: 34, height: 28, top: -15, right: -8, transform: 'rotate(14deg)' }
          : { width: 20, height: 16, top: -8, right: -5, transform: 'rotate(16deg)' }
      }
    >
      <path d="M5 24 C8 8, 20 2, 31 8 C35 10, 37 14, 36 17 C31 15, 28 19, 29 24 Z" fill="#dc2626" />
      <rect x="2" y="21" width="30" height="7" rx="3.5" fill="#ffffff" stroke="#e2d5cf" strokeWidth="1.2" />
      <circle cx="35.5" cy="17.5" r="4" fill="#ffffff" stroke="#e2d5cf" strokeWidth="1.2" />
    </svg>
  );
}

export function ChristmasSnowCap() {
  const { enabled } = useChristmasTheme();
  if (!enabled) return null;

  return (
    <svg
      aria-hidden="true"
      viewBox="0 0 360 22"
      preserveAspectRatio="none"
      className="christmas-snow-cap"
      style={{ filter: 'drop-shadow(0 2px 3px rgba(15, 23, 42, 0.14))' }}
    >
      <path
        d="M8 10 Q40 2 72 9 T144 8 T218 9 T292 7 Q326 2 352 10 L352 13 Q330 19 306 14 T250 15 T192 17 T130 14 T68 17 Q32 14 8 13 Z"
        fill="#ffffff"
        stroke="#dbe6f2"
        strokeWidth="1.5"
        opacity="0.96"
      />
    </svg>
  );
}

export function ChristmasAuthControls({ dark, onToggleDark }: { dark: boolean; onToggleDark: () => void }) {
  const { enabled, toggle } = useChristmasTheme();

  return (
    <div className="fixed top-6 right-5 z-40 flex items-center gap-2">
      <button
        type="button"
        onClick={toggle}
        aria-pressed={enabled}
        className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full border text-xs font-medium cursor-pointer transition-colors"
        style={{
          background: 'var(--color-bg-secondary)',
          borderColor: enabled ? 'var(--christmas-gold)' : 'var(--color-border)',
          color: enabled ? 'var(--color-primary)' : 'var(--color-text-secondary)',
        }}
        title={enabled ? 'Switch off Christmas theme' : 'Turn on Christmas theme'}
      >
        <Snowflake size={14} aria-hidden="true" />
        <span>{enabled ? 'Christmas On' : 'Christmas Off'}</span>
      </button>
      <button
        type="button"
        onClick={onToggleDark}
        aria-label={dark ? 'Switch to light mode' : 'Switch to dark mode'}
        className="w-8 h-8 rounded-full border flex items-center justify-center cursor-pointer transition-colors"
        style={{
          background: 'var(--color-bg-secondary)',
          borderColor: 'var(--color-border)',
          color: 'var(--color-text-secondary)',
        }}
      >
        {dark ? <Sun size={14} aria-hidden="true" /> : <Moon size={14} aria-hidden="true" />}
      </button>
    </div>
  );
}

export function ChristmasLoginBackdrop({ dark }: { dark: boolean }) {
  const { enabled } = useChristmasTheme();
  if (!enabled) return null;

  const backHill = dark ? '#102420' : '#f3e5df';
  const frontHill = dark ? '#16312c' : '#faeae4';
  const treeDark = dark ? '#0f3d2e' : '#166534';
  const treeMid = dark ? '#155e43' : '#15803d';

  return (
    <div aria-hidden="true" className="fixed inset-0 pointer-events-none overflow-hidden z-0">
      <div
        className="absolute inset-x-0 top-0 h-72"
        style={{
          background: dark
            ? 'radial-gradient(ellipse at 50% 0%, rgba(244, 63, 94, 0.2) 0%, rgba(16, 185, 129, 0.14) 45%, transparent 75%)'
            : 'radial-gradient(ellipse at 50% 0%, rgba(200, 30, 58, 0.11) 0%, rgba(217, 119, 6, 0.08) 45%, transparent 75%)',
        }}
      />
      <svg
        viewBox="0 0 1440 240"
        preserveAspectRatio="none"
        className="absolute bottom-0 inset-x-0 w-full h-44 sm:h-52"
      >
        <path d="M0 155 Q240 95 520 145 T1080 130 T1440 150 L1440 240 L0 240 Z" fill={backHill} />
        <path d="M0 185 Q340 132 720 178 T1440 168 L1440 240 L0 240 Z" fill={frontHill} />

        {/* Left pine cluster */}
        <g transform="translate(86 78)">
          <polygon points="34,0 8,54 22,54 2,102 66,102 46,54 60,54" fill={treeDark} />
          <rect x="29" y="102" width="10" height="16" fill="#78350f" />
          <circle cx="34" cy="0" r="4" fill="#fbbf24" />
          <circle cx="24" cy="48" r="3" fill="#ef4444" />
          <circle cx="42" cy="68" r="3" fill="#fbbf24" />
          <circle cx="22" cy="84" r="3" fill="#38bdf8" />
        </g>
        <g transform="translate(166 108) scale(0.76)">
          <polygon points="34,0 8,54 22,54 2,102 66,102 46,54 60,54" fill={treeMid} />
          <circle cx="34" cy="0" r="4" fill="#fde047" />
          <circle cx="44" cy="56" r="3.2" fill="#f43f5e" />
          <circle cx="24" cy="78" r="3.2" fill="#fbbf24" />
        </g>

        {/* Right pine cluster */}
        <g transform="translate(1250 72)">
          <polygon points="38,0 10,58 25,58 3,110 73,110 51,58 66,58" fill={treeDark} />
          <rect x="33" y="110" width="10" height="16" fill="#78350f" />
          <circle cx="38" cy="0" r="4.5" fill="#fbbf24" />
          <circle cx="28" cy="48" r="3.2" fill="#f43f5e" />
          <circle cx="48" cy="74" r="3.2" fill="#38bdf8" />
          <circle cx="24" cy="90" r="3.2" fill="#fde047" />
        </g>
        <g transform="translate(1178 108) scale(0.72)">
          <polygon points="34,0 8,54 22,54 2,102 66,102 46,54 60,54" fill={treeMid} />
          <circle cx="34" cy="0" r="4" fill="#fbbf24" />
          <circle cx="26" cy="58" r="3.2" fill="#ef4444" />
          <circle cx="45" cy="80" r="3.2" fill="#fde047" />
        </g>
      </svg>
    </div>
  );
}
