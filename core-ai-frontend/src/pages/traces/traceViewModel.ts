import type { Span, Trace } from '../../api/client';

export interface SpanNode extends Span {
  children: SpanNode[];
  depth: number;
  ownerAgentId?: string;
  ownerAgentName?: string;
  workflowRunId?: string;
  workflowNodeId?: string;
  workflowNodeType?: string;
  // Index of the agent turn this span belongs to. A new turn starts each time an LLM span
  // appears outside any other LLM ancestor; descendants (tools, sub-agents) inherit the index.
  // undefined for spans above the first LLM call (e.g. the wrapping agent.turn root).
  turnIndex?: number;
}

export interface ExtractedToolCall {
  id: string;
  function: { name: string; arguments: string };
}

export interface ExtractedMessage {
  role: string;
  content: string;
  tool_calls?: ExtractedToolCall[];
  tool_call_id?: string;
  name?: string;
}

export interface ExtractedAssistantOutput {
  content: string;
  reasoning?: string;
  tool_calls?: ExtractedToolCall[];
}

export interface TimelineBounds {
  startMs: number;
  endMs: number;
  totalMs: number;
}

const WRAPPER_TRACE_NAMES = new Set(['agent.run', 'agent.turn', 'llm_call.run', 'llm_call.call']);

export function traceDisplayName(trace: Trace): string {
  const name = trace.name?.trim();
  if (name && !WRAPPER_TRACE_NAMES.has(name)) return name;
  return trace.agentName || name || trace.traceId || trace.id;
}

export function spanOperationLabel(span: SpanNode | Span): string {
  if (span.type === 'TOOL') {
    const name = spanAttr(span, 'tool.name') || span.name || 'tool';
    // A sub-agent-as-tool call otherwise repeats the delegate agent's own name/title,
    // making the TOOL row look like a duplicate of the AGENT row nested right under it.
    return isSubAgentToolSpan(span) ? `Sub-agent call: ${name}` : name;
  }
  if (span.type === 'LLM') return 'LLM call';
  if (span.type === 'AGENT') {
    if (span.name === 'agent.run') return 'Agent run';
    if (span.name === 'agent.turn') return 'Agent turn';
    return span.name || 'Agent';
  }
  if (span.type === 'FLOW') return span.name || 'Flow';
  if (span.type === 'GROUP') return span.name || 'Group';
  return span.name || span.type;
}

export function spanOwnerLabel(span: SpanNode | Span): string {
  const node = span as SpanNode;
  return node.ownerAgentName
    || node.ownerAgentId
    || spanAttr(span, 'gen_ai.agent.name')
    || spanAttr(span, 'gen_ai.agent.id')
    || '';
}

export function buildSpanTree(spans: Span[]): SpanNode[] {
  const nodes = new Map<string, SpanNode>();
  const roots: SpanNode[] = [];

  spans.forEach(span => nodes.set(span.spanId, { ...span, children: [], depth: 0 }));

  nodes.forEach(node => {
    if (node.parentSpanId && nodes.has(node.parentSpanId)) {
      nodes.get(node.parentSpanId)!.children.push(node);
    } else {
      roots.push(node);
    }
  });

  const sortByStart = (items: SpanNode[]) => {
    items.sort((a, b) => toMs(a.startedAt) - toMs(b.startedAt));
    items.forEach(child => sortByStart(child.children));
  };

  const assignDepth = (items: SpanNode[], depth: number) => {
    items.forEach(item => {
      item.depth = depth;
      assignDepth(item.children, depth + 1);
    });
  };

  sortByStart(roots);
  assignDepth(roots, 0);
  assignSpanContext(roots);
  assignTurnIndex(roots);
  return roots;
}

interface SpanContext {
  agentId?: string;
  agentName?: string;
  workflowRunId?: string;
  workflowNodeId?: string;
  workflowNodeType?: string;
}

