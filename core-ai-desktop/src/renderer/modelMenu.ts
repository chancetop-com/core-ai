// What the model menus list: every model the user can switch to, by the connection that runs it.
import { scopedModelsForConnection, type ConnectionModelOption, type ConnectionOption } from './sessionSurfaces';

export interface ModelChoice {
  /** The same model can be offered by two connections, so the model name alone does not identify it. */
  key: string;
  connectionId: string;
  model: string;
  label: string;
  title: string;
}

export interface ModelGroup {
  /** Null for models that need no heading because there is nothing to tell them apart from. */
  label: string | null;
  choices: ModelChoice[];
}

/** One line of the picker. */
export interface ModelEntry {
  key: string;
  label: string;
  /** What choosing the line switches to. */
  choice: ModelChoice;
  /** Antigravity offers a model once per thinking level; here it is one line, and these are its levels. */
  variants: Array<{ level: string; choice: ModelChoice }>;
  source: string;
  vendor: string | null;
}

export interface ModelSource {
  connectionId: string;
  label: string;
  entries: ModelEntry[];
  /** The model the connection starts with. */
  defaultKey: string | null;
  /** Why there is nothing to choose from. */
  problem: string | null;
}

export const QUICK_MODELS = 5;
const LEVELS = ['minimal', 'low', 'medium', 'high', 'xhigh', 'max'];
const VARIANT = new RegExp(`^(.+)-(${LEVELS.join('|')})$`);

export function choiceKey(connectionId: string, model: string): string {
  return `${connectionId.toLowerCase()}\n${model}`;
}

export function modelGroups(connections: ConnectionOption[], activeConnectionId: string | null, activeModel: string | null): ModelGroup[] {
  const active = scopedModelsForConnection(connections, activeConnectionId, activeModel);
  const others = connections.filter((connection) => connection !== active.connection && connection.models.length > 0 && connection.status !== 'missing');
  const groups: ModelGroup[] = [];
  if (active.connection) {
    // A model that is in use but no longer listed stays selectable, ahead of the list it is not part of.
    if (active.unlisted) groups.push({ label: null, choices: [choice(active.connection, active.models[0])] });
    groups.push(...groupsOf(active.connection, active.unlisted ? active.models.slice(1) : active.models, others.length > 0));
  }
  for (const connection of others) {
    groups.push(...groupsOf(connection, connection.models, true));
  }
  return groups.filter((group) => group.choices.length > 0);
}

/** A server passes on models of several vendors, and those are how people look for one. */
function groupsOf(connection: ConnectionOption, models: ConnectionModelOption[], named: boolean): ModelGroup[] {
  const vendors = connection.kind === 'server' && models.some((entry) => entry.upstreamProvider);
  if (!vendors) return [{ label: named ? connection.label : null, choices: models.map((entry) => choice(connection, entry)) }];
  const groups = new Map<string, ModelChoice[]>();
  for (const entry of models) {
    const vendor = entry.upstreamProvider ?? 'Other';
    groups.set(vendor, [...(groups.get(vendor) ?? []), choice(connection, entry)]);
  }
  return [...groups].map(([vendor, choices]) => ({ label: named ? `${connection.label} · ${vendor}` : vendor, choices }));
}

function choice(connection: ConnectionOption, entry: ConnectionModelOption): ModelChoice {
  return {
    key: choiceKey(connection.connectionId, entry.model),
    connectionId: connection.connectionId,
    model: entry.model,
    label: entry.displayName || entry.model,
    title: entry.upstreamProvider ? `${entry.upstreamProvider} · ${entry.model}` : entry.model,
  };
}

/**
 * The connections in the order they come, whichever is in use, so that each stays in its place. `recent` are the
 * keys of earlier picks: they decide which level a model with variants is switched to.
 */
