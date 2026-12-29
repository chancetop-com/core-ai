import type { YearReview, YearReviewDay } from '../../api/yearReview';

/** The ring is drawn on a square of this size, clockwise from New Year's Day at the top. */
export const RING_SIZE = 800;
export const RING_RADIUS = 250;
const CENTER = RING_SIZE / 2;
const SHORTEST_RAY = 12;
const RAY_REACH = 112;
/** A year whose best day had fewer messages than this keeps short rays, instead of looking like a year at full stretch. */
const FULL_REACH_MESSAGES = 12;
const DAY_MS = 86_400_000;

export interface Ray extends YearReviewDay {
  /** 0 for New Year's Day */
  place: number;
  path: string;
}

export interface Ring {
  rays: Ray[];
  /** Days without messages: one dot each. */
  quietDays: string;
  /** Days nothing can be known about, because they have not come yet or no chats were kept then. */
  unknownDays: string;
  months: { x: number; y: number }[];
}

export function daysIn(year: number): number {
  return (Date.UTC(year + 1, 0, 1) - Date.UTC(year, 0, 1)) / DAY_MS;
}

function dayOfYear(date: string): number {
  return (Date.parse(`${date}T00:00:00Z`) - Date.UTC(Number(date.slice(0, 4)), 0, 1)) / DAY_MS;
}

function pointAt(turn: number, radius: number): [number, number] {
  const angle = turn * 2 * Math.PI - Math.PI / 2;
  return [CENTER + Math.cos(angle) * radius, CENTER + Math.sin(angle) * radius];
}

function format([x, y]: [number, number]): string {
  return `${x.toFixed(1)} ${y.toFixed(1)}`;
}

/** A day with four times the messages is twice as bright, so that one busy day does not dwarf the rest. */
function rayLength(messages: number, most: number): number {
  return SHORTEST_RAY + RAY_REACH * Math.sqrt(messages / most) ** 1.35;
}

export function ringOf({ year, through, days, records_since }: Pick<YearReview, 'year' | 'through' | 'days' | 'records_since'>): Ring {
  const total = daysIn(year);
  const last = dayOfYear(through);
  const first = records_since ? dayOfYear(records_since) : 0;
  const most = Math.max(FULL_REACH_MESSAGES, ...days.map(day => day.messages));
  const rays = days.map(day => {
    const place = dayOfYear(day.date);
    const turn = (place + 0.5) / total;
    const path = `M${format(pointAt(turn, RING_RADIUS))}L${format(pointAt(turn, RING_RADIUS + rayLength(day.messages, most)))}`;
    return { ...day, place, path };
  });
  const taken = new Set(rays.map(ray => ray.place));
  const dots = (from: number, to: number) => {
    let path = '';
    for (let place = from; place < to; place += 1) {
      if (!taken.has(place)) path += `M${format(pointAt((place + 0.5) / total, RING_RADIUS))}h0`;
    }
    return path;
  };
  return {
    rays,
    quietDays: dots(first, last + 1),
    unknownDays: dots(0, first) + dots(last + 1, total),
    months: Array.from({ length: 12 }, (_, month) => {
      const middle = (Date.UTC(year, month, 15) - Date.UTC(year, 0, 1)) / DAY_MS;
      const [x, y] = pointAt((middle + 0.5) / total, RING_RADIUS - 27);
      return { x, y };
    }),
  };
}

/** The place in the year that a point of the drawing belongs to; null in the middle, where there is no telling. */
export function dayAt(year: number, x: number, y: number): number | null {
  const [dx, dy] = [x - CENTER, y - CENTER];
  if (Math.hypot(dx, dy) < RING_RADIUS * 0.55) return null;
  const turn = (Math.atan2(dy, dx) / (2 * Math.PI) + 0.25 + 1) % 1;
  return Math.floor(turn * daysIn(year));
}
