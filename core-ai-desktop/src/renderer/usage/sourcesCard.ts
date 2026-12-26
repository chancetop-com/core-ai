// "Models by source": every model name under the source that served it — the connections this app's
// chats ran on, then the other coding tools on this computer. Tokens are the unit they share.
import { ANTIGRAVITY_PROTOCOL } from '../../shared/antigravity';
import type { PlanId } from '../../shared/planQuota';
import type { ToolModelUsage, ToolUsageReport } from '../../shared/toolUsage';
import { formatCount, totalTokens, type UsageEnvelope, type UsageRange, type UsageSource, type UsageTotals } from '../../shared/usage';
import { cachedShare, costText, el, shareCell } from './parts';

type Counts = Pick<UsageTotals, 'requests' | 'inputTokens' | 'outputTokens' | 'cachedTokens'>;
type ModelRow = Counts & { name: string; cost: string };
type SourceRow = ModelRow & { note: string; models: ModelRow[] };

const TOOL_NAMES: Record<PlanId, string> = { claude: 'Claude Code', codex: 'Codex', antigravity: 'Antigravity' };
const HEADERS = ['Source and model', 'Requests', 'Input', 'Cached', 'Output', 'Cost'];
/** Their records hold tokens, not prices, and a subscription is not billed per token. */
const NO_COST = '—';

/** Kept across redraws, so a finished turn does not blank the other tools while they are asked again. */
let latest: { range: UsageRange; report: ToolUsageReport } | null = null;
let mounted: { card: HTMLElement; load: () => Promise<void> } | null = null;

/** `loadTools` is null when a project is selected: the other tools' records are not split that way. */
export function sourcesCard(
  sources: UsageSource[],
  loadTools: ((range: UsageRange) => Promise<UsageEnvelope<ToolUsageReport>>) | null,
  range: UsageRange,
): HTMLElement {
  const card = el('section', 'usage-card');
  let failed: string | null = null;
  const draw = (): void => {
    const tools = loadTools && latest?.range === range ? latest.report : null;
    // agy records the chats it runs for this app like any other, so they would be listed twice.
    const recorded = tools?.rows.some((row) => row.tool === 'antigravity') === true;
    const connections = recorded ? sources.filter((source) => source.key !== ANTIGRAVITY_PROTOCOL) : sources;
    const rows = [...connections.map(connectionRow), ...toolRows(tools?.rows ?? [], connections.length < sources.length)].sort((a, b) => totalTokens(b) - totalTokens(a));
    const head = el('div', 'usage-card-head');
    head.append(el('h3', undefined, 'Models by source'));
    if (loadTools && !failed && tools?.scanning !== false) head.append(el('span', 'usage-card-note', 'Reading records…'));
    const content: HTMLElement[] = [head];
    if (rows.length) content.push(sourcesTable(rows));
    for (const note of notes(loadTools !== null, tools, failed, rows.length > 0)) content.push(el('p', 'usage-source-note', note));
    card.replaceChildren(...content);
  };
  const load = async (): Promise<void> => {
    if (!loadTools) return;
    const response = await loadTools(range).catch((error: unknown) => ({ ok: false as const, code: 'failed', message: String(error) }));
    if (mounted?.card !== card) return;
    failed = response.ok ? null : response.message;
    if (response.ok) latest = { range, report: response.result };
    draw();
  };
  mounted = { card, load };
  draw();
  void load();
  return card;
}

export function refreshSourcesCard(): void {
  if (mounted?.card.isConnected) void mounted.load();
}

function connectionRow(source: UsageSource): SourceRow {
  return {
    ...source,
    name: source.label ?? 'Connection not recorded',
    note: 'core-ai',
    cost: costText(source),
    models: source.models.map((model) => ({ ...model, name: model.label ?? 'Model not recorded', cost: costText(model) })),
  };
}

function toolRows(usage: ToolModelUsage[], withOwnChats: boolean): SourceRow[] {
  const tools = new Map<PlanId, ToolModelUsage[]>();
  for (const row of usage) tools.set(row.tool, [...tools.get(row.tool) ?? [], row]);
  return [...tools].map(([tool, rows]) => {
    const sum = (pick: (row: Counts) => number): number => rows.reduce((total, row) => total + pick(row), 0);
    return {
      name: TOOL_NAMES[tool],
      note: tool === 'antigravity' && withOwnChats ? 'its own sessions and chats here' : 'its own sessions',
      requests: sum((row) => row.requests),
      inputTokens: sum((row) => row.inputTokens),
      outputTokens: sum((row) => row.outputTokens),
      cachedTokens: sum((row) => row.cachedTokens),
      cost: NO_COST,
      models: rows
        .map((row) => ({ ...row, name: row.model === 'unknown' ? 'Model not recorded' : row.model, cost: NO_COST }))
        .sort((a, b) => totalTokens(b) - totalTokens(a)),
    };
  });
}

function sourcesTable(sources: SourceRow[]): HTMLElement {
  const table = el('table', 'usage-table usage-sources');
  const head = el('tr');
  for (const header of HEADERS) head.append(el('th', undefined, header));
  const header = el('thead');
  header.append(head);
  table.append(header);
  for (const source of sources) {
    const body = el('tbody');
    const name = el('div', 'usage-source-name');
    name.append(el('b', undefined, source.name), el('span', undefined, source.note));
    body.append(row('usage-source', name, source));
    // Share of the source, not of everything: one heavy tool would flatten all the others to zero.
    for (const model of source.models) body.append(row('usage-model', shareCell(model.name, totalTokens(model), totalTokens(source)), model));
    table.append(body);
  }
  const wrap = el('div', 'usage-table-wrap');
  wrap.append(table);
  return wrap;
}

function row(className: string, name: HTMLElement, counts: ModelRow): HTMLElement {
  const line = el('tr', className);
  const cells = [name, formatCount(counts.requests), formatCount(counts.inputTokens), cachedShare(counts), formatCount(counts.outputTokens), counts.cost];
  for (const cell of cells) {
    const slot = el('td');
    slot.append(cell);
    line.append(slot);
  }
  return line;
}

function notes(withTools: boolean, tools: ToolUsageReport | null, failed: string | null, hasRows: boolean): string[] {
  if (!withTools) return ['Claude Code, Codex and Antigravity are not split by project, so they are left out here.'];
  if (failed) return [`Could not read the other tools' records: ${failed}`];
  if (!tools || (tools.scanning && tools.rows.length === 0)) {
    return ['Looking through the records of Claude Code, Codex and Antigravity. The first time can take a minute.'];
  }
  const messages = tools.unreadable.map((tool) => `Some ${TOOL_NAMES[tool]} records are in a format this version cannot read, so its numbers are incomplete.`);
  return hasRows || messages.length ? messages : ['No usage recorded in this period.'];
}