export function modelSources(connections: ConnectionOption[], activeConnectionId: string | null, activeModel: string | null,
                             agentIds: ReadonlySet<string>, recent: string[] = []): ModelSource[] {
  const active = scopedModelsForConnection(connections, activeConnectionId, activeModel);
  const activeKey = active.connection && activeModel ? choiceKey(active.connection.connectionId, activeModel) : null;
  const sources: ModelSource[] = [];
  for (const connection of connections) {
    const models = connection === active.connection ? active.models : connection.models;
    if (connection.status === 'missing' || (models.length === 0 && connection.status !== 'degraded')) continue;
    const defaultKey = connection.defaultModel ? choiceKey(connection.connectionId, connection.defaultModel) : null;
    sources.push({
      connectionId: connection.connectionId,
      label: connection.label,
      entries: entriesOf(connection, models, agentIds.has(connection.connectionId.toLowerCase()), [activeKey, ...recent, defaultKey]),
      defaultKey,
      problem: models.length === 0 ? connection.error || 'Its models could not be loaded' : null,
    });
  }
  return sources;
}

function entriesOf(connection: ConnectionOption, models: ConnectionModelOption[], agent: boolean, preferred: Array<string | null>): ModelEntry[] {
  const families = new Map<string, ModelEntry[]>();
  for (const model of models) {
    const own = choice(connection, model);
    const [, family, level] = (agent && VARIANT.exec(model.model)) || [null, model.model, null];
    const entry: ModelEntry = {
      key: own.key, label: own.label, choice: own, variants: level ? [{ level, choice: own }] : [],
      source: connection.label, vendor: model.upstreamProvider ?? null,
    };
    families.set(family, [...(families.get(family) ?? []), entry]);
  }
  return [...families].flatMap(([family, entries]) => (entries.length > 1 && entries.every((entry) => entry.variants.length)
    ? [merged(connection, family, entries, preferred)]
    : entries.map((entry) => ({ ...entry, variants: [] }))));
}

function merged(connection: ConnectionOption, family: string, entries: ModelEntry[], preferred: Array<string | null>): ModelEntry {
  const variants = entries.flatMap((entry) => entry.variants).sort((a, b) => LEVELS.indexOf(a.level) - LEVELS.indexOf(b.level));
  const known = preferred.map((key) => variants.find((variant) => variant.choice.key === key)).find(Boolean);
  const start = known ?? variants.find((variant) => variant.level === 'medium') ?? variants[0];
  return { ...entries[0], key: choiceKey(connection.connectionId, family), label: family, choice: start.choice, variants };
}

export function findEntry(sources: ModelSource[], key: string | null): ModelEntry | null {
  if (!key) return null;
  return sources.flatMap((source) => source.entries).find((entry) => entry.choice.key === key || entry.variants.some((variant) => variant.choice.key === key)) ?? null;
}

/**
 * The few models worth a place on the first page: the one in use, earlier picks, then what each connection
 * starts with. A pick keeps the order, so that a model stays where people remember it.
 */
export function quickModels(sources: ModelSource[], activeKey: string | null, startKey: string | null, recent: string[]): ModelEntry[] {
  const listed = new Map<string, ModelEntry>();
  for (const key of [...recent, startKey, ...sources.map((source) => source.defaultKey)]) {
    const entry = findEntry(sources, key);
    if (entry && listed.size < QUICK_MODELS) listed.set(entry.key, entry);
  }
  const active = findEntry(sources, activeKey);
  if (!active || listed.has(active.key)) return [...listed.values()];
  return [active, ...[...listed.values()].slice(0, QUICK_MODELS - 1)];
}

/** The keys to remember after a pick from a menu that showed `quick`. */
export function rememberPick(quick: ModelEntry[], sources: ModelSource[], picked: string): string[] {
  const entry = findEntry(sources, picked);
  if (quick.some((item) => item.key === entry?.key)) return quick.map((item) => (item.key === entry?.key ? picked : item.choice.key));
  return [picked, ...quick.map((item) => item.choice.key)].slice(0, QUICK_MODELS);
}

/** Every word has to be somewhere in the model's name, its vendor or its connection. */
export function searchModels(sources: ModelSource[], query: string): ModelEntry[] {
  const words = query.toLowerCase().split(/\s+/).filter(Boolean);
  return sources.flatMap((source) => source.entries).filter((entry) => {
    const text = [entry.label, entry.choice.model, entry.vendor, entry.source].join(' ').toLowerCase();
    return words.every((word) => text.includes(word));
  });
}
