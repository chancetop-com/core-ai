import { useMemo, useState, type KeyboardEvent, type PointerEvent } from 'react';
import type { YearReview } from '../../api/yearReview';
import type { Copy } from './copy';
import { RING_RADIUS, RING_SIZE, dayAt, ringOf } from './ring';

const CENTER = RING_SIZE / 2;
/** A pointer is rarely exactly on a hairline. */
const NEARBY_DAYS = [0, -1, 1];
const STEPS: Record<string, number> = { ArrowRight: 1, ArrowUp: 1, ArrowLeft: -1, ArrowDown: -1 };

/** The year as a ring of its days: a line for each one with messages, longer the more there were. */
export default function YearRing({ review, copy }: { review: YearReview; copy: Copy }) {
  const { year, days } = review;
  const ring = useMemo(() => ringOf(review), [review]);
  const { rays } = ring;
  const [pointed, setPointed] = useState<number | null>(null);
  const ray = pointed === null ? undefined : rays[pointed];

  const point = (event: PointerEvent<SVGSVGElement>) => {
    const box = event.currentTarget.getBoundingClientRect();
    const scale = RING_SIZE / box.width;
    const place = dayAt(year, (event.clientX - box.left) * scale, (event.clientY - box.top) * scale);
    const near = place === null ? undefined : NEARBY_DAYS.map(offset => rays.findIndex(({ place: at }) => at === place + offset)).find(index => index >= 0);
    setPointed(near ?? null);
  };
  // a finger is lifted before anybody can read; one that goes on to scroll the page cancels instead
  const leave = (event: PointerEvent<SVGSVGElement>) => {
    if (event.pointerType !== 'touch') setPointed(null);
  };
  const step = (event: KeyboardEvent<SVGSVGElement>) => {
    const by = STEPS[event.key];
    if (!by) return;
    event.preventDefault();
    setPointed(current => Math.min(rays.length - 1, Math.max(0, current === null ? (by > 0 ? 0 : rays.length - 1) : current + by)));
  };

  const caption = ray ? copy.messagesOn(ray.messages, ray.date) : copy.daysHere(days.length);
  const label = copy.ringLabel(days.length, year);
  const described = [caption.number, caption.unit, caption.text].filter(Boolean).join(' ');
  const semantics = rays.length === 0 ? { role: 'img', 'aria-label': label } : {
    role: 'slider', tabIndex: 0, 'aria-label': label, 'aria-valuemin': 1, 'aria-valuemax': rays.length, 'aria-valuenow': (pointed ?? rays.length - 1) + 1, 'aria-valuetext': described,
  };

  return (
    <figure className="year-ring">
      <svg viewBox={`0 0 ${RING_SIZE} ${RING_SIZE}`} {...semantics}
        onPointerMove={point} onPointerDown={point} onPointerLeave={leave} onPointerCancel={() => setPointed(null)}
        onKeyDown={step} onBlur={() => setPointed(null)}>
        <defs>
          <radialGradient id="year-ring-gold" gradientUnits="userSpaceOnUse" cx={CENTER} cy={CENTER} r={RING_RADIUS + 124}>
            <stop offset="0.668" stopColor="#f7e6bd" />
            <stop offset="0.818" stopColor="#e0b970" />
            <stop offset="1" stopColor="#c8964a" stopOpacity="0.35" />
          </radialGradient>
        </defs>
        <circle className="year-ring-inner" cx={CENTER} cy={CENTER} r={RING_RADIUS - 52} />
        <path className="year-ring-dots" d={ring.quietDays} />
        <path className="year-ring-dots year-ring-dots-unknown" d={ring.unknownDays} />
        <path className="year-ring-rays" data-dimmed={!!ray} stroke="url(#year-ring-gold)" d={rays.map(({ path }) => path).join('')} />
        {ray && <path className="year-ring-pointed" d={ray.path} />}
        {ring.months.map(({ x, y }, month) => <text key={month} x={x} y={y}>{copy.months[month]}</text>)}
      </svg>
      <figcaption aria-hidden={rays.length > 0}>
        {rays.length === 0 ? <strong>{year}</strong> : <>
          <strong>{caption.number.toLocaleString('en-US')}{caption.unit && <small>{caption.unit}</small>}</strong>
          <span>{caption.text}</span>
        </>}
      </figcaption>
    </figure>
  );
}
