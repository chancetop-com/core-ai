// The thinking level below the message box. It belongs to a model: every model lists the levels it takes
// and keeps the one that was picked for it.

/** Understood by every model whose levels are not known. */
const STANDARD_LEVELS = ['none', 'low', 'high', 'max'];

/** The engine's `off` sends no level at all, so the model thinks as much as it does by default. */
const LABELS: Record<string, string> = {
  off: 'Default', none: 'None', minimal: 'Minimal', low: 'Low', medium: 'Medium', high: 'High', xhigh: 'Extra high', max: 'Max',
};

export function thinkingLabel(level: string): string {
  return LABELS[level] ?? level;
}

/** Null when the model leaves no choice. `offered` is undefined when nothing is known about it. */
export function thinkingLevels(offered: string[] | undefined, current: string): string[] | null {
  if (offered && offered.length === 0) return null;
  const levels = offered ?? STANDARD_LEVELS;
  return [...(current === 'off' || levels.includes(current) ? [] : [current]), ...levels, 'off'];
}

export interface SavedThinking {
  thinkingLevels?: Record<string, Record<string, string>>;
  profiles: Array<{ id: string; reasoningLevels?: string[]; modelReasoningLevels?: Record<string, string[]>; reasoningEffort?: string | null }>;
}

/** What the engine would answer, for a window that has none running yet. */
export function savedThinkingLevel(saved: SavedThinking | null, connectionId: string | null, model: string | null): string {
  if (!saved || !connectionId || !model) return 'off';
  const id = connectionId.toLowerCase();
  const profile = saved.profiles.find((item) => item.id.toLowerCase() === id);
  const level = saved.thinkingLevels?.[id]?.[model] ?? profile?.reasoningEffort ?? 'off';
  const known = profile?.modelReasoningLevels?.[model] ?? profile?.reasoningLevels ?? [];
  return known.length === 0 || known.includes(level) ? level : 'off';
}
