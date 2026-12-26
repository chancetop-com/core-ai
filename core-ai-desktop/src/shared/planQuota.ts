// Remaining allowance of the coding subscriptions signed in on this computer, as the Usage page shows
// it. The numbers always come from each vendor's own CLI; see src/main/plans.

export type PlanId = 'claude' | 'codex' | 'antigravity';

export interface PlanInfo {
  id: PlanId;
  name: string;
}

export interface PlanWindow {
  label: string;
  /** Share of the window already used, 0-100. */
  usedPercent: number;
  /** Epoch milliseconds; null while the window has not started. */
  resetsAt: number | null;
}

export interface PlanWindowGroup {
  /** What the windows are for (a model family); null when they cover the whole plan. */
  label: string | null;
  /** Names of the models that share these windows, when the vendor lists them. */
  models: string[];
  windows: PlanWindow[];
}

export type PlanReading =
  | { state: 'ok'; tier: string | null; blocked: boolean; groups: PlanWindowGroup[] }
  | { state: 'signed_out' }
  /** Signed in, but on an account without subscription windows (an API key, some enterprise plans). */
  | { state: 'no_limits' }
  | { state: 'error'; message: string };

export interface PlanQuota {
  id: PlanId;
  reading: PlanReading;
  fetchedAt: number;
  /** Set when a refresh failed and `reading` is the last good one. */
  refreshError: string | null;
}

/**
 * Whether a tool belongs on the page. Having its CLI installed says nothing about having a plan, so it
 * appears once its allowance is known. Until then `known` decides: whether it had one the last time.
 */
export function showsPlan(reading: PlanReading | null, known: boolean): boolean {
  if (!reading) return known;
  return reading.state === 'ok' || reading.state === 'error';
}

const HOUR = 60;
const DAY = 24 * HOUR;

export function windowLabel(minutes: number): string {
  if (minutes === 7 * DAY) return 'Weekly';
  if (minutes % DAY === 0) return minutes === DAY ? 'Daily' : `${minutes / DAY}-day`;
  if (minutes % HOUR === 0) return `${minutes / HOUR}-hour`;
  return `${minutes}-minute`;
}

/** Whole percent, but never "100%" once something is used nor "0%" while something is left. */
export function percentLeft(usedPercent: number): string {
  const left = Math.max(0, Math.min(100, 100 - usedPercent));
  if (left > 0 && left < 1) return '<1%';
  if (left > 99 && left < 100) return '99%';
  return `${Math.round(left)}%`;
}

export function resetText(resetsAt: number | null, now: number): string {
  if (resetsAt === null) return 'Not started';
  const minutes = Math.ceil((resetsAt - now) / 60_000);
  if (minutes <= 0) return 'Reset, refresh to update';
  if (minutes < HOUR) return `Resets in ${minutes}m`;
  if (minutes < DAY) return `Resets in ${joinUnits(Math.floor(minutes / HOUR), 'h', minutes % HOUR, 'm')}`;
  return `Resets in ${joinUnits(Math.floor(minutes / DAY), 'd', Math.floor((minutes % DAY) / HOUR), 'h')}`;
}

function joinUnits(major: number, majorUnit: string, minor: number, minorUnit: string): string {
  return minor > 0 ? `${major}${majorUnit} ${minor}${minorUnit}` : `${major}${majorUnit}`;
}
