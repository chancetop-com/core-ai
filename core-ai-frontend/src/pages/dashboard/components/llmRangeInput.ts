export const MAX_CUSTOM_MINUTES = 7 * 24 * 60;

export interface CustomDraft {
  from: string;
  to: string;
}

export function toLocalInputValue(date: Date) {
  const pad = (value: number) => String(value).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

// day-level by default: today from local midnight up to now; the time part also accepts hours and minutes
export function defaultCustomDraft(): CustomDraft {
  const now = new Date();
  const startOfDay = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const endOfCurrentMinute = new Date(Math.ceil(now.getTime() / 60_000) * 60_000);
  return { from: toLocalInputValue(startOfDay), to: toLocalInputValue(endOfCurrentMinute) };
}

export function customWindowError(from: string, to: string) {
  if (!from || !to) return 'Select both a start and an end.';
  const fromMs = new Date(from).getTime();
  const toMs = new Date(to).getTime();
  if (!Number.isFinite(fromMs) || !Number.isFinite(toMs)) return 'Enter valid start and end times.';
  if (toMs <= fromMs) return 'End must be after start.';
  if (toMs - fromMs > MAX_CUSTOM_MINUTES * 60_000) return 'Range cannot exceed 7 days.';
  return '';
}

export function customBucketFor(minutes: number) {
  if (minutes <= 60) return 1;
  if (minutes <= 360) return 5;
  if (minutes <= 1440) return 15;
  return 60;
}
