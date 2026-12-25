// Inspector for one selected step: its timing and identity, then every payload in full.
import { createEl, prettyJson } from '../chat/transcriptView';
import { recordRef, recordText, type TranscriptRecord, type TurnInput } from '../transcript/records';
import { clockTime, compactCount, formatDuration } from './traceFormat';
import type { TraceCall, TraceNote, TraceStep, TraceTurn } from './traceModel';
import type { TraceRow } from './traceRows';

export interface TraceDetailActions {
  payload(seq: number, field: string, index?: number): Promise<{ text?: string; path?: string }>;
  openFile(path: string): Promise<void>;
  copy(text: string): Promise<void>;
  close(): void;
}

interface Section {
  key: string;
  title: string;
  text: string;
  /** Where the full text lives when the record only holds a preview. */
  full: { seq: number; field: string; index?: number } | null;
  /** A preview whose full text the engine no longer has. */
  truncated: boolean;
  json?: boolean;
  tone?: 'failed';
}

const KIND_LABEL: Record<TraceRow['kind'], string> = {
  user: 'User', context: 'Context', assistant: 'Assistant', tool: 'Tool', subtool: 'Subtool', error: 'Error',
};

/**
 * Shows one step and follows it while it is still changing: a running call gains its result without
 * the reader losing their scroll position, a text selection or a payload they loaded in full.
 */
export class TraceDetailView {
  readonly root = createEl('div', 'trace-detail-content');
  private readonly badge = createEl('span');
  private readonly title = createEl('span', 'trace-detail-title');
  private readonly body = createEl('div', 'trace-detail-body');
  private readonly facts = createEl('dl', 'trace-facts');
  private readonly sections = new Map<string, HTMLElement>();
  private rowId: string | null = null;
  private factsKey = '';

  constructor(private readonly actions: TraceDetailActions) {
    const head = createEl('div', 'trace-detail-head');
    const close = createEl('button', 'trace-detail-close', '×') as HTMLButtonElement;
    close.type = 'button';
    close.title = 'Close (Esc)';
    close.setAttribute('aria-label', 'Close step details');
    close.onclick = () => this.actions.close();
    head.append(this.badge, this.title, close);
    this.root.append(head, this.body);
  }

  update(row: TraceRow): void {
    if (row.id !== this.rowId) {
      this.rowId = row.id;
      this.factsKey = '';
      this.sections.clear();
      this.body.replaceChildren(this.facts);
      this.body.scrollTop = 0;
    }
    this.badge.className = `trace-badge ${badgeTone(row)}`;
    this.badge.textContent = KIND_LABEL[row.kind];
    this.title.textContent = row.title || (row.startsTurn ? 'Turn input' : KIND_LABEL[row.kind]);
    const facts = factsOf(row);
    const factsKey = JSON.stringify(facts);
    if (factsKey !== this.factsKey) {
      this.factsKey = factsKey;
      this.facts.replaceChildren(...facts.flatMap(([name, value]) => [createEl('dt', undefined, name), createEl('dd', undefined, value)]));
    }
    let previous: Element = this.facts;
    for (const section of sectionsOf(row)) {
      const node = this.sections.get(section.key) ?? sectionView(section, this.actions);
      this.sections.set(section.key, node);
      if (previous.nextElementSibling !== node) previous.after(node);
      previous = node;
    }
  }
}

export function badgeTone(row: TraceRow): string {
  return row.status === 'failed' || row.status === 'denied' ? `${row.kind} failed` : row.kind;
}

function factsOf(row: TraceRow): Array<[string, string]> {
  const { source } = row;
  const facts: Array<[string, string]> = [];
  if (source.type === 'call') facts.push(...callFacts(source, row));
  else if (source.type === 'step') facts.push(...stepFacts(source));
  else if (row.startsTurn) facts.push(...turnFacts(row.turn, source));
  else if (source.span) facts.push(['Time', clockTime(source.span.start)]);
  if (row.turn.untimed) facts.push(['Timing', 'Not recorded — rebuilt from the saved context']);
  return facts;
}

