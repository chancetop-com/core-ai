// What the composer's model menu lists: every model the user can switch to, grouped by the connection
// that runs it, with the connection in use first.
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
  /** Listed, so people find them, but not for the chat that is open. */
  disabled?: boolean;
}

/** Connections that bring their own agent, which cannot take over a chat another one has begun. */
export interface AgentConnections {
  ids: ReadonlySet<string>;
  /** Whether the open chat has a first message. */
  chatStarted: boolean;
}

const NO_AGENTS: AgentConnections = { ids: new Set(), chatStarted: false };

export function choiceKey(connectionId: string, model: string): string {
  return `${connectionId.toLowerCase()}\n${model}`;
}

export function modelGroups(connections: ConnectionOption[], activeConnectionId: string | null, activeModel: string | null, agents: AgentConnections = NO_AGENTS): ModelGroup[] {
  const agentOf = (id: string | undefined): string | null => (id && agents.ids.has(id.toLowerCase()) ? id.toLowerCase() : null);
  const active = scopedModelsForConnection(connections, activeConnectionId, activeModel);
  const others = connections.filter((connection) => connection !== active.connection && connection.models.length > 0 && connection.status !== 'missing');
  const groups: ModelGroup[] = [];
  if (active.connection) {
    // A model that is in use but no longer listed stays selectable, ahead of the list it is not part of.
    if (active.unlisted) groups.push({ label: null, choices: [choice(active.connection, active.models[0])] });
    groups.push(...groupsOf(active.connection, active.unlisted ? active.models.slice(1) : active.models, others.length > 0));
  }
  for (const connection of others) {
    const other = agents.chatStarted && active.connection !== null && agentOf(connection.connectionId) !== agentOf(active.connection.connectionId);
    groups.push(...groupsOf(connection, connection.models, true).map((group) => (other ? { ...group, label: `${group.label} — new chats only`, disabled: true } : group)));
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
