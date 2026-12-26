// Settings → Models & Gateway → Default model: which model a new chat starts with, and what the rest uses when
// that is an agent, which can run chats but answer nothing else.
import { createEl } from './chat/transcriptView';
import { choiceKey, modelGroups, type ModelChoice, type ModelGroup } from './modelMenu';
import type { ConnectionOption } from './sessionSurfaces';

export interface ModelDefault {
  connectionId: string | null;
  label: string | null;
  defaultModel: string | null;
}

export interface ModelDefaultsHost {
  connections: ConnectionOption[];
  /** Connections that bring an agent of their own, in lower case. */
  agentIds: ReadonlySet<string>;
  newChat: ModelDefault;
  /** What chats from a phone and the CLI start with. */
  background: ModelDefault;
  /** Null as the model: the one the connection starts with by itself. */
  setNewChat(connectionId: string, model: string | null): Promise<void>;
  setBackground(connectionId: string, model: string | null): Promise<void>;
}

/** Puts the groups into the select and returns the choices by the value of their option. */
export function fillModelSelect(select: HTMLSelectElement, groups: ModelGroup[]): Map<string, ModelChoice> {
  const choices = new Map<string, ModelChoice>();
  for (const group of groups) {
    let parent: HTMLElement = select;
    if (group.label !== null) {
      const heading = createEl('optgroup');
      heading.label = group.label;
      heading.disabled = group.disabled === true;
      select.append(heading);
      parent = heading;
    }
    for (const choice of group.choices) {
      choices.set(choice.key, choice);
      const option = createEl('option', undefined, choice.label);
      option.value = choice.key;
      option.title = choice.title;
      parent.append(option);
    }
  }
  return choices;
}

/** Shows what is in use although it cannot be chosen; the browser would show the first choice as the one in use. */
export function showUnlisted(select: HTMLSelectElement, label: string): void {
  const current = createEl('option', undefined, label);
  current.value = '';
  current.disabled = true;
  current.selected = true;
  select.prepend(current);
}

/** Every model that can be a default. A server whose models are not known yet can still be chosen as a whole. */
export function defaultGroups(connections: ConnectionOption[], current: ModelDefault): ModelGroup[] {
  const unknown = connections.filter((connection) => connection.kind === 'server' && connection.models.length === 0);
  return [
    ...modelGroups(connections, current.connectionId, current.defaultModel),
    ...unknown.map((connection) => ({
      label: connection.label,
      choices: [{ key: choiceKey(connection.connectionId, ''), connectionId: connection.connectionId, model: '', label: 'Default model of the server', title: connection.label }],
    })),
  ];
}

export function modelDefaultsSection(host: ModelDefaultsHost): HTMLElement {
  const isAgent = (id: string | null): boolean => id !== null && host.agentIds.has(id.toLowerCase());
  const root = createEl('div', 'settings-card settings-rows-card model-defaults');
  const agent = isAgent(host.newChat.connectionId);
  root.append(row(
    'New chats start with',
    agent
      ? `Runs in ${host.newChat.label}. You can pick another model below the message box until the chat has begun.`
      : `${host.newChat.label ? `From ${host.newChat.label}. ` : ''}You can pick another model for a chat below its message box. Chats from your phone and the CLI start with this one too.`,
    picker('New chats start with', host.connections, host.newChat, host.setNewChat),
  ));
  if (!agent) return root;
  const models = host.connections.filter((connection) => !isAgent(connection.connectionId));
  root.append(row(
    'Everything else uses',
    `${host.newChat.label} can only run chats you start here. Chats from your phone and the CLI need a model.`,
    models.length
      ? picker('Everything else uses', models, isAgent(host.background.connectionId) ? { connectionId: null, label: null, defaultModel: null } : host.background, host.setBackground)
      : createEl('span', 'hint', 'Nothing yet. Connect an account or add a provider above.'),
  ));
  return root;
}

function picker(label: string, connections: ConnectionOption[], current: ModelDefault, choose: ModelDefaultsHost['setNewChat']): HTMLElement {
  const select = createEl('select', 'model-default-select');
  select.setAttribute('aria-label', label);
  const choices = fillModelSelect(select, defaultGroups(connections, current));
  const key = current.connectionId ? choiceKey(current.connectionId, current.defaultModel ?? '') : '';
  if (choices.has(key)) select.value = key;
  else showUnlisted(select, current.defaultModel ?? current.label ?? 'Select a model');
  select.disabled = choices.size === 0;
  select.onchange = () => {
    const picked = choices.get(select.value);
    if (!picked) return;
    select.disabled = true;
    void choose(picked.connectionId, picked.model || null);
  };
  return select;
}

function row(label: string, detail: string, control: HTMLElement): HTMLElement {
  const node = createEl('div', 'form-row');
  const text = createEl('div', 'form-row-meta');
  text.append(createEl('div', 'form-row-label', label), createEl('div', 'form-row-desc', detail));
  const side = createEl('div', 'form-row-control');
  side.append(control);
  node.append(text, side);
  return node;
}