function callFacts(call: TraceCall, row: TraceRow): Array<[string, string]> {
  const facts: Array<[string, string]> = [['Status', row.note ? `${call.status} · ${row.note}` : call.status]];
  if (call.span) facts.push(['Started', clockTime(call.span.start)]);
  if (call.durationMs !== null) facts.push(['Duration', formatDuration(call.durationMs)]);
  if (call.wait?.end) facts.push(['Approval wait', formatDuration(call.wait.end - call.wait.start)]);
  if (call.decision) facts.push(['Decision', call.decision.toLowerCase().replace(/_/g, ' ')]);
  if (call.orphan) facts.push(['Parent', 'A subagent started in another turn']);
  if (call.children.length) facts.push(['Nested calls', String(call.children.length)]);
  if (typeof call.start?.model === 'string') facts.push(['Model', call.start.model]);
  if (call.callId) facts.push(['Call ID', call.callId]);
  return facts;
}

function stepFacts(step: TraceStep): Array<[string, string]> {
  const facts: Array<[string, string]> = [];
  if (step.span) facts.push(['Started', clockTime(step.span.start)]);
  if (step.span?.end) facts.push(['Model time', `≈ ${formatDuration(step.span.end - step.span.start)}`]);
  const silent = step.silentSpans.reduce((sum, span) => sum + (span.end ?? span.start) - span.start, 0);
  if (silent > 0) facts.push(['Between its calls', `≈ ${formatDuration(silent)} more model time, with no message`]);
  const thinking = step.reasoning.reduce((sum, record) => sum + (typeof record.durationMs === 'number' ? record.durationMs : 0), 0);
  if (thinking > 0) facts.push(['Reasoning', formatDuration(thinking)]);
  if (step.calls.length) facts.push(['Tool calls', String(step.calls.length)]);
  return facts;
}

function turnFacts(turn: TraceTurn, head: TraceNote): Array<[string, string]> {
  const facts: Array<[string, string]> = [['Turn', turn.status]];
  if (head.span) facts.push(['Started', new Date(head.span.start).toLocaleString()]);
  if (turn.durationMs !== null) facts.push(['Duration', formatDuration(turn.durationMs)]);
  if (turn.firstTokenMs !== null) facts.push(['First-token wait', `${formatDuration(turn.firstTokenMs)} in total`]);
  if (turn.model) facts.push(['Model', turn.thinkingLevel ? `${turn.model} · ${turn.thinkingLevel}` : turn.model]);
  if (turn.usage) {
    const { input, output, cached, cost } = turn.usage;
    const share = input > 0 ? ` (${compactCount(cached)} cached, ${Math.round((cached / input) * 100)}%)` : '';
    facts.push(['Input', `${compactCount(input)} tokens${share}`], ['Output', `${compactCount(output)} tokens`]);
    if (cost > 0) facts.push(['Cost', `$${cost < 0.01 ? cost.toFixed(4) : cost.toFixed(2)}`]);
    facts.push(['Scope', 'Main agent only; subagent tokens are not recorded']);
  }
  if (turn.inherited) facts.push(['Origin', 'Copied from the session this one was forked from']);
  return facts;
}

function sectionsOf(row: TraceRow): Section[] {
  const { source } = row;
  if (source.type === 'note') return noteSections(source);
  if (source.type === 'step') {
    return [
      ...source.reasoning.map((record) => section('Reasoning', record, 'reasoning')),
      ...source.text.map((record) => section('Response', record, record.kind === 'assistant_text' ? 'text' : 'output')),
    ].filter((entry): entry is Section => entry !== null);
  }
  const sections: Array<Section | null> = [];
  if (source.start) {
    sections.push(section('Arguments', source.start, 'arguments', { json: true }));
    sections.push(section('Diff', source.start, 'diff'));
  }
  // What was recorded is the result after the engine shortened it for the model, not the raw output.
  if (source.result) sections.push(section('Result sent to the model', source.result, 'result', source.status === 'failed' ? { tone: 'failed' } : {}));
  return sections.filter((entry): entry is Section => entry !== null);
}

