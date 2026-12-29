import { Link } from 'react-router-dom';
import { CalendarDays, ChevronRight } from 'lucide-react';
import { REVIEW_PATH, REVIEW_YEAR } from '../../components/new-year/newYearSeason';
import { useNewYearTheme } from '../../components/new-year/useNewYearTheme';

/** The way into the review for everybody who does not see the New Year banner. */
export default function YearReviewEntry() {
  const { offered } = useNewYearTheme();
  if (!offered) return null;
  return (
    <Link to={REVIEW_PATH} className="mb-6 rounded-lg border px-4 py-3 flex items-center gap-3 text-sm hover:bg-[var(--color-bg-tertiary)]"
      style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <CalendarDays size={16} style={{ color: 'var(--color-primary)' }} aria-hidden="true" />
      <span className="font-medium">Your {REVIEW_YEAR} in review</span>
      <span className="hidden sm:inline" style={{ color: 'var(--color-text-secondary)' }}>Every day you were here, and a wish for {REVIEW_YEAR + 1}</span>
      <ChevronRight size={16} className="ml-auto shrink-0" style={{ color: 'var(--color-text-secondary)' }} aria-hidden="true" />
    </Link>
  );
}
