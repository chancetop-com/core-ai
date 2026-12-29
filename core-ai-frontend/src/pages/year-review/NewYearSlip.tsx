import { useEffect, useRef, useState, type CSSProperties } from 'react';
import type { YearReview, YearReviewLanguage } from '../../api/yearReview';
import NewYearSeal from '../../components/new-year/NewYearSeal';
import Lines from './Lines';
import { clausesOf } from './clauses';

/** Characters that fit into one column of the slip. */
const COLUMN_LENGTH = 17;
/** The slip is this many columns wide without need, and never much wider. */
const FEWEST_COLUMNS = 3;
const MOST_COLUMNS = 5;

function columnsOf(text: string): number {
  return Math.ceil(text.length / COLUMN_LENGTH);
}

/** A paper slip on a cord, with four characters and a wish. It swings a little when the reader gets to it. */
export default function NewYearSlip({ blessing, wish, language }: { blessing: YearReview['blessing']; wish: string; language: YearReviewLanguage }) {
  const ref = useRef<HTMLDivElement | null>(null);
  const [reached, setReached] = useState(() => typeof IntersectionObserver === 'undefined');
  const clauses = clausesOf(wish);
  const byClause = clauses.reduce((sum, clause) => sum + columnsOf(clause), 0);
  // many short clauses run on instead of taking a column each
  const runsOn = byClause > MOST_COLUMNS;
  const columns = language === 'en' ? MOST_COLUMNS : Math.max(FEWEST_COLUMNS, runsOn ? columnsOf(wish) : byClause);

  useEffect(() => {
    const slip = ref.current;
    if (!slip || typeof IntersectionObserver === 'undefined') return;
    const observer = new IntersectionObserver(entries => {
      if (!entries.some(entry => entry.isIntersecting)) return;
      setReached(true);
      observer.disconnect();
    }, { threshold: 0.3 });
    observer.observe(slip);
    return () => observer.disconnect();
  }, []);

  return (
    <div ref={ref} className="new-year-slip" data-reached={reached} data-language={language} style={{ '--columns': columns } as CSSProperties}>
      <span className="new-year-slip-cord" aria-hidden="true" />
      <div className="new-year-slip-paper">
        <span className="new-year-slip-hole" aria-hidden="true" />
        <h2 lang="zh-CN">{blessing.characters}</h2>
        <div className="new-year-slip-wish" key={`${language}:${wish}`}>
          {language === 'en' && <p className="new-year-slip-meaning">{blessing.meaning}</p>}
          <p>{language === 'en' ? wish : runsOn ? clauses.join('') : <Lines text={wish} />}</p>
        </div>
        <NewYearSeal size={44} className="new-year-slip-seal" />
      </div>
    </div>
  );
}
