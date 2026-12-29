import { Link } from 'react-router-dom';
import { X } from 'lucide-react';
import { REVIEW_PATH, REVIEW_YEAR, newYearMoment, useNewYearNow } from './newYearSeason';
import { setNewYearTheme, useNewYearTheme } from './useNewYearTheme';

const RAYS = [2.2, 5.6, 3.4, 7.4, 1.6, 4.6, 6.6, 2.8, 3.9, 7, 5];
const DAYS = 30;
const QUIET_DAYS = 9;

/** The ring of the review in small: lines of many lengths, and dots where the year was quiet. */
function YearRingIcon() {
  return (
    <svg viewBox="-20 -20 40 40" width={34} height={34} fill="none" stroke="var(--ny-gold)" strokeWidth="1.15" strokeLinecap="round" aria-hidden="true">
      {Array.from({ length: DAYS }, (_, day) => (
        <path key={day} d={`M0 -11v${day < QUIET_DAYS ? 0 : -RAYS[(day * 7) % RAYS.length]}`} transform={`rotate(${((day + 0.5) * 360) / DAYS})`} />
      ))}
    </svg>
  );
}

function Card({ collapsed }: { collapsed: boolean }) {
  const { clock, clockInEnglish } = newYearMoment(useNewYearNow());
  const label = `My ${REVIEW_YEAR} in review`;

  return (
    <div className="px-2 pb-1">
      <div className={`new-year-card flex items-center ${collapsed ? 'justify-center' : ''}`}>
        <Link to={REVIEW_PATH} aria-label={label} title={label}
          className={`flex items-center gap-3 min-w-0 rounded-lg p-1.5 ${collapsed ? '' : 'flex-1'}`}>
          <YearRingIcon />
          {!collapsed && (
            <span className="min-w-0">
              <span className="block text-[13px] font-medium leading-snug">My {REVIEW_YEAR}</span>
              <span className="block text-xs leading-snug" title={clockInEnglish} style={{ color: 'var(--color-text-secondary)' }}>{clock}</span>
            </span>
          )}
        </Link>
        {!collapsed && (
          <button type="button" onClick={() => setNewYearTheme(false)} aria-label="Use normal theme" title="Turn off the New Year theme"
            className="w-7 h-7 rounded-md flex items-center justify-center shrink-0 cursor-pointer" style={{ color: 'var(--color-text-muted)' }}>
            <X size={13} aria-hidden="true" />
          </button>
        )}
      </div>
    </div>
  );
}

export default function NewYearSidebarCard({ collapsed }: { collapsed: boolean }) {
  const { on } = useNewYearTheme();
  return on ? <Card collapsed={collapsed} /> : null;
}
