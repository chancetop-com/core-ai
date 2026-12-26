// Pure classification helpers shared by the transcript reducer and its renderer.

export type ToolUseKind = 'scheduler' | 'watch' | 'skill' | 'subagent' | 'mcp' | 'api' | 'agent' | 'web';

export interface TaskNotification {
  taskId: string | null;
  status: string;
  label: string | null;
  detail: string;
}

export interface ScheduledTaskPrompt {
  name: string;
  input: string;
}

export function parseArguments(value: unknown): Record<string, unknown> | null {
  try {
    const parsed = typeof value === 'string' ? JSON.parse(value) : value;
    return parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed)
      ? parsed as Record<string, unknown>
      : null;
  } catch {
    return null;
  }
}

export function skillNameFrom(argumentsText: unknown): string | null {
  const parsed = parseArguments(argumentsText);
  const value = parsed?.name;
  return typeof value === 'string' && value.trim() ? value.trim() : null;
}

export function subagentTypeFrom(argumentsText: unknown): string | null {
  return textField(parseArguments(argumentsText), 'subagent_type');
}

/** The model the call pinned for the subagent; an omitted model means the run inherits the default. */
export function subagentModelFrom(argumentsText: unknown): string {
  return textField(parseArguments(argumentsText), 'model') ?? 'default';
}

export function subagentLabelFrom(argumentsText: unknown): string | null {
  const parsed = parseArguments(argumentsText);
  const type = textField(parsed, 'subagent_type');
  if (!type) return null;
  const label = `${type} · ${textField(parsed, 'model') ?? 'default'}`;
  const description = textField(parsed, 'description');
  return description ? `${label} · ${description}` : label;
}

function textField(parsed: Record<string, unknown> | null, key: string): string | null {
  const value = parsed?.[key];
  return typeof value === 'string' && value.trim() ? value.trim() : null;
}

export function toolUseKind(toolName: string, toolType: unknown): ToolUseKind | null {
  if (toolName === 'use_skill') return 'skill';
  if (toolName === 'web_search' || toolName === 'web_fetch') return 'web';
  if (toolName === 'scheduled_task') return 'scheduler';
  if (toolName === 'watch_session' || toolName === 'list_session_watches' || toolName === 'cancel_session_watch') return 'watch';
  if (toolType === 'subagent' || toolType === 'mcp' || toolType === 'api' || toolType === 'agent') return toolType;
  return toolName === 'task' ? 'subagent' : null;
}

export function toolUseLabel(kind: ToolUseKind, toolName: string, argumentsText: unknown): string {
  if (kind === 'scheduler') return schedulerUseLabel(toolName, argumentsText) ?? toolName;
  if (kind === 'watch') return watchUseLabel(toolName, argumentsText) ?? toolName;
  if (kind === 'skill') return skillNameFrom(argumentsText) ?? toolName;
  if (kind === 'subagent') return subagentLabelFrom(argumentsText) ?? toolName;
  if (kind === 'web') return webUseLabel(toolName, argumentsText) ?? toolName;
  return toolName;
}

/** Scheduler rows read as what the call did: create + name and cron, delete + short id, or list. */
function schedulerUseLabel(toolName: string, argumentsText: unknown): string | null {
  if (toolName !== 'scheduled_task') return null;
  const parsed = parseArguments(argumentsText);
  const action = textField(parsed, 'action');
  if (!action) return null;
  if (action === 'create') {
    const name = textField(parsed, 'name');
    const cron = textField(parsed, 'cron_expression');
    const detail = name && cron ? `${name} · ${cron}` : name ?? cron;
    return detail ? `create · ${detail}` : 'create';
  }
  if (action === 'delete') {
    const id = textField(parsed, 'id');
    return id ? `delete · ${id.slice(0, 8)}` : 'delete';
  }
  return action;
}

/** Watch rows name the watched session and scope, or which watch was listed / cancelled. */
function watchUseLabel(toolName: string, argumentsText: unknown): string | null {
  const parsed = parseArguments(argumentsText);
  if (toolName === 'watch_session') {
    const sessionId = textField(parsed, 'session_id');
    if (!sessionId) return null;
    const scope = textField(parsed, 'scope');
    return scope ? `${sessionId} · ${scope}` : sessionId;
  }
  if (toolName === 'cancel_session_watch') {
    const watchId = textField(parsed, 'watch_id');
    return watchId ? `cancel · ${watchId}` : 'cancel';
  }
  if (toolName === 'list_session_watches') {
    const watchId = textField(parsed, 'watch_id');
    return watchId ? `list · ${watchId}` : 'list';
  }
  return null;
}

/** What a web call touched: the query for a search, the URL for a fetch. */
function webUseLabel(toolName: string, argumentsText: unknown): string | null {
  const parsed = parseArguments(argumentsText);
  const target = parsed?.[toolName === 'web_search' ? 'query' : 'url'];
  if (typeof target !== 'string' || !target.trim()) return null;
  return `${toolName === 'web_search' ? 'search' : 'fetch'} · ${target.trim()}`;
}

export function systemReminderText(text: string | undefined): string | null {
  if (!text) return null;
  const blocks = [...text.matchAll(/<system-reminder>([\s\S]*?)<\/system-reminder>/g)];
  if (!blocks.length) return null;
  if (text.replace(/<system-reminder>[\s\S]*?<\/system-reminder>/g, '').trim()) return null;
  return blocks.map((block) => block[1].trim()).filter(Boolean).join('\n');
}

export function parseTaskNotifications(text: string | undefined): TaskNotification[] | null {
  if (!text) return null;
  const blocks = [...text.matchAll(/<task-notification>([\s\S]*?)<\/task-notification>/g)];
  if (!blocks.length) return null;
  if (text.replace(/<task-notification>[\s\S]*?<\/task-notification>/g, '').trim()) return null;
  return blocks.map((block) => taskNotificationOf(block[1]));
}

function taskNotificationOf(body: string): TaskNotification {
  return {
    taskId: xmlTag(body, 'task-id'),
    status: xmlTag(body, 'status') ?? 'done',
    label: xmlTag(body, 'tool') ?? xmlTag(body, 'task-type'),
    detail: xmlTag(body, 'result') ?? xmlTag(body, 'error') ?? body.trim(),
  };
}

function xmlTag(xml: string, tag: string): string | null {
  const match = new RegExp(`<${tag}>([\\s\\S]*?)</${tag}>`).exec(xml);
  const value = match?.[1].trim();
  return value ? value : null;
}

/** First line of the engine's prompt for a run it carries on after a restart (ContinuationPrompt.MARKER). */
const CONTINUATION_MARKER = '[Continued after restart]';

/** The engine's note to the model when it carries on with a run a restart cut off; null for any other text. */
export function parseContinuationNotice(text: string | undefined): string | null {
  const match = /^\s*<system-reminder>\s*([\s\S]*?)\s*<\/system-reminder>\s*$/.exec(text ?? '');
  if (!match || !match[1].startsWith(CONTINUATION_MARKER)) return null;
  return match[1].slice(CONTINUATION_MARKER.length).trim();
}

/** Engine-injected scheduled trigger: `[Scheduled task: <name>]` followed by the task input, if any. */
export function parseScheduledTaskPrompt(text: string | undefined): ScheduledTaskPrompt | null {
  if (!text) return null;
  const match = /^\s*\[Scheduled task:\s*([^\]\r\n]+)\]\s*([\s\S]*)$/.exec(text);
  if (!match) return null;
  return { name: match[1].trim(), input: match[2].trim() };
}