function assignSpanContext(roots: SpanNode[]) {
  const walk = (items: SpanNode[], context: SpanContext) => {
    items.forEach(item => {
      const directAgentId = spanAttr(item, 'gen_ai.agent.id');
      const directAgentName = spanAttr(item, 'gen_ai.agent.name');
      const directWorkflowRunId = spanAttr(item, 'core_ai.workflow_run_id', 'core_ai.workflow.run_id');
      const directWorkflowNodeId = spanAttr(item, 'core_ai.workflow_node_id', 'core_ai.workflow.node_id');
      const directWorkflowNodeType = spanAttr(item, 'core_ai.workflow_node_type', 'core_ai.workflow.node_type');
      const next: SpanContext = {
        agentId: directAgentId || context.agentId,
        agentName: context.agentName,
        workflowRunId: directWorkflowRunId || context.workflowRunId,
        workflowNodeId: directWorkflowNodeId || context.workflowNodeId,
        workflowNodeType: directWorkflowNodeType || context.workflowNodeType,
      };

      // Preserve a friendly root agent name when child framework spans repeat the same id with a sanitized name.
      if (!next.agentName || directAgentId && directAgentId !== context.agentId) {
        next.agentName = directAgentName || directAgentId || context.agentName;
      }

      item.ownerAgentId = next.agentId;
      item.ownerAgentName = next.agentName;
      item.workflowRunId = next.workflowRunId;
      item.workflowNodeId = next.workflowNodeId;
      item.workflowNodeType = next.workflowNodeType;

      walk(item.children, next);
    });
  };

  walk(roots, {});
}

function assignTurnIndex(roots: SpanNode[]) {
  let counter = -1;

  const walk = (items: SpanNode[], inherited: number | undefined) => {
    items.forEach(item => {
      let turn = inherited;
      let childInherit = inherited;
      // Crossing an agent boundary resets the turn scope so a sub-agent's iterations
      // get their own turn numbering instead of being absorbed into the parent's turn.
      if (item.type === 'AGENT' || item.type === 'FLOW') {
        childInherit = undefined;
      }
      // A top-level LLM (no LLM ancestor within the current agent scope) opens a new turn.
      if (item.type === 'LLM' && childInherit === undefined) {
        counter += 1;
        turn = counter;
        childInherit = counter;
      }
      item.turnIndex = turn;
      walk(item.children, childInherit);
    });
  };

  walk(roots, undefined);
}

export function flattenSpanTree(nodes: SpanNode[], collapsed: Set<string>): SpanNode[] {
  const result: SpanNode[] = [];

  const walk = (items: SpanNode[]) => {
    items.forEach(node => {
      result.push(node);
      if (!collapsed.has(node.spanId)) walk(node.children);
    });
  };

  walk(nodes);
  return result;
}

export function collectExpandableSpanIds(nodes: SpanNode[]): string[] {
  const ids: string[] = [];

  const walk = (items: SpanNode[]) => {
    items.forEach(node => {
      if (node.children.length > 0) ids.push(node.spanId);
      walk(node.children);
    });
  };

  walk(nodes);
  return ids;
}

export function findDefaultSpan(spans: Span[]): Span | null {
  return spans.find(span => span.status === 'ERROR')
    || spans.find(span => !span.parentSpanId)
    || spans[0]
    || null;
}

export function resolveTraceType(trace: Trace): string {
  if (trace.type) return trace.type;
  if (trace.agentName || trace.sessionId) return 'agent';
  if (trace.model) return 'llm_call';
  return 'unknown';
}

const UNFINISHED_AGENT_RUN_STATUSES = new Set(['PENDING', 'RUNNING', 'PAUSED']);

// A trace produced by a server-side agent run can be stopped while the run is still running; the caller
// still has to be an admin. Chat / CLI / desktop traces have no AgentRun record behind them.
export function isTraceStoppable(trace: Trace): boolean {
  return trace.status === 'RUNNING'
    && Boolean(trace.agentRunId)
    && Boolean(trace.agentRunStatus && UNFINISHED_AGENT_RUN_STATUSES.has(trace.agentRunStatus));
}

export function resolveTraceSource(trace: Trace): string {
  if (trace.source) return trace.source;
  if (trace.metadata?.source) return trace.metadata.source;
  if (trace.sessionId) return 'chat';
  return 'unknown';
}