function noteSections(note: TraceNote): Section[] {
  const { record } = note;
  const plain: Section = { key: 'text', title: note.label, text: note.text, full: null, truncated: false };
  if (!record) return [plain];
  if (record.kind === 'turn_start' && note.inputIndex !== null) {
    const input = (record.inputs as TurnInput[])[note.inputIndex] ?? {};
    const sections: Section[] = [];
    const text = input.text ?? input.text_preview;
    if (text) {
      sections.push({
        key: 'message', title: 'Message', text, truncated: false,
        full: input.text_ref ? { seq: record.seq, field: 'inputs', index: note.inputIndex } : null,
      });
    }
    if (input.attachments?.length) {
      const names = input.attachments.map((entry) => `${entry.filename ?? 'attachment'}${entry.mediaType ? ` (${entry.mediaType})` : ''}`);
      sections.push({ key: 'attachments', title: 'Attachments', text: names.join('\n'), full: null, truncated: false });
    }
    return sections;
  }
  const own = section('Message', record, record.kind === 'error' || record.kind === 'sandbox' ? 'message' : 'text',
    note.kind === 'error' ? { tone: 'failed' } : {});
  const sections = [own ?? plain];
  const detail = section('Detail', record, 'detail');
  if (detail) sections.push(detail);
  return sections;
}

function section(title: string, record: TranscriptRecord, field: string, options: Pick<Section, 'json' | 'tone'> = {}): Section | null {
  const text = recordText(record, field);
  if (!text) return null;
  return {
    key: `${record.seq}:${field}`, title, text, ...options,
    full: recordRef(record, field) ? { seq: record.seq, field } : null,
    truncated: record[`${field}_truncated`] === true,
  };
}

function sectionView(entry: Section, actions: TraceDetailActions): HTMLElement {
  const root = createEl('section', 'trace-section');
  const head = createEl('div', 'trace-section-head');
  const pre = createEl('pre', entry.tone === 'failed' ? 'trace-payload failed' : 'trace-payload');
  let text = entry.text;
  let partial = entry.full !== null;
  const show = (): void => { pre.textContent = entry.json ? prettyJson(text) : text; };
  show();
  head.append(createEl('h3', undefined, entry.title));
  if (entry.full) {
    const { seq, field, index } = entry.full;
    const load = createEl('button', 'trace-link', 'Load full') as HTMLButtonElement;
    load.type = 'button';
    load.onclick = async () => {
      load.disabled = true;
      try {
        const payload = await actions.payload(seq, field, index);
        if (typeof payload.text === 'string') {
          text = payload.text;
          partial = false;
          show();
          describe();
          load.remove();
        } else if (payload.path) await actions.openFile(payload.path);
      } catch (error) {
        load.textContent = 'Could not load — retry';
        load.title = error instanceof Error ? error.message : String(error);
      } finally {
        load.disabled = false;
      }
    };
    head.append(load);
  }
  const copy = createEl('button', 'trace-link') as HTMLButtonElement;
  copy.type = 'button';
  const note = createEl('div', 'trace-section-note');
  // A fragment must not pass for the whole: neither on screen nor on the clipboard.
  const describe = (): void => {
    copy.textContent = partial || entry.truncated ? 'Copy preview' : 'Copy';
    note.hidden = !partial && !entry.truncated;
    const length = text.length.toLocaleString('en-US');
    note.textContent = partial ? `Preview: the first ${length} characters` : 'Shortened when it was saved; the full text is not available.';
  };
  describe();
  copy.onclick = async () => {
    await actions.copy(text);
    copy.textContent = 'Copied';
    window.setTimeout(describe, 1200);
  };
  head.append(copy);
  root.append(head, pre, note);
  return root;
}
