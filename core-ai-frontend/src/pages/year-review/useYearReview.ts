import { useCallback, useEffect, useState } from 'react';
import { ApiRequestError } from '../../api/client';
import { yearReviewApi, type YearReview } from '../../api/yearReview';

const POLL_MS = 2000;
const STOP_POLLING_MS = 60_000;
/** How long the place of the letter stays empty before the ready-made one is shown. */
const PATIENCE_MS = 8000;
const NOT_OPEN = 'YEAR_REVIEW_NOT_OPEN';

interface Loaded {
  key: string;
  review?: YearReview;
  /** The personal letter may still arrive, and nothing is shown in its place yet. */
  waitingForLetter?: boolean;
  error?: 'failed' | 'not-open';
}

/** Loads a review and swaps in the personal letter once it has been written. */
export function useYearReview(year: number) {
  const [attempt, setAttempt] = useState(0);
  const [loaded, setLoaded] = useState<Loaded>({ key: '' });
  const key = `${year}:${attempt}`;

  useEffect(() => {
    let active = true;
    let poll = 0;
    let patience = 0;
    const update = (change: Partial<Loaded>) => {
      if (active) setLoaded(current => ({ ...current, ...change }));
    };
    const askForLetter = (until: number) => {
      poll = window.setTimeout(async () => {
        const progress = await yearReviewApi.letter(year).catch(() => ({ pending: true, letter: null }));
        if (!active) return;
        const { letter } = progress;
        if (letter) {
          setLoaded(current => (current.review ? { ...current, waitingForLetter: false, review: { ...current.review, letter } } : current));
        } else if (progress.pending && Date.now() < until) {
          askForLetter(until);
        } else {
          update({ waitingForLetter: false });
        }
      }, POLL_MS);
    };
    yearReviewApi.get(year, Intl.DateTimeFormat().resolvedOptions().timeZone).then(review => {
      update({ key, review, waitingForLetter: review.letter_pending, error: undefined });
      if (!active || !review.letter_pending) return;
      patience = window.setTimeout(() => update({ waitingForLetter: false }), PATIENCE_MS);
      askForLetter(Date.now() + STOP_POLLING_MS);
    }, error => {
      const notOpen = error instanceof ApiRequestError && error.errorCode === NOT_OPEN;
      update({ key, review: undefined, error: notOpen ? 'not-open' : 'failed' });
    });
    return () => {
      active = false;
      window.clearTimeout(poll);
      window.clearTimeout(patience);
    };
  }, [year, key]);

  const retry = useCallback(() => setAttempt(current => current + 1), []);
  const current = loaded.key === key ? loaded : null;
  return { review: current?.review, waitingForLetter: current?.waitingForLetter ?? false, error: current?.error, retry };
}
