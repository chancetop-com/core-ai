// Message bubble timestamps and elapsed-time formatting. Kept pure so the rules are testable
// without the DOM.

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

export interface MessageTimeLabel {
  label: string;
  title: string;
}

/**
 * Today reads as "14:32"; older messages carry their date so a session that spans days stays
 * readable, while the tooltip always holds the full local timestamp.
 */
export function messageTimeLabel(ts: number, now: Date = new Date()): MessageTimeLabel | null {
  const date = new Date(ts);
  if (Number.isNaN(date.getTime())) return null;
  const sameDay = (left: Date, right: Date): boolean => left.getFullYear() === right.getFullYear()
    && left.getMonth() === right.getMonth() && left.getDate() === right.getDate();
  const pad = (value: number): string => String(value).padStart(2, '0');
  const clock = `${pad(date.getHours())}:${pad(date.getMinutes())}`;
  let label = clock;
  if (!sameDay(date, now)) {
    const yesterday = new Date(now);
    yesterday.setDate(now.getDate() - 1);
    const day = `${MONTHS[date.getMonth()]} ${date.getDate()}`;
    if (sameDay(date, yesterday)) {
      label = `Yesterday ${clock}`;
    } else if (date.getFullYear() === now.getFullYear()) {
      label = `${day}, ${clock}`;
    } else {
      label = `${day}, ${date.getFullYear()}, ${clock}`;
    }
  }
  return { label, title: date.toLocaleString() };
}

/**
 * Elapsed durations: whole seconds under a minute, then "20m 34s", then "1h 5m" — a long turn
 * must never read as "1234s". Shared by the live turn clock, the turn summary line and reloaded
 * transcripts so all three report the same time the same way.
 */
export function formatElapsed(ms: number): string {
  const seconds = Math.max(0, Math.round(ms / 1000));
  if (seconds < 60) return `${seconds}s`;
  const minutes = Math.floor(seconds / 60);
  if (minutes < 60) return `${minutes}m ${seconds % 60}s`;
  const hours = Math.floor(minutes / 60);
  return `${hours}h ${minutes % 60}m`;
}