export function getTimelineBounds(trace: Trace, spans: Span[]): TimelineBounds {
  const starts = spans.map(span => toMs(span.startedAt)).filter(Boolean);
  const ends = spans
    .map(span => toMs(span.completedAt) || toMs(span.startedAt))
    .filter(Boolean);

  const traceStart = toMs(trace.startedAt) || Math.min(...starts);
  const traceEnd = toMs(trace.completedAt) || Math.max(...ends);
  const startMs = Number.isFinite(traceStart) ? traceStart : Date.now();
  const endMs = Number.isFinite(traceEnd) && traceEnd > startMs
    ? traceEnd
    : startMs + Math.max(trace.durationMs || 0, 1);

  return { startMs, endMs, totalMs: Math.max(endMs - startMs, 1) };
}

export function getSpanTiming(span: Span, bounds: TimelineBounds) {
  const start = toMs(span.startedAt) || bounds.startMs;
  const end = toMs(span.completedAt) || start + (span.durationMs || 0);
  const left = clamp(((start - bounds.startMs) / bounds.totalMs) * 100, 0, 100);
  const width = clamp(((Math.max(end, start) - start) / bounds.totalMs) * 100, 0.6, 100 - left);
  return { left, width };
}

export function extractTracePreview(trace: Trace): string {
  const fromInput = extractMessages(trace.input)
    .findLast(message => message.role === 'user' && message.content.trim());
  if (fromInput) return compactText(fromInput.content, 120);

  if (trace.input) {
    const parsed = tryParseJson(trace.input);
    if (typeof parsed === 'string') return compactText(parsed, 120);
    if (parsed && typeof parsed === 'object') {
      const value = extractFirstString(parsed);
      if (value) return compactText(value, 120);
    }
    return compactText(trace.input, 120);
  }

  return '';
}

export function extractMessages(input?: string | null): ExtractedMessage[] {
  if (!input) return [];
  const parsed = tryParseJson(input);
  if (!parsed || typeof parsed !== 'object') return [];

  const body = parsed as { messages?: unknown; instructions?: unknown; input?: unknown; system?: unknown };
  if (Array.isArray(body.messages)) {
    // The anthropic messages protocol keeps the system prompt outside messages and describes
    // tool traffic as typed content blocks (tool_use / tool_result).
    if (isAnthropicRequest(body)) return anthropicMessages({ system: body.system, messages: body.messages });
    return chatMessages(body.messages);
  }
  // The responses endpoint describes the conversation as instructions plus typed input items
  // (message / function_call / function_call_output) instead of chat-style messages.
  if ('input' in body || 'instructions' in body) return responsesMessages(body);
  return [];
}

type AnthropicRequestBody = { system?: unknown; messages: unknown[] };

function isAnthropicRequest(body: { system?: unknown; messages?: unknown }): boolean {
  if ('system' in body) return true;
  if (!Array.isArray(body.messages)) return false;
  return body.messages.some(message => {
    if (!message || typeof message !== 'object') return false;
    const content = (message as Record<string, unknown>).content;
    if (!Array.isArray(content)) return false;
    return content.some(part => {
      if (!part || typeof part !== 'object') return false;
      const type = String((part as Record<string, unknown>).type || '');
      return type === 'tool_use' || type === 'tool_result' || type === 'thinking';
    });
  });
}

function anthropicMessages(body: AnthropicRequestBody): ExtractedMessage[] {
  const messages: ExtractedMessage[] = [];
  const system = anthropicText(body.system);
  if (system.trim()) messages.push({ role: 'system', content: system });

  for (const item of body.messages) {
    if (!item || typeof item !== 'object') continue;
    const message = item as Record<string, unknown>;
    const role = String(message.role || 'unknown');
    if (typeof message.content === 'string') {
      messages.push({ role, content: message.content });
      continue;
    }
    if (!Array.isArray(message.content)) continue;

    const texts: string[] = [];
    const toolCalls: NonNullable<ExtractedMessage['tool_calls']> = [];
    const flushText = () => {
      if (!texts.length && !toolCalls.length) return;
      const result: ExtractedMessage = { role, content: texts.join('\n') };
      if (toolCalls.length) result.tool_calls = [...toolCalls];
      messages.push(result);
      texts.length = 0;
      toolCalls.length = 0;
    };

    for (const block of message.content) {
      if (!block || typeof block !== 'object') continue;
      const typed = block as Record<string, unknown>;
      const type = String(typed.type || '');
      if (type === 'text' && typeof typed.text === 'string') {
        texts.push(typed.text);
      } else if (type === 'tool_use') {
        toolCalls.push({
          id: String(typed.id || ''),
          function: {
            name: String(typed.name || ''),
            arguments: typeof typed.input === 'string' ? typed.input : JSON.stringify(typed.input ?? {}),
          },
        });
      } else if (type === 'tool_result') {
        flushText();
        messages.push({
          role: 'tool',
          content: anthropicText(typed.content),
          tool_call_id: String(typed.tool_use_id || ''),
        });
      } else if (type === 'image') {
        texts.push('[image]');
      }
    }
    flushText();
  }
  return messages;
}

