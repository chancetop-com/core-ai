import { useState } from 'react';
import { Gift, Snowflake, Sparkles, TreePine, X } from 'lucide-react';
import type { ForYouTokenUsage } from '../../api/client';
import { triggerChristmasBurst, useChristmasTheme } from '../../hooks/useChristmasTheme';

export function ChristmasGreetingBanner({ displayName }: { displayName?: string }) {
  const { enabled, setEnabled } = useChristmasTheme();
  if (!enabled) return null;

  return (
    <div className="christmas-banner-card mb-6 rounded-xl border px-5 py-4 flex flex-wrap items-center justify-between gap-4">
      <div className="flex items-center gap-3.5 min-w-0">
        <div
          className="christmas-float w-11 h-11 rounded-xl flex items-center justify-center shrink-0 shadow-sm"
          style={{
            background: 'linear-gradient(135deg, var(--christmas-red) 0%, #991b1b 100%)',
            color: '#ffffff',
          }}
          aria-hidden="true"
        >
          <TreePine size={22} />
        </div>
        <div className="min-w-0">
          <div className="flex items-center gap-2 flex-wrap">
            <h1 className="text-2xl font-semibold">
              Merry Christmas{displayName ? `, ${displayName}` : ''}!
            </h1>
            <span
              className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-medium"
              style={{
                background: 'var(--color-primary-bg)',
                color: 'var(--color-primary)',
              }}
            >
              <Sparkles size={11} aria-hidden="true" />
              Holiday Edition
            </span>
          </div>
          <p className="text-sm mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
            Your work, files, and tasks — warmly wrapped in one place
          </p>
        </div>
      </div>

      <div className="flex items-center gap-2 shrink-0">
        <button
          type="button"
          onClick={() => triggerChristmasBurst(`Merry Christmas${displayName ? `, ${displayName}` : ''}! May all your agents shine bright!`)}
          className="christmas-ornament-btn inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg text-xs font-medium cursor-pointer shrink-0 text-white"
          style={{
            background: 'linear-gradient(135deg, var(--christmas-red) 0%, var(--christmas-gold) 100%)',
          }}
        >
          <Snowflake size={14} aria-hidden="true" />
          Let it Snow
        </button>
        <button
          type="button"
          onClick={() => setEnabled(false)}
          className="inline-flex items-center gap-1 px-3 py-2 rounded-lg border text-xs font-medium cursor-pointer shrink-0 transition-colors hover:opacity-90"
          style={{
            background: 'var(--color-bg-secondary)',
            borderColor: 'var(--color-border)',
            color: 'var(--color-text-secondary)',
          }}
          title="Switch back to the normal theme"
        >
          <X size={13} aria-hidden="true" />
          Use Normal Theme
        </button>
      </div>
    </div>
  );
}

export function ChristmasUsageGift({ tokenUsage }: { tokenUsage: ForYouTokenUsage }) {
  const { enabled } = useChristmasTheme();
  const [unwrapped, setUnwrapped] = useState(false);

  if (!enabled || tokenUsage.total_tokens <= 0) return null;

  const lettersToSanta = Math.max(1, Math.round(tokenUsage.total_tokens / 350));
  const hotCocoas = Math.max(1, Math.round(tokenUsage.total_output_tokens / 1200));
  const sleighMiles = Math.max(1, Math.round(tokenUsage.total_tokens / 800));

  const handleToggle = () => {
    const next = !unwrapped;
    setUnwrapped(next);
    if (next) {
      triggerChristmasBurst('Unwrapped your Holiday AI Digest!');
    }
  };

  return (
    <div className="mb-4">
      {!unwrapped ? (
        <button
          type="button"
          onClick={handleToggle}
          className="christmas-ornament-btn christmas-banner-card w-full rounded-xl border px-4 py-2.5 flex items-center justify-between gap-3 cursor-pointer text-left"
        >
          <span className="flex items-center gap-2.5 text-sm font-medium" style={{ color: 'var(--color-text)' }}>
            <Gift size={16} style={{ color: 'var(--christmas-red)' }} aria-hidden="true" />
            Unwrap your Holiday AI Usage Gift
          </span>
          <span className="inline-flex items-center gap-1 text-xs font-medium" style={{ color: 'var(--christmas-gold)' }}>
            <Sparkles size={13} aria-hidden="true" />
            Open gift
          </span>
        </button>
      ) : (
        <div className="christmas-banner-card rounded-xl border p-4">
          <div className="flex items-center justify-between gap-2 mb-3">
            <div className="flex items-center gap-2 text-sm font-semibold" style={{ color: 'var(--color-text)' }}>
              <Gift size={16} style={{ color: 'var(--christmas-red)' }} aria-hidden="true" />
              Holiday Usage Wrapped
            </div>
            <button
              type="button"
              onClick={handleToggle}
              aria-label="Close holiday wrapped"
              className="p-1 rounded-md cursor-pointer"
              style={{ color: 'var(--color-text-secondary)' }}
            >
              <X size={14} />
            </button>
          </div>
          <div className="grid grid-cols-1 sm:grid-cols-3 gap-2.5">
            <div className="rounded-lg border px-3 py-2.5" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <div className="text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>Letters to Santa</div>
              <div className="text-lg font-bold mt-0.5" style={{ color: 'var(--christmas-red)' }}>
                {lettersToSanta.toLocaleString()}
              </div>
              <div className="text-[11px]" style={{ color: 'var(--color-text-muted)' }}>worth of tokens processed</div>
            </div>
            <div className="rounded-lg border px-3 py-2.5" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <div className="text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>Elves’ Hot Cocoas</div>
              <div className="text-lg font-bold mt-0.5" style={{ color: 'var(--christmas-pine)' }}>
                {hotCocoas.toLocaleString()}
              </div>
              <div className="text-[11px]" style={{ color: 'var(--color-text-muted)' }}>cups fueling your outputs</div>
            </div>
            <div className="rounded-lg border px-3 py-2.5" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <div className="text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>Sleigh Distance</div>
              <div className="text-lg font-bold mt-0.5" style={{ color: 'var(--christmas-gold)' }}>
                {sleighMiles.toLocaleString()} mi
              </div>
              <div className="text-[11px]" style={{ color: 'var(--color-text-muted)' }}>powered by AI magic</div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
