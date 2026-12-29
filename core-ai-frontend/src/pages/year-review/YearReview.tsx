import { useEffect, useState, type CSSProperties } from 'react';
import { Link, Navigate, useParams } from 'react-router-dom';
import { X } from 'lucide-react';
import { useAuth } from '../../api/auth';
import type { YearReviewLanguage } from '../../api/yearReview';
import NewYearGreeting from '../../components/new-year/NewYearGreeting';
import { greetingName, useNewYearNow } from '../../components/new-year/newYearSeason';
import { WALL_PICTURES } from '../../components/new-year/wall';
import Lines from './Lines';
import { clausesOf } from './clauses';
import NewYearSlip from './NewYearSlip';
import YearRing from './YearRing';
import { COPY, browserLanguage, type Copy } from './copy';
import { useYearReview } from './useYearReview';
import './year-review.css';

const LANGUAGES: { id: YearReviewLanguage; label: string }[] = [{ id: 'zh', label: '中文' }, { id: 'en', label: 'English' }];

function Header({ title, language, copy, onLanguage }: {
  title: string;
  language: YearReviewLanguage;
  copy: Copy;
  onLanguage: (language: YearReviewLanguage) => void;
}) {
  return (
    <header>
      <h1>{title}</h1>
      <div>
        {LANGUAGES.map(({ id, label }) => (
          <button key={id} type="button" lang={COPY[id].htmlLang} aria-pressed={language === id} onClick={() => onLanguage(id)}>{label}</button>
        ))}
        <Link to="/for-you" aria-label={copy.close} title={copy.close}><X size={18} aria-hidden="true" /></Link>
      </div>
    </header>
  );
}

function Sentence({ text, language, waiting }: { text: string; language: YearReviewLanguage; waiting: boolean }) {
  const clauses = clausesOf(text);
  const measures = { '--columns': clauses.length, '--longest': Math.max(...clauses.map(clause => clause.length)) };
  return (
    <div className="year-review-sentence" aria-live="polite" data-waiting={waiting} style={measures as CSSProperties}>
      <p key={text}>{language === 'zh' ? <Lines text={text} /> : text}</p>
    </div>
  );
}

/** How long a line gets when it is set in a column: Latin letters lie on their side and take about half the room. */
function columnLength(line: string): number {
  return [...line].reduce((sum, character) => sum + (character.charCodeAt(0) < 0x2000 ? 0.52 : 1), 0);
}

function YearInLines({ lines }: { lines: string[] }) {
  if (lines.length === 0) return null;
  return (
    <ul className="year-review-lines" style={{ '--lines': lines.length, '--longest': Math.max(...lines.map(columnLength)) } as CSSProperties}>
      {lines.map(line => <li key={line}>{line}</li>)}
    </ul>
  );
}

function YearReviewOf({ year }: { year: number }) {
  const { user } = useAuth();
  const { review, waitingForLetter, error, retry } = useYearReview(year);
  const [chosenLanguage, setChosenLanguage] = useState<YearReviewLanguage | null>(null);
  const thisYear = useNewYearNow().getFullYear();
  const language = chosenLanguage ?? review?.letter.language ?? browserLanguage();
  const copy = COPY[language];
  const title = copy.title(greetingName(user?.name || user?.userId), year);

  useEffect(() => {
    document.title = `${title} - core-ai`;
  }, [title]);

  if (error || !review) {
    return (
      <main className="year-review year-review-message" lang={copy.htmlLang}>
        <p role={error ? 'alert' : 'status'}>
          {error === 'not-open' ? copy.notOpen(year) : error ? copy.failed : copy.opening}
        </p>
        {error === 'failed' && <button type="button" className="year-review-link" onClick={retry}>{copy.retry}</button>}
        {error && <Link className="year-review-link" to="/for-you">{copy.close}</Link>}
      </main>
    );
  }

  const letter = review.letter[language];

  return (
    <main className="year-review" lang={copy.htmlLang} data-language={language}>
      <Header title={title} language={language} copy={copy} onLanguage={setChosenLanguage} />
      <section className="year-review-opening">
        <YearRing review={review} copy={copy} />
        <Sentence text={waitingForLetter ? copy.writing : letter.sentence} language={language} waiting={waitingForLetter} />
      </section>
      <YearInLines lines={copy.lines(review)} />
      <section className="year-review-wall" style={WALL_PICTURES}>
        <div>
          <NewYearSlip blessing={review.blessing} wish={waitingForLetter ? '' : letter.wish} language={language} />
          <Link className="year-review-link" to="/chat">{copy.goOn(year, thisYear > year)}</Link>
        </div>
        <footer>{copy.footnote(review)}</footer>
      </section>
      <NewYearGreeting />
    </main>
  );
}

export default function YearReview() {
  const { year = '' } = useParams<{ year: string }>();
  return /^\d{4}$/.test(year) ? <YearReviewOf key={year} year={Number(year)} /> : <Navigate to="/for-you" replace />;
}
