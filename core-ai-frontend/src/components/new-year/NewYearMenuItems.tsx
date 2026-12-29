import { Link } from 'react-router-dom';
import { CalendarDays, Flower } from 'lucide-react';
import { REVIEW_PATH, REVIEW_YEAR } from './newYearSeason';
import { useNewYearTheme } from './useNewYearTheme';

/** What the season adds to the account menu: the switch for the theme, and the way to the review of the year. */
export default function NewYearMenuItems({ onChoose }: { onChoose: () => void }) {
  const { on, offered, toggle } = useNewYearTheme();
  if (!offered) return null;
  return (
    <>
      <button type="button" onClick={() => { toggle(); onChoose(); }}>
        <Flower size={16} style={on ? { color: 'var(--color-primary)' } : undefined} />
        New Year Mode: {on ? 'On' : 'Off'}
      </button>
      <Link to={REVIEW_PATH} onClick={onChoose}>
        <CalendarDays size={16} />
        My {REVIEW_YEAR} in Review
      </Link>
    </>
  );
}
