import { Link } from 'react-router-dom';
import { REVIEW_PATH, REVIEW_YEAR, greetingName, newYearMoment, useNewYearNow } from './newYearSeason';
import { WALL_PICTURES } from './wall';

export default function NewYearBanner({ name }: { name?: string }) {
  const { headline, greeting } = newYearMoment(useNewYearNow());
  const who = greetingName(name);

  return (
    <section className="new-year-wall new-year-banner" style={WALL_PICTURES}>
      <h1>
        <span lang="zh-CN">{headline}</span>
        <span>{greeting}{who ? `, ${who}` : ''}</span>
      </h1>
      <p>Your {REVIEW_YEAR} is ready: every day you were here, and a wish for {REVIEW_YEAR + 1}.</p>
      <Link to={REVIEW_PATH}>Open my {REVIEW_YEAR}</Link>
    </section>
  );
}