function anthropicText(value: unknown): string {
  if (typeof value === 'string') return value;
  if (!Array.isArray(value)) return '';
  return value
    .map(part => {
      if (!part || typeof part !== 'object') return '';
      const typed = part as Record<string, unknown>;
      return typeof typed.text === 'string' ? typed.text : typed.type === 'image' ? '[image]' : '';
    })
    .filter(Boolean)
    .join('\n');
}

// The server normalizes ChatML, Anthropic Messages and Responses requests into one ChatML
// request before replaying, so all three request shapes are replayable.
export function isReplayableRequest(input?: string | null): boolean {
  if (!input) return false;
  const parsed = tryParseJson(input);
  if (!parsed || typeof parsed !== 'object') return false;
  const body = parsed as { messages?: unknown; input?: unknown; instructions?: unknown };
  if (Array.isArray(body.messages)) return true;
  return Array.isArray(body.input) || typeof body.input === 'string' || typeof body.instructions === 'string';
}

// Oversized payloads are stored as a summary (LLMTracer#serializeSummary / #compactSummary).
export function isTruncatedPayload(input?: string | null): boolean {
  if (!input) return false;
  const parsed = tryParseJson(input);
  return !!parsed && typeof parsed === 'object' && (parsed as { truncated?: unknown }).truncated === true;
}

export function extractAssistantContent(output?: string | null): ExtractedAssistantOutput | null {
  if (!output) return null;
  const parsed = tryParseJson(output);
  if (parsed && typeof parsed === 'object') {
    const obj = parsed as Record<string, unknown>;
    if (Array.isArray(obj.output)) return responsesOutput(obj.output, output);
    if (Array.isArray(obj.content)) return anthropicOutput(obj.content, output);
    const result: ExtractedAssistantOutput = {
      content: typeof obj.content === 'string' ? obj.content : output,
      reasoning: typeof obj.reasoning_content === 'string' ? obj.reasoning_content : undefined,
    };
    if (Array.isArray(obj.tool_calls) && obj.tool_calls.length > 0) {
      const toolCalls = normalizeToolCalls(obj.tool_calls);
      if (toolCalls) result.tool_calls = toolCalls;
    }
    return result;
  }
  return { content: output };
}

export function formatDuration(ms?: number | null): string {
  if (!ms) return '-';
  if (ms < 1000) return `${ms}ms`;
  if (ms < 60000) return `${(ms / 1000).toFixed(1)}s`;
  return `${(ms / 60000).toFixed(1)}m`;
}

