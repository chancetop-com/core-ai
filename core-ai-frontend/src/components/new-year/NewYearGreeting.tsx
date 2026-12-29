import { useEffect, useRef, useState } from 'react';
import NewYearSeal from './NewYearSeal';
import { NEW_YEAR_GREETING_EVENT, lastMidnight, useNewYearNow, wishHappyNewYear } from './newYearSeason';
import { useNewYearTheme } from './useNewYearTheme';

const SHOWN_MS = 5200;
/** A computer that slept through midnight does not celebrate at nine in the morning. */
const MIDNIGHT_GRACE_MS = 10 * 60_000;

function useMidnight() {
  const midnight = lastMidnight(useNewYearNow());
  const celebrated = useRef(midnight);
  useEffect(() => {
    if (midnight && midnight !== celebrated.current && Date.now() - midnight < MIDNIGHT_GRACE_MS) wishHappyNewYear();
    celebrated.current = midnight;
  }, [midnight]);
}

function Slip() {
  const [shown, setShown] = useState(false);

  useEffect(() => {
    let hide = 0;
    const show = () => {
      setShown(true);
      window.clearTimeout(hide);
      hide = window.setTimeout(() => setShown(false), SHOWN_MS);
    };
    window.addEventListener(NEW_YEAR_GREETING_EVENT, show);
    return () => {
      window.removeEventListener(NEW_YEAR_GREETING_EVENT, show);
      window.clearTimeout(hide);
    };
  }, []);
  useMidnight();

  return (
    <div role="status" className="new-year-greeting" data-shown={shown}>
      {shown && <span className="sr-only">Happy New Year</span>}
      <div aria-hidden="true">
        <span lang="zh-CN">新年快乐</span>
        <NewYearSeal size={22} />
      </div>
    </div>
  );
}

/** A paper slip that comes down from the top of the window at both midnights, and whenever somebody wishes a happy new year. */
export default function NewYearGreeting() {
  const { on } = useNewYearTheme();
  return on ? <Slip /> : null;
}