export function formatRelativeTime(iso?: string): string {
  if (!iso) return '-';
  const timestamp = new Date(iso).getTime();
  if (!Number.isFinite(timestamp)) return '-';

  const diffMs = Date.now() - timestamp;
  if (diffMs < 60000) return `${Math.max(0, Math.floor(diffMs / 1000))}s ago`;
  if (diffMs < 3600000) return `${Math.floor(diffMs / 60000)}m ago`;
  if (diffMs < 86400000) return `${Math.floor(diffMs / 3600000)}h ago`;
  return new Date(timestamp).toLocaleDateString() + ' ' + new Date(timestamp).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

export function formatTokenPair(input?: number | null, output?: number | null): string {
  const inputTokens = input || 0;
  const outputTokens = output || 0;
  if (!inputTokens && !outputTokens) return '-';
  return `${inputTokens.toLocaleString()} / ${outputTokens.toLocaleString()}`;
}

export function formatTokenCount(tokens?: number | null): string {
  return typeof tokens === 'number' ? tokens.toLocaleString() : '0';
}

export function formatCostUsd(cost?: number | null): string {
  if (typeof cost !== 'number' || !Number.isFinite(cost)) return '-';
  if (cost === 0) return '$0.0000';
  if (cost < 0.0001) return `$${cost.toFixed(6)}`;
  if (cost < 0.01) return `$${cost.toFixed(4)}`;
  return `$${cost.toFixed(2)}`;
}

export function formatCompact(n: number): string {
  if (!Number.isFinite(n)) return '0';
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(2).replace(/\.00$/, '')}M`;
  if (n >= 1_000) return `${(n / 1_000).toFixed(1).replace(/\.0$/, '')}K`;
  return Math.round(n).toLocaleString();
}

export function prettyContent(content?: string): string {
  if (!content) return '';
  try {
    return JSON.stringify(JSON.parse(content), null, 2);
  } catch {
    return content;
  }
}

function tryParseJson(str: string): unknown | null {
  try {
    return JSON.parse(str);
  } catch {
    return null;
  }
}

function chatMessages(messages: unknown[]): ExtractedMessage[] {
  return messages.map(message => {
    const msg = message as Record<string, unknown>;
    const result: ExtractedMessage = {
      role: String(msg.role || 'unknown'),
      content: extractMessageContent(msg.content),
    };
    if (Array.isArray(msg.tool_calls) && msg.tool_calls.length > 0) {
      const toolCalls = normalizeToolCalls(msg.tool_calls);
      if (toolCalls) result.tool_calls = toolCalls;
    }
    if (msg.tool_call_id) result.tool_call_id = String(msg.tool_call_id);
    if (msg.name) result.name = String(msg.name);
    return result;
  });
}

// Oversized trace inputs are stored as a summary that keeps only tool names, so tool_calls entries
// are plain strings there; normalize both shapes into the object form the messages view renders.
function normalizeToolCalls(value: unknown[]): ExtractedToolCall[] | undefined {
  const calls: ExtractedToolCall[] = [];
  for (const entry of value) {
    if (typeof entry === 'string') {
      if (entry.trim()) calls.push({ id: '', function: { name: entry, arguments: '' } });
      continue;
    }
    if (!entry || typeof entry !== 'object') continue;
    const obj = entry as Record<string, unknown>;
    const fn = obj.function && typeof obj.function === 'object' ? obj.function as Record<string, unknown> : null;
    const name = String(fn?.name ?? obj.name ?? '');
    if (!name) continue;
    const args = fn?.arguments ?? obj.arguments;
    calls.push({
      id: String(obj.id ?? ''),
      function: {
        name,
        arguments: typeof args === 'string' ? args : args == null ? '' : JSON.stringify(args),
      },
    });
  }
  return calls.length > 0 ? calls : undefined;
}

function responsesMessages(body: { instructions?: unknown; input?: unknown }): ExtractedMessage[] {
  const messages: ExtractedMessage[] = [];
  if (typeof body.instructions === 'string' && body.instructions.trim()) {
    messages.push({ role: 'system', content: body.instructions });
  }
  if (typeof body.input === 'string') {
    messages.push({ role: 'user', content: body.input });
    return messages;
  }
  if (!Array.isArray(body.input)) return messages;
  for (const item of body.input) {
    const message = responsesItemMessage(item);
    if (message) messages.push(message);
  }
  return messages;
}

function responsesItemMessage(item: unknown): ExtractedMessage | null {
  if (!item || typeof item !== 'object') return null;
  const obj = item as Record<string, unknown>;
  const type = String(obj.type || 'message');
  if (type === 'function_call') {
    return { role: 'assistant', content: '', tool_calls: [responsesToolCall(obj)] };
  }
  if (type === 'function_call_output') {
    return {
      role: 'tool',
      content: typeof obj.output === 'string' ? obj.output : extractMessageContent(obj.output),
      tool_call_id: String(obj.call_id || ''),
    };
  }
  if (type !== 'message') return null;
  // responses marks developer instructions with a dedicated role that renders as system
  const role = String(obj.role || 'user');
  return { role: role === 'developer' ? 'system' : role, content: extractMessageContent(obj.content) };
}

function responsesToolCall(obj: Record<string, unknown>): { id: string; function: { name: string; arguments: string } } {
  return {
    id: String(obj.call_id || obj.id || ''),
    function: {
      name: String(obj.name || ''),
      arguments: typeof obj.arguments === 'string' ? obj.arguments : '',
    },
  };
}

function anthropicOutput(content: unknown[], raw: string): ExtractedAssistantOutput {
  const texts: string[] = [];
  const reasoning: string[] = [];
  const toolCalls: NonNullable<ExtractedAssistantOutput['tool_calls']> = [];
  for (const item of content) {
    if (!item || typeof item !== 'object') continue;
    const block = item as Record<string, unknown>;
    const type = String(block.type || '');
    if (type === 'text' && typeof block.text === 'string') texts.push(block.text);
    else if (type === 'thinking' && typeof block.thinking === 'string') reasoning.push(block.thinking);
    else if (type === 'tool_use') {
      toolCalls.push({
        id: String(block.id || ''),
        function: {
          name: String(block.name || ''),
          arguments: typeof block.input === 'string' ? block.input : JSON.stringify(block.input ?? {}),
        },
      });
    }
  }
  const text = texts.filter(Boolean).join('\n');
  const result: ExtractedAssistantOutput = { content: text || (toolCalls.length ? '' : raw) };
  const reasoningText = reasoning.filter(Boolean).join('\n');
  if (reasoningText) result.reasoning = reasoningText;
  if (toolCalls.length > 0) result.tool_calls = toolCalls;
  return result;
}

function responsesOutput(items: unknown[], raw: string): ExtractedAssistantOutput {
  const texts: string[] = [];
  const reasoning: string[] = [];
  const toolCalls: NonNullable<ExtractedAssistantOutput['tool_calls']> = [];
  for (const item of items) {
    if (!item || typeof item !== 'object') continue;
    const obj = item as Record<string, unknown>;
    const type = String(obj.type || '');
    if (type === 'message') texts.push(extractMessageContent(obj.content));
    else if (type === 'function_call') toolCalls.push(responsesToolCall(obj));
    else if (type === 'reasoning') reasoning.push(extractMessageContent(obj.summary));
  }

  const content = texts.filter(Boolean).join('\n');
  const result: ExtractedAssistantOutput = { content: content || raw };
  const reasoningText = reasoning.filter(Boolean).join('\n');
  if (reasoningText) result.reasoning = reasoningText;
  if (toolCalls.length > 0) result.tool_calls = toolCalls;
  return result;
}

function extractMessageContent(content: unknown): string {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return '';

  return content
    .map(part => {
      if (typeof part === 'string') return part;
      if (part && typeof part === 'object') {
        const obj = part as Record<string, unknown>;
        if (typeof obj.text === 'string') return obj.text;
        if (typeof obj.content === 'string') return obj.content;
      }
      return '';
    })
    .join('');
}

function extractFirstString(value: unknown): string {
  if (typeof value === 'string') return value;
  if (Array.isArray(value)) {
    for (const item of value) {
      const found = extractFirstString(item);
      if (found) return found;
    }
  }
  if (value && typeof value === 'object') {
    for (const item of Object.values(value)) {
      const found = extractFirstString(item);
      if (found) return found;
    }
  }
  return '';
}

function compactText(text: string, maxLength: number): string {
  const compacted = text.replace(/\s+/g, ' ').trim();
  return compacted.length > maxLength ? `${compacted.slice(0, maxLength)}...` : compacted;
}

function isSubAgentToolSpan(span: SpanNode | Span): boolean {
  return spanAttr(span, 'tool.is_sub_agent') === 'true';
}

function spanAttr(span: SpanNode | Span, ...keys: string[]): string {
  for (const key of keys) {
    const value = span.attributes?.[key];
    if (value && value.trim()) return value;
  }
  return '';
}

function toMs(iso?: string | null): number {
  if (!iso) return 0;
  const value = new Date(iso).getTime();
  return Number.isFinite(value) ? value : 0;
}

function clamp(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value));
}
